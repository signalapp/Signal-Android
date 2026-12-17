package org.signal.remoteconfig

import androidx.annotation.GuardedBy
import androidx.annotation.VisibleForTesting
import org.json.JSONException
import org.json.JSONObject
import org.signal.core.util.ByteSize
import org.signal.core.util.bytes
import org.signal.core.util.gibiBytes
import org.signal.core.util.kibiBytes
import org.signal.core.util.logging.Log
import org.signal.core.util.mebiBytes
import org.signal.core.util.serialization.SignalJson
import org.signal.libsignal.net.RequestResult
import org.signal.network.api.RemoteConfigApi.GetRemoteConfigError
import org.signal.network.api.RemoteConfigApi.RemoteConfigResult
import org.signal.remoteconfig.RemoteConfig.INTERNAL_USER_KEY
import org.signal.remoteconfig.RemoteConfig.REMOTE_VALUES
import org.signal.remoteconfig.RemoteConfig.asBoolean
import org.signal.remoteconfig.RemoteConfig.asInteger
import org.signal.remoteconfig.RemoteConfig.internalUserDisabled
import org.signal.remoteconfig.RemoteConfig.remoteBoolean
import org.signal.remoteconfig.RemoteConfig.remoteValue
import org.signal.remoteconfig.RemoteConfig.retryReceiptMaxCount
import org.signal.remoteconfig.RemoteConfig.retryReceiptMaxCountResetAge
import java.util.TreeMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.max
import kotlin.math.min
import kotlin.reflect.KProperty
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.toDuration

/**
 * A location for accessing remotely-configured values.
 *
 * When creating a new config:
 * - At the bottom of the file, create a new `val` with the name you'd like.
 * - Use one of the helper delegates, like [remoteBoolean] or [remoteValue], to define your `val`.
 * - See the documentation for [Config] to understand all of the fields.
 */
object RemoteConfig {
  private val TAG = Log.tag(RemoteConfig::class.java)

  private const val INTERNAL_USER_KEY: String = "android.internalUser"

  // region Core behavior

  private val FETCH_INTERVAL = 2.hours

  @VisibleForTesting
  val REMOTE_VALUES: MutableMap<String, Any> = TreeMap()

  /** Internal-user-only values that sit in front of [REMOTE_VALUES]. */
  @Volatile
  private var overrideValues: Map<String, String> = emptyMap()

  @VisibleForTesting
  val configsByKey: MutableMap<String, Config<*>> = mutableMapOf()

  @JvmStatic
  val libsignalConfigs: Map<String, String>
    get() {
      if (!initialized) {
        Log.w(TAG, "Tried to read libsignalConfigs before initialization. Initializing now.")
        initLock.withLock {
          if (!initialized) {
            init()
          }
        }
      }
      return computeLibsignalConfigs(REMOTE_VALUES)
    }

  @GuardedBy("initLock")
  @Volatile
  @VisibleForTesting
  var initialized: Boolean = false
  private val initLock: ReentrantLock = ReentrantLock()

  /** Solely for fixing an issue with the internalUser flag */
  @VisibleForTesting
  var underTest: Boolean = false

  @JvmStatic
  @Volatile
  var internalUserDisabled: Boolean = false

  private lateinit var dependencies: RemoteConfigDependencies

  @JvmStatic
  fun initDependencies(dependencies: RemoteConfigDependencies) {
    this.dependencies = dependencies
  }

  @JvmStatic
  fun init() {
    initLock.withLock {
      val current = parseStoredConfig(dependencies.remoteConfigValues.currentConfig)
      val pending = parseStoredConfig(dependencies.remoteConfigValues.pendingConfig)
      val changes = computeChanges(current, pending)

      dependencies.remoteConfigValues.currentConfig = mapToJson(pending)
      REMOTE_VALUES.putAll(pending)
      loadOverrides()
      triggerFlagChangeListeners(changes)

      Log.i(TAG, "init() $REMOTE_VALUES")

      initialized = true
    }
  }

  @JvmStatic
  fun refreshIfNecessary() {
    val timeSinceLastFetch = System.currentTimeMillis() - dependencies.remoteConfigValues.lastFetchTime

    if (timeSinceLastFetch < 0 || timeSinceLastFetch > FETCH_INTERVAL.inWholeMilliseconds) {
      Log.i(TAG, "Scheduling remote config refresh.")
      dependencies.enqueueRefresh()
    } else {
      Log.i(TAG, "Skipping remote config refresh. Refreshed $timeSinceLastFetch ms ago.")
    }
  }

  suspend fun refresh(): RequestResult<Unit, GetRemoteConfigError> {
    return dependencies.remoteConfigApi.getRemoteConfig().map { result ->
      if (result is RemoteConfigResult.Updated) {
        update(result.config)
      }
    }
  }

  @JvmStatic
  @Synchronized
  fun update(config: Map<String, Any?>) {
    val memory: Map<String, Any> = REMOTE_VALUES
    val disk = parseStoredConfig(dependencies.remoteConfigValues.pendingConfig)

    val remoteCapable: Set<String> = configsByKey.filterValues { it.active }.keys
    val hotSwap: Set<String> = configsByKey.filterValues { it.hotSwappable }.keys
    val sticky: Set<String> = configsByKey.filterValues { it.sticky }.keys

    val result = updateInternal(config, memory, disk, remoteCapable, hotSwap, sticky)

    dependencies.remoteConfigValues.pendingConfig = mapToJson(result.disk)
    REMOTE_VALUES.clear()
    REMOTE_VALUES.putAll(result.memory)
    triggerFlagChangeListeners(result.memoryChanges)

    dependencies.remoteConfigValues.lastFetchTime = System.currentTimeMillis()

    Log.i(TAG, "[Memory] Before: $memory")
    Log.i(TAG, "[Memory] After : ${result.memory}")
    Log.i(TAG, "[Disk]   Before: $disk")
    Log.i(TAG, "[Disk]   After : ${result.disk}")
  }

  @JvmStatic
  @get:Synchronized
  val memoryValues: Map<String, Any>
    get() = TreeMap(REMOTE_VALUES)

  /** Only for rendering debug info.  */
  @JvmStatic
  @get:Synchronized
  val debugDiskValues: Map<String, Any>
    get() = TreeMap(parseStoredConfig(dependencies.remoteConfigValues.currentConfig))

  /** Only for rendering debug info.  */
  @JvmStatic
  @get:Synchronized
  val debugPendingDiskValues: Map<String, Any>
    get() = TreeMap(parseStoredConfig(dependencies.remoteConfigValues.pendingConfig))

