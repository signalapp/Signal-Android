/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms

import android.os.Build
import android.os.Process
import android.os.SystemClock
import org.signal.core.database.select
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.Base64
import org.signal.core.util.readToList
import org.signal.core.util.requireLong
import org.signal.core.util.requireString
import org.signal.remoteconfig.RemoteConfig
import org.signal.spinner.PluginResult
import org.signal.storage.keyvalue.KeyValueDatabase
import org.signal.storage.keyvalue.KeyValueStore
import org.thoughtcrime.securesms.database.LogDatabase
import org.thoughtcrime.securesms.database.RecipientTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.util.AppSignatureUtil

/**
 * Reads and writes live app state through the same in-memory stores the app uses, so changes apply without a restart.
 */
object StateApis {

  private const val MAX_TAG_LENGTH = 23
  private const val KV_TYPES = "blob|boolean|float|integer|long|string"
  private const val LEVELS = "VDIWE"
  private val LEVEL_PATTERN = Regex("""^\[[^\]]*\] \[[^\]]*\] \S+ \S+ \S+ ([VDIWE]) """)

  val apis: Map<String, ApiSpec> = mapOf(
    "kvGet" to ApiSpec(::kvGet, listOf(Param("key", "", placeholder = "exact key, or a LIKE pattern with %"))),
    "kvSet" to ApiSpec(
      ::kvSet,
      listOf(
        Param("key", ""),
        Param("value", "", placeholder = "blobs are base64"),
        Param("type", "", placeholder = "$KV_TYPES; blank = existing row's type"),
        Param("remove", "false")
      )
    ),
    "remoteConfig" to ApiSpec(::remoteConfig, listOf(Param("key", "", placeholder = "substring filter; blank = only overridden"))),
    "remoteConfigOverride" to ApiSpec(
      ::remoteConfigOverride,
      listOf(
        Param("key", ""),
        Param("value", "", placeholder = "blank = clear this override"),
        Param("clearAll", "false")
      )
    ),
    "recipientRefresh" to ApiSpec(::recipientRefresh, listOf(Param("id", "", placeholder = "blank = every cached recipient"))),
    "build" to ApiSpec(::build, emptyList()),
    "logs" to ApiSpec(
      ::logs,
      listOf(
        Param("since", "-60s", placeholder = "-30s, -5m, -1h or epoch millis"),
        Param("afterId", "", placeholder = "only rows after this log _id, from a previous lastId"),
        Param("tag", "", placeholder = "comma-separated, truncated to $MAX_TAG_LENGTH chars"),
        Param("grep", "", placeholder = "case-insensitive substring"),
        Param("level", "", placeholder = "V|D|I|W|E, minimum level"),
        Param("limit", "300")
      )
    )
  )

  private val store: KeyValueStore by lazy {
    val instanceField = SignalStore::class.java.getDeclaredField("instance").apply { isAccessible = true }
    val signalStore = instanceField.get(null) ?: throw IllegalStateException("SignalStore not initialized")
    val storeField = SignalStore::class.java.getDeclaredField("store").apply { isAccessible = true }
    storeField.get(signalStore) as KeyValueStore
  }

  private fun kvGet(params: ApiParams): PluginResult = guarded("kvGet") {
    val key = params.string("key") ?: return errorResult("Missing 'key'")
    store.blockUntilAllWritesFinished()

    val db = KeyValueDatabase.getInstance(AppDependencies.application).sqlCipherDatabase
    val operator = if (key.contains('%')) "LIKE" else "="
    val rows = db.rawQuery("SELECT key, type FROM key_value WHERE key $operator ? ORDER BY key", arrayOf(key)).readToList { cursor ->
      val rowKey = cursor.requireString("key")!!
      val type = kvTypeName(cursor.getInt(cursor.getColumnIndexOrThrow("type")))
      linkedMapOf("key" to rowKey, "type" to type, "value" to readValue(rowKey, type))
    }

    jsonResult(rows)
  }