  @JvmStatic
  @VisibleForTesting
  fun updateInternal(
    remote: Map<String, Any?>,
    localMemory: Map<String, Any>,
    localDisk: Map<String, Any>,
    remoteCapable: Set<String>,
    hotSwap: Set<String>,
    sticky: Set<String>
  ): UpdateResult {
    val newMemory: MutableMap<String, Any> = TreeMap(localMemory)
    val newDisk: MutableMap<String, Any> = TreeMap(localDisk)

    val allKeys: Set<String> = remote.keys + localDisk.keys + localMemory.keys

    allKeys
      .filter { remoteCapable.contains(it) || it.startsWith("android.libsignal.") }
      .forEach { key: String ->
        val remoteValue = remote[key]
        val diskValue = localDisk[key]
        var newValue = remoteValue

        if (newValue != null && diskValue != null && newValue.javaClass != diskValue.javaClass) {
          Log.w(TAG, "Type mismatch! key: $key")

          newDisk.remove(key)

          if (hotSwap.contains(key)) {
            newMemory.remove(key)
          }

          return@forEach
        }

        if (sticky.contains(key) && (newValue is Boolean || diskValue is Boolean)) {
          newValue = if (diskValue == true) true else newValue
        } else if (sticky.contains(key)) {
          Log.w(TAG, "Tried to make a non-boolean sticky! Ignoring. (key: $key)")
        }

        if (newValue != null) {
          newDisk[key] = newValue
        } else {
          newDisk.remove(key)
        }

        if (hotSwap.contains(key)) {
          if (newValue != null) {
            newMemory[key] = newValue
          } else {
            newMemory.remove(key)
          }
        }
      }

    // Libsignal does not support sticky flags and is okay with any flag that is not known to the server being
    // forgotten about.
    val libsignalConfigsKnownToServer = remote.keys.filter { it.startsWith("android.libsignal.") }.toSet()

    allKeys
      .filterNot { key ->
        remoteCapable.contains(key) || libsignalConfigsKnownToServer.contains(key)
      }
      .filterNot { key -> sticky.contains(key) && localDisk[key] == java.lang.Boolean.TRUE }
      .forEach { key: String ->
        newDisk.remove(key)
        if (hotSwap.contains(key)) {
          newMemory.remove(key)
        }
      }

    return UpdateResult(newMemory, newDisk, computeChanges(localMemory, newMemory))
  }

  @JvmStatic
  @VisibleForTesting
  fun computeChanges(oldMap: Map<String, Any>, newMap: Map<String, Any>): Map<String, ConfigChange> {
    val allKeys: Set<String> = oldMap.keys + newMap.keys

    return allKeys
      .filter { oldMap[it] != newMap[it] }
      .associateWith { key ->
        ConfigChange(
          oldValue = oldMap[key],
          newValue = newMap[key]
        )
      }
  }

  private fun parseStoredConfig(stored: String?): Map<String, Any> {
    val parsed: MutableMap<String, Any> = HashMap()

    if (stored.isNullOrEmpty()) {
      Log.i(TAG, "No remote config stored. Skipping.")
      return parsed
    }

    try {
      val root = JSONObject(stored)
      val iter = root.keys()

      while (iter.hasNext()) {
        val key = iter.next()
        parsed[key] = root[key]
      }
    } catch (e: JSONException) {
      throw AssertionError("Failed to parse! Cleared storage.")
    }

    return parsed
  }

  private fun mapToJson(map: Map<String, Any>): String {
    try {
      val json = JSONObject()

      for ((key, value) in map) {
        json.put(key, value)
      }

      return json.toString()
    } catch (e: JSONException) {
      throw AssertionError(e)
    }
  }

  private fun triggerFlagChangeListeners(changes: Map<String, ConfigChange>) {
    for ((key, value) in changes) {
      val listener = configsByKey[key]?.onChangeListener

      if (listener != null) {
        Log.i(TAG, "Triggering change listener for: $key")
        listener.onFlagChange(value)
      }
    }
  }

  private fun computeLibsignalConfigs(config: Map<String, Any?>): Map<String, String> {
    return config
      .filterKeys { it.startsWith("android.libsignal.") }
      .mapNotNull { (key, value) ->
        val newKey = key.removePrefix("android.libsignal.")
        when (value) {
          is String -> newKey to value

          // The server is currently synthesizing "true" / "false" values
          // for RemoteConfigs that are otherwise empty string values.
          // Libsignal expects that disabled values are simply absent from the
          // map, so we map true to "true" and otherwise omit disabled values.
          is Boolean -> if (value) newKey to "true" else null

          else -> {
            val type = value?.let { value::class.simpleName }
            Log.w(TAG, "[libsignal] Unexpected type for $newKey! Was a $type")
            newKey to value.toString()
          }
        }
      }
      .toMap()
  }

  @VisibleForTesting
  class UpdateResult(
    val memory: Map<String, Any>,
    val disk: Map<String, Any>,
    val memoryChanges: Map<String, ConfigChange>
  )

  data class ConfigChange(val oldValue: Any?, val newValue: Any?)

  @VisibleForTesting
  fun interface OnFlagChange {
    fun onFlagChange(change: ConfigChange)
  }

  // endregion

  // region Internal overrides

  /** The raw value a config reads from, preferring an internal override over what the service sent us. */
  private fun effectiveRawValue(key: String): Any? {
    val overrides = overrideValues
    return if (overrides.isEmpty()) REMOTE_VALUES[key] else overrides[key] ?: REMOTE_VALUES[key]
  }

  /**
   * Overriding [INTERNAL_USER_KEY] would hide internal settings, and with it the only way to clear the override, so
   * it's left out. Note [internalUserDisabled] already offers that experiment in a form that a restart undoes.
   */
  private fun isOverridable(key: String): Boolean = configsByKey.containsKey(key) && key != INTERNAL_USER_KEY

  /** Reads any persisted overrides into memory. Only internal users can have them. */
  private fun loadOverrides() {
    overrideValues = emptyMap()

    // Read through the config rather than the delegate, which would re-enter the init() we're in the middle of.
    if (configsByKey[INTERNAL_USER_KEY]?.resolve() != true) {
      return
    }

    overrideValues = dependencies.remoteConfigValues.overrides.filterKeys { isOverridable(it) }

    if (overrideValues.isNotEmpty()) {
      Log.w(TAG, "[Override] Reading with ${overrideValues.size} local override(s)! $overrideValues")
    }
  }

  /** Every config that internal settings is allowed to override, keyed by the key used to identify it on the service. */
  @get:Synchronized
  val overridableConfigs: Map<String, Config<*>>
    get() = TreeMap(configsByKey.filterKeys { isOverridable(it) })

  /** The raw values that sit in front of the ones from the service, keyed by config key. */
  @JvmStatic
  var overrides: Map<String, String>
    @Synchronized
    get() = TreeMap(overrideValues)

    @Synchronized
    set(value) {
      val previous = overrideValues
      val updated: Map<String, String> = TreeMap(value.filterKeys { isOverridable(it) })

      overrideValues = updated

      Log.w(TAG, "[Override] Before: $previous")
      Log.w(TAG, "[Override] After : $updated")

      val changes = (previous.keys + updated.keys)
        .filter { previous[it] != updated[it] }
        .associateWith { key ->
          ConfigChange(
            oldValue = previous[key] ?: REMOTE_VALUES[key],
            newValue = updated[key] ?: REMOTE_VALUES[key]
          )
        }

      triggerFlagChangeListeners(changes)
    }

  // endregion

  // region Conversion utilities
  private fun Any?.asBoolean(defaultValue: Boolean): Boolean {
    return when (this) {
      is Boolean -> this
      is String -> this.toBoolean()
      else -> defaultValue
    }
  }

  private fun Any?.asInteger(defaultValue: Int): Int {
    return when (this) {
      is String -> this.toIntOrNull() ?: defaultValue
      else -> defaultValue
    }
  }

  private fun Any?.asLong(defaultValue: Long): Long {
    return when (this) {
      is String -> this.toLongOrNull() ?: defaultValue
      else -> defaultValue
    }
  }

  private fun Any?.asDouble(defaultValue: Double): Double {
    return when (this) {
      is String -> this.toDoubleOrNull() ?: defaultValue
      else -> defaultValue
    }
  }

  private fun <T : String?> Any?.asString(defaultValue: T): T {
    @Suppress("UNCHECKED_CAST")
    return when (this) {
      is String -> this as T
      else -> defaultValue
    }
  }

  // endregion

  // region Delegates
  data class Config<T>(
    /**
     * The key used to identify the remote config on the service.
     */
    val key: String,

    /**
     * By default, flags are only updated once at app start. This is to ensure that values don't
     * change within an app session, simplifying logic. However, given that this can delay how often
     * a flag is updated, you can put a flag in here to mark it as 'hot swappable'. Flags in this set
     * will be updated arbitrarily at runtime. This will make values more responsive, but also places
     * more burden on the reader to ensure that the app experience remains consistent.
     */
    val hotSwappable: Boolean,

    /**
     * Flags in this set will stay true forever once they receive a true value from a remote config.
     */
    val sticky: Boolean,

    /**
     * If this is false, the remote value of the flag will be ignored, and we'll only ever use the default value.
     * An internal override still applies, so that inactive flags remain testable.
     */
    val active: Boolean,

    /**
     * Listeners that are called when the value in [REMOTE_VALUES] changes. That means that
     * hot-swappable flags will have this invoked as soon as we know about that change, but otherwise
     * these will only run during initialization.
     *
     * These can be called on any thread, including the main thread, so be careful!
     */
    val onChangeListener: OnFlagChange? = null,

    /**
     * Takes the remote value and coerces it to the value you want to read. If implementing this directly,
     * consider using helpers like [asBoolean] or [asInteger] to make your life easier.
     */
    val transformer: (Any?) -> T
  ) {
    operator fun getValue(thisRef: Any?, property: KProperty<*>): T {
      if (!initialized) {
        Log.w(TAG, "Tried to read $key before initialization. Initializing now.")
        initLock.withLock {
          if (!initialized) {
            init()
          }
        }
      }

      return transformer(effectiveRawValue(key))
    }

    /** What this config resolves to right now, for readers that don't have a property to delegate to. */
    fun resolve(): T = transformer(effectiveRawValue(key))

    /** What this config would resolve to if the service hadn't sent us anything. */
    fun resolveDefault(): T = transformer(null)
  }

  private fun remoteBoolean(
    key: String,
    defaultValue: Boolean,
    hotSwappable: Boolean,
    sticky: Boolean = false,
    active: Boolean = true,
    onChangeListener: OnFlagChange? = null
  ): Config<Boolean> {
    return remoteValue(
      key = key,
      hotSwappable = hotSwappable,
      sticky = sticky,
      active = active,
      onChangeListener = onChangeListener,
      transformer = { it.asBoolean(defaultValue) }
    )
  }

  private fun remoteInt(
    key: String,
    defaultValue: Int,
    hotSwappable: Boolean,
    active: Boolean = true,
    onChangeListener: OnFlagChange? = null
  ): Config<Int> {
    return remoteValue(
      key = key,
      hotSwappable = hotSwappable,
      sticky = false,
      active = active,
      onChangeListener = onChangeListener,
      transformer = { it.asInteger(defaultValue) }
    )
  }

  private fun remoteLong(
    key: String,
    defaultValue: Long,
    hotSwappable: Boolean,
    active: Boolean = true,
    onChangeListener: OnFlagChange? = null
  ): Config<Long> {
    return remoteValue(
      key = key,
      hotSwappable = hotSwappable,
      sticky = false,
      active = active,
      onChangeListener = onChangeListener,
      transformer = { it.asLong(defaultValue) }
    )
  }

  private fun remoteDouble(
    key: String,
    defaultValue: Double,
    hotSwappable: Boolean,
    active: Boolean = true,
    onChangeListener: OnFlagChange? = null
  ): Config<Double> {
    return remoteValue(
      key = key,
      hotSwappable = hotSwappable,
      sticky = false,
      active = active,
      onChangeListener = onChangeListener,
      transformer = { it.asDouble(defaultValue) }
    )
  }

  private fun remoteDuration(
    key: String,
    defaultValue: Duration,
    hotSwappable: Boolean,
    durationUnit: DurationUnit,
    active: Boolean = true,
    onChangeListener: OnFlagChange? = null
  ): Config<Duration> {
    return remoteValue(
      key = key,
      hotSwappable = hotSwappable,
      sticky = false,
      active = active,
      onChangeListener = onChangeListener,
      transformer = { it?.toString()?.toLongOrNull()?.toDuration(durationUnit) ?: defaultValue }
    )
  }

  private fun <T : String?> remoteString(
    key: String,
    defaultValue: T,
    hotSwappable: Boolean,
    active: Boolean = true,
    onChangeListener: OnFlagChange? = null
  ): Config<T> {
    return remoteValue(
      key = key,
      hotSwappable = hotSwappable,
      sticky = false,
      active = active,
      onChangeListener = onChangeListener,
      transformer = { it.asString(defaultValue) }
    )
  }

  private fun remoteStringSet(
    key: String,
    defaultValue: Set<String>,
    hotSwappable: Boolean,
    active: Boolean = true,
    elementTransform: ((String) -> String)? = null,
    onChangeListener: OnFlagChange? = null
  ): Config<Set<String>> {
    return remoteValue(
      key = key,
      hotSwappable = hotSwappable,
      sticky = false,
      active = active,
      onChangeListener = onChangeListener,
      transformer = { value ->
        val set = value?.let { SignalJson.decode<Set<String>>(it.toString()).getOrNull() } ?: defaultValue
        if (elementTransform != null) set.map(elementTransform).toSet() else set
      }
    )
  }

  private fun <T> remoteValue(
    key: String,
    hotSwappable: Boolean,
    sticky: Boolean = false,
    active: Boolean = true,
    onChangeListener: OnFlagChange? = null,
    transformer: (Any?) -> T
  ): Config<T> {
    val config = Config(key = key, active = active, hotSwappable = hotSwappable, sticky = sticky, onChangeListener = onChangeListener, transformer = transformer)
    configsByKey[config.key] = config
    return config
  }

  // endregion

  // region Config definitions

  /** Payments support */
  val payments: Boolean by remoteValue(
    key = "android.payments.kill",
    hotSwappable = false
  ) { value ->
    !value.asBoolean(false)
  }

  /**
   * Whether to use the rewritten contact sharing flow, which lists Signal connections alongside the address book and can share a contact by ACI.
   */
  @JvmStatic
  val contactSharingV2: Boolean by remoteBoolean(
    key = "android.contactSharingV2.2",
    defaultValue = false,
    hotSwappable = true
  )