  private fun kvSet(params: ApiParams): PluginResult = guarded("kvSet") {
    val key = params.string("key") ?: return errorResult("Missing 'key'")

    if (params.bool("remove", false)) {
      store.beginWrite().remove(key).commit()
      return jsonResult(mapOf("key" to key, "removed" to true))
    }

    val raw = params["value"]?.firstOrNull() ?: return errorResult("Missing 'value'")
    val type = params.string("type") ?: existingType(key) ?: return errorResult("'$key' doesn't exist yet, so pass type ($KV_TYPES)")
    val writer = store.beginWrite()

    when (type) {
      "blob" -> writer.putBlob(key, Base64.decode(raw))
      "boolean" -> writer.putBoolean(
        key,
        when (raw) {
          "1" -> true
          "0" -> false
          else -> raw.toBooleanStrictOrNull() ?: return errorResult("'$raw' is not a boolean. Use true, false, 1 or 0")
        }
      )
      "float" -> writer.putFloat(key, raw.toFloatOrNull() ?: return errorResult("'$raw' is not a valid float"))
      "integer" -> writer.putInteger(key, raw.toIntOrNull() ?: return errorResult("'$raw' is not a valid integer"))
      "long" -> writer.putLong(key, raw.toLongOrNull() ?: return errorResult("'$raw' is not a valid long"))
      "string" -> writer.putString(key, raw)
      else -> return errorResult("Unknown type '$type'. Use $KV_TYPES")
    }
    writer.commit()

    jsonResult(mapOf("key" to key, "type" to type, "value" to readValue(key, type)))
  }

  private fun remoteConfig(params: ApiParams): PluginResult = guarded("remoteConfig") {
    val filter = params.string("key")
    val overrides = RemoteConfig.overrides
    val remoteValues = RemoteConfig.memoryValues

    val configs = RemoteConfig.overridableConfigs
      .filter { (key, _) -> if (filter == null) key in overrides else key.contains(filter, ignoreCase = true) }
      .map { (key, config) ->
        linkedMapOf(
          "key" to key,
          "effective" to config.resolve()?.toString(),
          "remote" to remoteValues[key]?.toString(),
          "override" to overrides[key],
          "hotSwappable" to config.hotSwappable
        )
      }

    jsonResult(configs)
  }

  private fun remoteConfigOverride(params: ApiParams): PluginResult = guarded("remoteConfigOverride") {
    val previous = RemoteConfig.overrides
    val updated = if (params.bool("clearAll", false)) {
      emptyMap()
    } else {
      val key = params.string("key") ?: return errorResult("Missing 'key'")
      if (key !in RemoteConfig.overridableConfigs) return errorResult("'$key' is not an overridable config")
      val value = params.string("value")
      if (value == null) previous - key else previous + (key to value)
    }

    RemoteConfig.overrides = updated
    SignalStore.remoteConfig.overrides = RemoteConfig.overrides

    val needsRestart = (previous.keys + updated.keys)
      .filter { previous[it] != updated[it] }
      .mapNotNull { RemoteConfig.overridableConfigs[it] }
      .filter { !it.hotSwappable }
      .map { it.key }

    jsonResult(mapOf("overrides" to RemoteConfig.overrides, "notHotSwappable" to needsRestart))
  }

  private fun recipientRefresh(params: ApiParams): PluginResult = guarded("recipientRefresh") {
    val ids: List<RecipientId> = params.long("id")?.let { listOf(RecipientId.from(it)) }
      ?: SignalDatabase.rawDatabase.select(RecipientTable.ID).from(RecipientTable.TABLE_NAME).run().readToList { RecipientId.from(it.requireLong(RecipientTable.ID)) }

    AppDependencies.recipientCache.refresh(ids)
    jsonResult(mapOf("refreshed" to ids.size))
  }

  private fun build(params: ApiParams): PluginResult = guarded("build") {
    val context = AppDependencies.application
    val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
    val processUptimeMs = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()

    jsonResult(
      linkedMapOf(
        "package" to context.packageName,
        "flavor" to BuildConfig.FLAVOR,
        "buildType" to BuildConfig.BUILD_TYPE,
        "versionName" to BuildConfig.VERSION_NAME,
        "canonicalVersionCode" to BuildConfig.CANONICAL_VERSION_CODE,
        "gitHash" to BuildConfig.GIT_HASH,
        "lastCommitTimestamp" to BuildConfig.BUILD_TIMESTAMP,
        "installedAt" to packageInfo.lastUpdateTime,
        "signature" to AppSignatureUtil.getAppSignature(context),
        "pid" to Process.myPid(),
        "processStartedAt" to System.currentTimeMillis() - processUptimeMs,
        "device" to "${Build.MODEL} (API ${Build.VERSION.SDK_INT})",
        "registered" to SignalStore.account.isRegistered,
        "aci" to SignalStore.account.aci?.toString(),
        "currentActivity" to SpinnerActivityTracker.currentActivity?.javaClass?.simpleName
      )
    )
  }