  /** Whether or not to use the UUID in verification codes.  */
  val verifyV2: Boolean by remoteBoolean(
    key = "android.verifyV2",
    defaultValue = false,
    hotSwappable = true,
    sticky = true
  )

  /** Maximum number of members allowed in a group. */
  @JvmStatic
  @get:JvmName("groupLimits")
  val groupLimits: SelectionLimits
    get() = SelectionLimits(groupRecommendedLimit, groupHardLimit)

  private val groupRecommendedLimit: Int by remoteInt(
    key = "global.groupsv2.maxGroupSize",
    defaultValue = 151,
    hotSwappable = true
  )

  private val groupHardLimit: Int by remoteInt(
    key = "global.groupsv2.groupSizeHardLimit",
    defaultValue = 1001,
    hotSwappable = true
  )

  /** The maximum number of pinned conversations a user can have. */
  @JvmStatic
  @get:JvmName("pinnedChatLimit")
  val pinnedChatLimit: Int by remoteInt(
    key = "global.pinnedChatLimit",
    defaultValue = 4,
    hotSwappable = true
  )

  /** The maximum number of linked devices a user can have. */
  @JvmStatic
  @get:JvmName("maxLinkedDevices")
  val maxLinkedDevices: Int by remoteInt(
    key = "global.maxLinkedDevices",
    defaultValue = 5,
    hotSwappable = true
  )

  /** The maximum number of grapheme  */
  @JvmStatic
  val maxGroupNameGraphemeLength: Int by remoteValue(
    key = "global.groupsv2.maxNameLength",
    hotSwappable = true
  ) { value ->
    val remote = value.asInteger(-1)
    max(32, remote)
  }

  /** Whether or not the user is an 'internal' one, which activates certain developer tools. */
  @JvmStatic
  @get:JvmName("internalUser")
  val internalUser: Boolean by remoteValue(
    key = INTERNAL_USER_KEY,
    hotSwappable = true
  ) { value ->
    when {
      internalUserDisabled -> false
      underTest -> value.asBoolean(false)
      dependencies.isInternalBuild -> true
      else -> value.asBoolean(false)
    }
  }

  /** The raw client expiration JSON string.  */
  @JvmStatic
  @get:JvmName("clientExpiration")
  val clientExpiration: String? by remoteString(
    key = "android.clientExpiration",
    hotSwappable = true,
    defaultValue = null
  )

  /** The time in between routine CDS refreshes, in seconds.  */
  @JvmStatic
  @get:JvmName("cdsRefreshIntervalSeconds")
  val cdsRefreshIntervalSeconds: Int by remoteInt(
    key = "cds.syncInterval.seconds",
    defaultValue = 48.hours.inWholeSeconds.toInt(),
    hotSwappable = true
  )

  /** The minimum time in between foreground CDS refreshes initiated via message requests, in milliseconds.  */
  val cdsForegroundSyncInterval: Long by remoteValue(
    key = "cds.foregroundSyncInterval.seconds",
    hotSwappable = true
  ) { value ->
    val inSeconds = value.asLong(4.hours.inWholeSeconds)
    inSeconds.seconds.inWholeMilliseconds
  }

  val shareSelectionLimit: SelectionLimits by remoteValue(
    key = "android.share.limit",
    hotSwappable = true
  ) { value ->
    val limit = value.asInteger(5)
    SelectionLimits(limit, limit)
  }

  /** Whether or not to allow automatic session resets.  */
  @JvmStatic
  @get:JvmName("automaticSessionReset")
  val automaticSessionReset: Boolean by remoteBoolean(
    key = "android.automaticSessionReset.2",
    defaultValue = true,
    hotSwappable = true
  )

  /** Whether to surface a warning dialog when debug log prefix generation exceeds a threshold. */
  @JvmStatic
  @get:JvmName("showSlowDebugLogWarning")
  val showSlowDebugLogWarning: Boolean by remoteBoolean(
    key = "android.showSlowDebugLogWarning",
    defaultValue = false,
    hotSwappable = true
  )

  /** How often we allow an automatic session reset.  */
  @JvmStatic
  @get:JvmName("automaticSessionResetIntervalSeconds")
  val automaticSessionResetIntervalSeconds: Int by remoteInt(
    key = "android.automaticSessionResetInterval",
    defaultValue = 1.hours.inWholeSeconds.toInt(),
    hotSwappable = true
  )

  @JvmStatic
  val defaultMaxBackoff: Long by remoteValue(
    key = "android.defaultMaxBackoff",
    hotSwappable = true
  ) { value ->
    val inSeconds = value.asLong(60)
    inSeconds.seconds.inWholeMilliseconds
  }

  @JvmStatic
  val serverErrorMaxBackoff: Long by remoteValue(
    key = "android.serverErrorMaxBackoff",
    hotSwappable = true
  ) { value ->
    val inSeconds = value.asLong(6.hours.inWholeSeconds)
    inSeconds.seconds.inWholeMilliseconds
  }

  /** Whether or not to allow automatic retries from OkHttp  */
  @JvmStatic
  @get:JvmName("okHttpAutomaticRetry")
  val okHttpAutomaticRetry: Boolean by remoteBoolean(
    key = "android.okhttpAutomaticRetry",
    defaultValue = true,
    hotSwappable = true
  )

  @JvmStatic
  val mediaQualityLevels: String by remoteString(
    key = "android.mediaQuality.levels",
    defaultValue = "",
    hotSwappable = true
  )

  /** Whether or not sending or responding to retry receipts is enabled.  */
  @JvmStatic
  @get:JvmName("retryReceipts")
  val retryReceipts: Boolean by remoteBoolean(
    key = "android.retryReceipts",
    defaultValue = true,
    hotSwappable = true
  )

  /** How old a message is allowed to be while still resending in response to a retry receipt .  */
  @JvmStatic
  @get:JvmName("retryRespondMaxAge")
  val retryRespondMaxAge: Long by remoteLong(
    key = "android.retryRespondMaxAge",
    defaultValue = 14.days.inWholeMilliseconds,
    hotSwappable = true
  )

  /** The max number of retry receipts sends we allow (within [retryReceiptMaxCountResetAge]) before we consider the volume too large and stop responding. */
  @JvmStatic
  @get:JvmName("retryReceiptMaxCount")
  val retryReceiptMaxCount: Long by remoteLong(
    key = "android.retryReceipt.maxCount",
    defaultValue = 10,
    hotSwappable = true
  )

  /** If the last retry receipt send was older than this, then we reset the retry receipt sent count. (For use with [retryReceiptMaxCount]) */
  @JvmStatic
  @get:JvmName("retryReceiptMaxCountResetAge")
  val retryReceiptMaxCountResetAge: Long by remoteLong(
    key = "android.retryReceipt.maxCountResetAge",
    defaultValue = 3.hours.inWholeMilliseconds,
    hotSwappable = true
  )

  /** How long a sender key can live before it needs to be rotated.  */
  @JvmStatic
  @get:JvmName("senderKeyMaxAge")
  val senderKeyMaxAge: Long by remoteValue(
    key = "android.senderKeyMaxAge",
    hotSwappable = true
  ) { value ->
    val remoteValue = value.asLong(14.days.inWholeMilliseconds)
    min(remoteValue, 90.days.inWholeMilliseconds)
  }

  /** Max group size that can be use group call ringing.  */
  @JvmStatic
  @get:JvmName("maxGroupCallRingSize")
  val maxGroupCallRingSize: Long by remoteLong(
    key = "global.calling.maxGroupCallRingSize",
    defaultValue = 16,
    hotSwappable = true
  )

  /** A comma-separated list of country codes where payments should be disabled.  */
  @JvmStatic
  @get:JvmName("paymentsCountryBlocklist")
  val paymentsCountryBlocklist: String by remoteString(
    key = "global.payments.disabledRegions",
    defaultValue = "98,963,53,850,7",
    hotSwappable = true
  )

  /**
   * Whether users can apply alignment and scale to text posts
   *
   * NOTE: This feature is still under ongoing development, do not enable.
   */
  val storiesTextFunctions: Boolean by remoteBoolean(
    key = "android.stories.text.functions",
    defaultValue = false,
    hotSwappable = false
  )

  /** A json string representing rules necessary to build an audio configuration for a device. */
  val callingAudioDeviceConfig: String by remoteString(
    key = "android.calling.audioDeviceConfig",
    defaultValue = "",
    hotSwappable = true
  )

  /** A comma-separated list of manufacturers that should *not* use CameraX mixed mode.  */
  val cameraXMixedModelBlocklist: String by remoteString(
    key = "android.cameraXMixedModelBlockList.3",
    defaultValue = "",
    hotSwappable = false
  )

  /** Prefetch count for stories from a given user. */
  val storiesAutoDownloadMaximum: Int by remoteInt(
    key = "android.stories.autoDownloadMaximum",
    defaultValue = 2,
    hotSwappable = false
  )

  /** Whether client supports sending a request to another to activate payments  */
  @JvmStatic
  @get:JvmName("paymentsRequestActivateFlow")
  val paymentsRequestActivateFlow: Boolean by remoteBoolean(
    key = "android.payments.requestActivateFlow",
    defaultValue = false,
    hotSwappable = true
  )

  /** Serialized list of regions in which Google Pay is disabled for donations */
  @JvmStatic
  @get:JvmName("googlePayDisabledRegions")
  val googlePayDisabledRegions: String by remoteString(
    key = "global.donations.gpayDisabledRegions",
    defaultValue = "*",
    hotSwappable = false
  )

  /** Serialized list of regions in which credit cards are disabled for donations */
  @JvmStatic
  @get:JvmName("creditCardDisabledRegions")
  val creditCardDisabledRegions: String by remoteString(
    key = "global.donations.ccDisabledRegions",
    defaultValue = "*",
    hotSwappable = false
  )

  /** @return Serialized list of regions in which PayPal is disabled for donations */
  @JvmStatic
  @get:JvmName("paypalDisabledRegions")
  val paypalDisabledRegions: String by remoteString(
    key = "global.donations.paypalDisabledRegions",
    defaultValue = "*",
    hotSwappable = false
  )

  /** If the user has more than this number of contacts, the CDS request will certainly be rejected, so we must fail. */
  val cdsHardLimit: Int by remoteInt(
    key = "android.cds.hardLimit",
    defaultValue = 50000,
    hotSwappable = true
  )

  /** Whether or not we should allow PayPal payments for one-time donations */
  val paypalOneTimeDonations: Boolean by remoteValue(
    key = "android.oneTimePayPalDonations.2",
    hotSwappable = false
  ) { value ->
    value.asBoolean(dependencies.isStagingBuild)
  }

  /** Whether or not we should allow PayPal payments for recurring donations */
  val paypalRecurringDonations: Boolean by remoteValue(
    key = "android.recurringPayPalDonations.3",
    hotSwappable = false
  ) { value ->
    value.asBoolean(dependencies.isStagingBuild)
  }

  /** Enable/disable RingRTC field trial for "AnyAddressPortsKillSwitch" */
  @JvmStatic
  @get:JvmName("callingFieldTrialAnyAddressPortsKillSwitch")
  val callingFieldTrialAnyAddressPortsKillSwitch: Boolean by remoteBoolean(
    key = "android.calling.fieldTrial.anyAddressPortsKillSwitch",
    defaultValue = false,
    hotSwappable = false
  )

  /** Value for the WebRTC field trial "WebRTC-Audio-NetEqSmartFlushing" */
  @JvmStatic
  @get:JvmName("callingFieldTrialSmartFlushing")
  val callingFieldTrialSmartFlushing: String by remoteString(
    key = "android.calling.fieldTrial.smartFlushing",
    defaultValue = "",
    hotSwappable = false
  )

  /**
   * Enable/disable for notification when we cannot fetch messages despite receiving an urgent push.
   */
  val fcmMayHaveMessagesNotificationKillSwitch: Boolean by remoteBoolean(
    key = "android.fcmNotificationFallbackKillSwitch",
    defaultValue = false,
    hotSwappable = true,
    sticky = true
  )

  /** Maximum number of attachments allowed to be sent/received.  */
  val maxAttachmentCount: Int by remoteInt(
    key = "android.attachments.maxCount",
    defaultValue = 32,
    hotSwappable = true
  )

  /** Maximum attachment size for ciphertext in bytes.  */
  val maxAttachmentReceiveSizeBytes: Long by remoteValue(
    key = "global.attachments.maxReceiveBytes",
    hotSwappable = true
  ) { value ->
    val maxAttachmentSize = maxAttachmentSizeBytes
    val maxReceiveSize = value.asLong((maxAttachmentSize * 1.25).toInt().toLong())
    max(maxAttachmentSize, maxReceiveSize)
  }

  /** Maximum attachment ciphertext size when sending in bytes  */
  val maxAttachmentSizeBytes: Long by remoteLong(
    key = "global.attachments.maxBytes",
    defaultValue = 100.mebiBytes.inWholeBytes,
    hotSwappable = true
  )

  @JvmStatic
  @get:JvmName("censoredUploadChunkSizeBytes")
  val censoredUploadChunkSizeBytes: Long by remoteLong(
    key = "global.attachments.censoredUploadChunkSizeBytes",
    defaultValue = 20.mebiBytes.inWholeBytes,
    hotSwappable = true
  )

  /** Maximum size a video transcode should target in bytes  */
  @JvmStatic
  @get:JvmName("videoTranscodeTargetSizeBytes")
  val videoTranscodeTargetSizeBytes: Long by remoteLong(
    key = "global.videoAttachments.transcodeTargetBytes",
    defaultValue = 100.mebiBytes.inWholeBytes,
    hotSwappable = true
  )

  /** Maximum input size when opening a video to send in bytes  */
  @JvmStatic
  @get:JvmName("maxSourceTranscodeVideoSizeBytes")
  val maxSourceTranscodeVideoSizeBytes: Long by remoteLong(
    key = "android.media.sourceTranscodeVideo.maxBytes",
    defaultValue = 1.gibiBytes.inWholeBytes,
    hotSwappable = true
  )

  const val PROMPT_FOR_NOTIFICATION_LOGS: String = "android.logs.promptNotifications"