  private fun logs(params: ApiParams): PluginResult = guarded("logs") {
    val clauses = mutableListOf<String>()
    val args = mutableListOf<String>()

    val afterId = params.long("afterId")
    if (afterId != null) {
      clauses += "_id > ?"
      args += afterId.toString()
    } else {
      clauses += "created_at >= ?"
      val since = params.string("since") ?: "-60s"
      args += (parseSince(since) ?: return errorResult("since must be epoch millis or like -30s, -5m, -1h, -1d, got '$since'")).toString()
    }

    val tags = params.list("tag").map { it.take(MAX_TAG_LENGTH) }
    if (tags.isNotEmpty()) {
      clauses += tags.joinToString(" OR ", "(", ")") { "instr(body, ?) > 0" }
      tags.forEach { args += " $it: " }
    }

    params.string("grep")?.let {
      clauses += "instr(lower(body), lower(?)) > 0"
      args += it
    }

    val levels: Set<Char>? = params.string("level")?.uppercase()?.first()?.let { min ->
      val index = LEVELS.indexOf(min)
      if (index < 0) return errorResult("level must be one of V, D, I, W, E")
      LEVELS.drop(index).toSet()
    }
    if (levels != null) {
      clauses += levels.joinToString(" OR ", "(", ")") { "instr(body, ?) > 0" }
      levels.forEach { args += " $it " }
    }

    val limit = params.int("limit") ?: 300
    val db = LogDatabase.getInstance(AppDependencies.application).sqlCipherDatabase
    val order = if (afterId != null) "ASC" else "DESC"
    val fetched = db.rawQuery(
      "SELECT _id, body FROM log WHERE ${clauses.joinToString(" AND ")} ORDER BY _id $order LIMIT $limit",
      args.toTypedArray()
    ).readToList { it.requireLong("_id") to it.requireString("body").orEmpty() }
      .let { if (afterId != null) it else it.reversed() }

    val lines = fetched
      .filter { (_, body) -> levels == null || LEVEL_PATTERN.find(body)?.groupValues?.get(1)?.first() in levels }
      .map { it.second }

    jsonResult(
      mapOf(
        "lastId" to (fetched.lastOrNull()?.first ?: afterId),
        "count" to lines.size,
        "truncated" to (fetched.size >= limit),
        "lines" to lines
      )
    )
  }

  private fun parseSince(since: String): Long? {
    if (!since.startsWith("-")) {
      return since.toLongOrNull()
    }

    val amount = since.drop(1).dropLast(1).toLongOrNull() ?: return null
    val unitMs = when (since.last()) {
      's' -> 1_000L
      'm' -> 60_000L
      'h' -> 3_600_000L
      'd' -> 86_400_000L
      else -> return null
    }
    return System.currentTimeMillis() - amount * unitMs
  }

  private fun existingType(key: String): String? {
    val db = KeyValueDatabase.getInstance(AppDependencies.application).sqlCipherDatabase
    return db.rawQuery("SELECT type FROM key_value WHERE key = ?", arrayOf(key)).use { cursor ->
      if (cursor.moveToFirst()) kvTypeName(cursor.getInt(0)) else null
    }
  }

  private fun kvTypeName(id: Int): String = KV_TYPES.split("|").getOrElse(id) { "unknown($id)" }

  private fun readValue(key: String, type: String): Any? {
    val reader = store.beginRead()
    return when (type) {
      "blob" -> reader.getBlob(key, null)?.let { Base64.encodeWithPadding(it) }
      "boolean" -> reader.getBoolean(key, false)
      "float" -> reader.getFloat(key, 0f)
      "integer" -> reader.getInteger(key, 0)
      "long" -> reader.getLong(key, 0L)
      "string" -> reader.getString(key, null)
      else -> null
    }
  }
}