  @JvmStatic
  @get:JvmName("promptForDelayedNotificationLogs")
  val promptForDelayedNotificationLogs: String by remoteString(
    key = PROMPT_FOR_NOTIFICATION_LOGS,
    defaultValue = "*",
    hotSwappable = true
  )

  val delayedNotificationsPromptConfig: String by remoteString(
    key = "android.logs.promptNotificationsConfig",
    defaultValue = "",
    hotSwappable = true
  )

  const val PROMPT_BATTERY_SAVER: String = "android.promptBatterySaver"

  @JvmStatic
  @get:JvmName("promptBatterySaver")
  val promptBatterySaver: String by remoteString(
    key = PROMPT_BATTERY_SAVER,
    defaultValue = "*",
    hotSwappable = true
  )

  const val DEVICE_SPECIFIC_NOTIFICATION_CONFIG: String = "android.deviceSpecificNotificationConfig"

  val deviceSpecificNotificationConfig: String by remoteString(
    key = DEVICE_SPECIFIC_NOTIFICATION_CONFIG,
    defaultValue = "",
    hotSwappable = true
  )

  const val CRASH_PROMPT_CONFIG: String = "android.crashPromptConfig.2"

  /** Config object for what crashes to prompt about.  */
  val crashPromptConfig: String by remoteString(
    key = CRASH_PROMPT_CONFIG,
    defaultValue = "",
    hotSwappable = true
  )

  /** Whether or not SEPA debit payments for donations are enabled. */
  val sepaDebitDonations: Boolean by remoteBoolean(
    key = "android.sepa.debit.donations.5",
    defaultValue = true,
    hotSwappable = true
  )

  val idealDonations: Boolean by remoteBoolean(
    key = "android.ideal.donations.5",
    defaultValue = true,
    hotSwappable = true
  )

  @JvmStatic
  @get:JvmName("idealEnabledRegions")
  val idealEnabledRegions: String by remoteString(
    key = "global.donations.idealEnabledRegions",
    defaultValue = "",
    hotSwappable = true
  )

  @JvmStatic
  @get:JvmName("sepaEnabledRegions")
  val sepaEnabledRegions: String by remoteString(
    key = "global.donations.sepaEnabledRegions",
    defaultValue = "",
    hotSwappable = true
  )

  /** List of device products that are blocked from showing notification thumbnails.  */
  val notificationThumbnailProductBlocklist: String by remoteString(
    key = "android.notificationThumbnailProductBlocklist",
    defaultValue = "",
    hotSwappable = true
  )

  /** Whether the in-app GIF search is available for use.  */
  @JvmStatic
  @get:JvmName("gifSearchAvailable")
  val gifSearchAvailable: Boolean by remoteBoolean(
    key = "global.gifSearch",
    defaultValue = true,
    hotSwappable = true
  )

  /** Allow media converters to remux audio instead of transcoding it.  */
  @JvmStatic
  @get:JvmName("allowAudioRemuxing")
  val allowAudioRemuxing: Boolean by remoteBoolean(
    key = "android.media.audioRemux.1",
    defaultValue = false,
    hotSwappable = false
  )

  /** Get the default video zoom, expressed as 10x the actual Float value due to the service limiting us to whole numbers.  */
  @JvmStatic
  @get:JvmName("startVideoRecordAt1x")
  val startVideoRecordAt1x: Boolean by remoteBoolean(
    key = "android.media.videoCaptureDefaultZoom",
    defaultValue = false,
    hotSwappable = true
  )

  /** How often we allow a forced prekey refresh.  */
  val preKeyForceRefreshInterval: Long by remoteLong(
    key = "android.prekeyForceRefreshInterval",
    defaultValue = 1.hours.inWholeMilliseconds,
    hotSwappable = true
  )

  /** The lifespan of a linked device (i.e. the time it can be inactive for before it expires), in milliseconds.  */
  @JvmStatic
  val linkedDeviceLifespan: Long by remoteValue(
    key = "android.linkedDeviceLifespanSeconds",
    hotSwappable = true
  ) { value ->
    val inSeconds = value.asLong(30.days.inWholeSeconds)
    inSeconds.seconds.inWholeMilliseconds
  }

  val backupFallbackArchiveCdn: Int by remoteInt(
    key = "global.backups.mediaTierFallbackCdnNumber",
    hotSwappable = true,
    active = true,
    defaultValue = 3
  )

  /** Max plaintext unpadded file size for backup thumbnails. */
  val backupMaxThumbnailFileSize: ByteSize by remoteValue(
    key = "global.backups.maxThumbnailFileSizeBytes",
    hotSwappable = true,
    active = true
  ) { value ->
    value.asLong(8.kibiBytes.inWholeBytes).bytes
  }

  @JvmStatic
  val backgroundMessageProcessInterval: Long by remoteValue(
    key = "android.messageProcessor.alarmIntervalMins",
    hotSwappable = true,
    onChangeListener = { dependencies.onBackgroundMessageProcessIntervalChanged() }
  ) { value ->
    val inMinutes = value.asLong(6.hours.inWholeMinutes)
    inMinutes.minutes.inWholeMilliseconds
  }

  @JvmStatic
  val backgroundMessageProcessForegroundDelay: Int by remoteInt(
    key = "android.messageProcessor.foregroundDelayMs",
    defaultValue = 300,
    hotSwappable = true
  )

  /** Which phase we're in for the SVR3 migration  */
  val svr3MigrationPhase: Int by remoteInt(
    key = "global.svr3.phase",
    defaultValue = 0,
    hotSwappable = true,
    onChangeListener = { dependencies.onSvr3MigrationPhaseChanged(it) }
  )

  /** JSON object representing some details about how we might want to warn the user around connectivity issues. */
  val connectivityWarningConfig: String by remoteString(
    key = "android.connectivityWarningConfig",
    defaultValue = "{}",
    hotSwappable = true
  )

  /** Whether or not to use the new pinned chat UI. */
  @JvmStatic
  val inlinePinnedChats: Boolean by remoteBoolean(
    key = "android.inlinePinnedChats.2",
    defaultValue = false,
    hotSwappable = true
  )

  @JvmStatic
  @get:JvmName("useMessageSendRestFallback")
  val useMessageSendRestFallback: Boolean by remoteBoolean(
    key = "android.useMessageSendRestFallback.2",
    defaultValue = false,
    hotSwappable = true
  )

  /**
   * Also determines how long an unregistered/deleted record should remain in storage service
   */
  val messageQueueTime: Long by remoteValue(
    key = "global.messageQueueTimeInSeconds",
    hotSwappable = true
  ) { value ->
    val inSeconds = value.asLong(45.days.inWholeSeconds)
    inSeconds.seconds.inWholeMilliseconds
  }

  @JvmStatic
  val archiveReconciliationSyncInterval: Duration by remoteDuration(
    key = "global.archive.attachmentReconciliationSyncIntervalDays",
    defaultValue = 7.days,
    hotSwappable = true,
    durationUnit = DurationUnit.DAYS
  )

  /** The maximum allowed envelope size for messages we send. */
  @JvmStatic
  @get:JvmName("maxEnvelopeSizeBytes")
  val maxEnvelopeSizeBytes: Long by remoteLong(
    key = "android.maxEnvelopeSizeBytes",
    defaultValue = 256.kibiBytes.inWholeBytes,
    hotSwappable = true
  )

  /** The maximum number of attachment pointers that can have incrementalMac populated in a single envelope. */
  @JvmStatic
  @get:JvmName("maxIncrementalMacsPerEnvelope")
  val maxIncrementalMacsPerEnvelope: Int by remoteInt(
    key = "global.maxIncrementalMacsPerEnvelope",
    defaultValue = 10,
    hotSwappable = true
  )

  @JvmStatic
  @get:JvmName("backupsMegaphone")
  val backupsMegaphone: Boolean by remoteBoolean(
    key = "android.backupsMegaphone.4",
    defaultValue = false,
    hotSwappable = true
  )

  @JvmStatic
  @get:JvmName("pinLimit")
  val pinLimit: Int by remoteInt(
    key = "global.pinnedMessageLimit",
    defaultValue = 3,
    hotSwappable = true
  )

  @JvmStatic
  @get:JvmName("callQualitySurvey")
  val callQualitySurvey: Boolean by remoteBoolean(
    key = "android.callQualitySurvey.4",
    defaultValue = false,
    hotSwappable = true
  )

  @JvmStatic
  @get:JvmName("callQualitySurveyPPM")
  val callQualitySurveyPPM: String by remoteString(
    key = "android.callQualitySurveyPPM",
    defaultValue = "*:10000",
    hotSwappable = true
  )

  /**
   * Maximum time that passes where a message can still be regularly deleted
   */
  @JvmStatic
  @get:JvmName("regularDeleteThreshold")
  val regularDeleteThreshold: Long by remoteLong(
    key = "global.normalDeleteMaxAgeInSeconds",
    defaultValue = 1.days.inWholeSeconds,
    hotSwappable = true
  )

  /**
   * Maximum time that passes where a message can still be deleted by an admin
   */
  @JvmStatic
  @get:JvmName("adminDeleteThreshold")
  val adminDeleteThreshold: Long by remoteLong(
    key = "global.adminDeleteMaxAgeInSeconds",
    defaultValue = 1.days.inWholeSeconds,
    hotSwappable = true
  )

  @JvmStatic
  @get:JvmName("dredDuration")
  val dredDuration: Int by remoteInt(
    key = "android.calling.dredDuration",
    defaultValue = 0,
    hotSwappable = true
  )

  @JvmStatic
  @get:JvmName("audioAdaptation")
  val audioAdaptation: Boolean by remoteBoolean(
    key = "android.calling.audioAdaptation",
    defaultValue = false,
    hotSwappable = true
  )

  /**
   * Enables software Vp9 encode support for 1:1 calls
   * Contains SoCs that are capable of encoding VP9
   */
  @JvmStatic
  @get:JvmName("enableSoftwareVp9EncodeSoCList")
  val enableSoftwareVp9EncodeSoCList: Set<String> by remoteStringSet(
    key = "android.calling.enableSoftwareVp9EncodeSocList",
    defaultValue = setOf(),
    hotSwappable = true,
    elementTransform = { it.lowercase() }
  )

  /**
   * Enables software Vp9 decode support for 1:1 calls
   * Contains SoCs that are capable of decoding VP9
   */
  @JvmStatic
  @get:JvmName("enableSoftwareVp9DecodeSoCList")
  val enableSoftwareVp9DecodeSoCList: Set<String> by remoteStringSet(
    key = "android.calling.enableSoftwareVp9DecodeSoCList",
    defaultValue = setOf(),
    hotSwappable = true,
    elementTransform = { it.lowercase() }
  )

  /**
   * Enables software Vp9 decode support for 1:1 calls for all devices
   */
  @JvmStatic
  @get:JvmName("enableSoftwareVp9Decode")
  val enableSoftwareVp9Decode: Boolean by remoteBoolean(
    key = "android.calling.enableSoftwareVp9Decode",
    defaultValue = false,
    hotSwappable = true
  )

  /**
   * List of devices to skip hardware VP9 on due to reliability issues
   */
  @JvmStatic
  @get:JvmName("disableHardwareVp9EncodeSocList")
  val disableHardwareVp9EncodeSocList: Set<String> by remoteStringSet(
    key = "android.calling.disableHardwareVp9EncodeSocList",
    defaultValue = setOf(),
    hotSwappable = true,
    elementTransform = { it.lowercase() }
  )

  /**
   * List of devices to skip hardware VP9 on due to reliability issues
   */
  @JvmStatic
  @get:JvmName("disableHardwareVp9DecodeSocList")
  val disableHardwareVp9DecodeSocList: Set<String> by remoteStringSet(
    key = "android.calling.disableHardwareVp9DecodeSocList",
    defaultValue = setOf(),
    hotSwappable = true,
    elementTransform = { it.lowercase() }
  )

  /**
   * Enables hardware H265 encode support for 1:1 calls
   */
  @JvmStatic
  @get:JvmName("enableHardwareH265Encode")
  val enableHardwareH265Encode: Boolean by remoteBoolean(
    key = "android.calling.enableHardwareH265Encode",
    defaultValue = false,
    hotSwappable = true
  )

  /**
   * List of devices to skip hardware H265 encode on due to reliability issues
   */
  @JvmStatic
  @get:JvmName("disableHardwareH265EncodeSocList")
  val disableHardwareH265EncodeSocList: Set<String> by remoteStringSet(
    key = "android.calling.disableHardwareH265EncodeSocList",
    defaultValue = setOf(),
    hotSwappable = true,
    elementTransform = { it.lowercase() }
  )

  /**
   * List of devices to skip hardware H265 decode on due to reliability issues
   */
  @JvmStatic
  @get:JvmName("disableHardwareH265DecodeSocList")
  val disableHardwareH265DecodeSocList: Set<String> by remoteStringSet(
    key = "android.calling.disableHardwareH265DecodeSocList",
    defaultValue = setOf(),
    hotSwappable = true,
    elementTransform = { it.lowercase() }
  )

  /**
   * Enables using VP9 in Group Calls
   */
  @JvmStatic
  @get:JvmName("enableGroupCallVp9")
  val enableGroupCallVp9: Boolean by remoteBoolean(
    key = "android.calling.enableGroupCallVp9",
    defaultValue = false,
    hotSwappable = true
  )

  /**
   * Whether the backups upgrade megaphone can be displayed
   */
  @JvmStatic
  @get:JvmName("upgradeToNewLocalBackupsMegaphone")
  val upgradeToNewLocalBackupsMegaphone: Boolean by remoteBoolean(
    key = "android.upgradeToNewLocalBackupsMegaphone",
    defaultValue = false,
    hotSwappable = false
  )

  /**
   * Whether local plaintext export is available
   */
  @JvmStatic
  @get:JvmName("localPlaintextExport")
  val localPlaintextExport: Boolean by remoteBoolean(
    key = "android.localPlaintextExport.3",
    defaultValue = false,
    hotSwappable = false
  )

  /**
   * Whether to use setExactAlarmAndAllowWhileIdle for exact alarms.
   */
  @JvmStatic
  @get:JvmName("exactAlarm")
  val exactAlarm: Boolean by remoteBoolean(
    key = "android.exactAlarm",
    defaultValue = false,
    hotSwappable = true
  )

  /**
   * Whether screen sharing is available during calls.
   */
  @JvmStatic
  @get:JvmName("screenSharing")
  val screenSharing: Boolean by remoteBoolean(
    key = "android.calling.screenSharing",
    defaultValue = false,
    hotSwappable = true
  )

  /** Seconds after registration during which change-number is blocked. */
  @JvmStatic
  @get:JvmName("changeNumberPostRegistrationWaitingPeriodSeconds")
  val changeNumberPostRegistrationWaitingPeriodSeconds: Long by remoteLong(
    key = "global.changeNumber.postRegistrationWaitingPeriodSeconds",
    defaultValue = 3600,
    hotSwappable = true
  )

  /** A json string representing possible transcoding configurations for videos */
  @JvmStatic
  @get:JvmName("transcodeConfig")
  val transcodeConfig: String by remoteString(
    key = "client.attachments.videoTranscodingConfiguration",
    defaultValue = "",
    hotSwappable = true
  )

  /** The maximum allowed difference, in seconds, between our local clock and the server's clock before we block the app and prompt the user to fix their clock. */
  @JvmStatic
  @get:JvmName("maxAllowedClockSkewSeconds")
  val maxAllowedClockSkewSeconds: Long by remoteLong(
    key = "client.maxAllowedClockSkewSeconds",
    defaultValue = 24.hours.inWholeSeconds,
    hotSwappable = true
  )

  /** Whether to enable Jetpack telecom integration for 1:1 calls */
  @JvmStatic
  @get:JvmName("useJetPackTelecom")
  val useJetPackTelecom: Boolean by remoteBoolean(
    key = "android.calling.useJetPackTelecom.2",
    defaultValue = false,
    hotSwappable = false
  )

  /** Comma-separated manufacturers allowed to use Jetpack telecom. Empty allows none. */
  val telecomManufacturerAllowlist: String by remoteString(
    key = "android.calling.telecomAllowList.2",
    defaultValue = "",
    hotSwappable = false
  )

  /** The minimum SDK version required to enable Jetpack telecom integration */
  val telecomMinSdkVersion: Int by remoteInt(
    key = "android.calling.telecomMinSdkVersion.2",
    defaultValue = 34,
    hotSwappable = false
  )

  @JvmStatic
  @get:JvmName("startCallServiceWhileRinging")
  val startCallServiceWhileRinging: Boolean by remoteBoolean(
    key = "android.calling.startServiceWhileRinging.2",
    defaultValue = false,
    hotSwappable = true
  )

  /** Whether to enable SVC in group calls. */
  @JvmStatic
  @get:JvmName("enableSvc")
  val enableSvc: Boolean by remoteBoolean(
    key = "android.calling.enableSvc",
    defaultValue = false,
    hotSwappable = true
  )

  /** The SVC mode to use in group calls. */
  @JvmStatic
  @get:JvmName("svcMode")
  val svcMode: String by remoteString(
    key = "android.calling.svcMode",
    defaultValue = "L3T3_KEY",
    hotSwappable = true
  )

  /** The screenshare SVC mode to use in group calls. */
  @JvmStatic
  @get:JvmName("svcModeForScreenshare")
  val svcModeForScreenshare: String by remoteString(
    key = "android.calling.svcModeForScreenshare",
    defaultValue = "L1T3",
    hotSwappable = true
  )

  /** Maximum bitrate to use in SVC group calls. */
  @JvmStatic
  @get:JvmName("svcMaxBitrateBps")
  val svcMaxBitrateBps: Int by remoteInt(
    key = "android.calling.svcMaxBitrateBps",
    defaultValue = 0,
    hotSwappable = true
  )

  /** Interval to send unread reminder notifications **/
  val unreadReminderIntervalSeconds: Long by remoteLong(
    key = "client.unreadReminderIntervalSeconds",
    defaultValue = 3.days.inWholeSeconds,
    hotSwappable = true
  )

  /** The maximum number of authenticator apps a user can have on their account. */
  val maxTotpApps: Int by remoteInt(
    key = "global.maxTotpApps",
    defaultValue = 2,
    hotSwappable = true
  )

  /**
   * The maximum number of two-factor methods of every kind, authenticator apps and passkeys alike, a user can have on
   * their account. Every method counts against this, so it's the limit on the total rather than on any one kind.
   */
  val maxTwoFactorMethods: Int by remoteInt(
    key = "global.maxMfaKeys",
    defaultValue = 10,
    hotSwappable = true
  )

  /**
   * The minimum time between syncing storage service while the app is in the background.
   */
  val storageServiceBackgroundSyncInterval: Duration by remoteDuration(
    key = "android.storageServiceBackgroundSyncIntervalSeconds",
    defaultValue = 6.hours,
    hotSwappable = true,
    durationUnit = DurationUnit.SECONDS
  )

  /** Whether to use the compose media overview in place of the original one. */
  @JvmStatic
  @get:JvmName("useNewMediaOverview")
  val useNewMediaOverview: Boolean by remoteBoolean(
    key = "android.newMediaOverview",
    defaultValue = false,
    hotSwappable = true
  )

  /** Whether to automatically turn on screen security when an assistant app requests the contents of the screen. */
  val automaticScreenSecurity: Boolean by remoteBoolean(
    key = "android.automaticScreenSecurity.3",
    defaultValue = false,
    hotSwappable = true
  )

  /** Whether contacts can be hidden, listed and unhidden, and deleted outright. */
  val contactDelete: Boolean by remoteBoolean(
    key = "android.contactDelete",
    defaultValue = false,
    hotSwappable = true
  )

  /** Whether a group message can be replied to privately, in the 1:1 chat with its author. */
  @JvmStatic
  @get:JvmName("replyPrivately")
  val replyPrivately: Boolean by remoteBoolean(
    key = "android.replyPrivately",
    defaultValue = false,
    hotSwappable = true
  )

  /** Turns off the persisted auth websocket connection cooldown and falls back to the old in-memory reconnect backoff. */
  val connectionCooldownKilled: Boolean by remoteBoolean(
    key = "android.connectionCooldown.kill",
    defaultValue = false,
    hotSwappable = true
  )

  /** Whether admins can choose to delete messages when removing a member or ending a group. */
  val groupDeleteDataSend: Boolean by remoteBoolean(
    key = "android.groupDeleteData.send",
    defaultValue = false,
    hotSwappable = true
  )

  /** Whether to allow deleting messages when removing a member or ending a group even if some members lack the capability. */
  val groupDeleteDataSkipCapabilityCheck: Boolean by remoteBoolean(
    key = "android.groupDeleteData.skipCapabilityCheck",
    defaultValue = false,
    hotSwappable = true
  )

  /** Whether to fetch and upload profiles with the libsignal profiles v2 endpoints. */
  @JvmStatic
  @get:JvmName("profilesV2")
  val profilesV2: Boolean by remoteBoolean(
    key = "android.profilesV2",
    defaultValue = false,
    hotSwappable = true
  )
  // endregion
}
