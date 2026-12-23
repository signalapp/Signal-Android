/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.jobs

import arrow.core.getOrElse
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.ExpiringProfileCredentialUtil
import org.signal.core.util.Stopwatch
import org.signal.core.util.logging.Log
import org.signal.libsignal.net.Badge
import org.signal.libsignal.net.FetchedProfile
import org.signal.libsignal.net.RequestResult
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.zkgroup.profiles.ExpiringProfileKeyCredential
import org.signal.libsignal.zkgroup.profiles.ProfileKey
import org.signal.network.crypto.UnidentifiedAccess
import org.signal.network.service.ProfileError
import org.thoughtcrime.securesms.badges.Badges
import org.thoughtcrime.securesms.crypto.ProfileKeyUtil
import org.thoughtcrime.securesms.database.RecipientTable
import org.thoughtcrime.securesms.database.RecipientTable.PhoneNumberSharingState
import org.thoughtcrime.securesms.database.RecipientTable.SealedSenderAccessMode
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.IdentityRecord
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobmanager.CoroutineJob
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobmanager.impl.DataRestoreConstraint
import org.thoughtcrime.securesms.jobmanager.impl.NetworkConstraint
import org.thoughtcrime.securesms.jobs.protos.RetrieveProfileJobV2Data
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.net.SignalNetwork
import org.thoughtcrime.securesms.notifications.v2.ConversationId.Companion.forConversation
import org.thoughtcrime.securesms.profiles.ProfileName
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.RecipientCreator
import org.thoughtcrime.securesms.storage.StorageSyncHelper
import org.thoughtcrime.securesms.util.IdentityUtil
import org.whispersystems.signalservice.api.crypto.ProfileCipher
import org.whispersystems.signalservice.api.profiles.SignalServiceProfile
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.toKotlinDuration
import org.signal.core.models.badges.Badge as AppBadge

/**
 * Retrieves profiles with the profiles v2 endpoints and sets the appropriate local fields. The v2 counterpart to [RetrieveProfileJob].
 *
 * The v2 endpoints can only fetch a profile for an ACI that we have a profile key for. Nobody else has a profile we can read, so all we do for them is
 * check for a new identity key with an [IdentityCheckJob]. The same goes for a profile we can't read with the key we have, where we also turn off sealed
 * sender, since our access key is derived from the same profile key.
 *
 * v2 profiles don't include capabilities, so those are fetched in parallel by a [RetrieveCapabilitiesJob].
 *
 * Don't create this directly. Use the methods on [RetrieveProfileJob], which pick the right job. Once enqueued, this fetches with v2 even if the flag is later
 * turned off.
 */
class RetrieveProfileJobV2 private constructor(
  parameters: Parameters,
  private val recipientIds: MutableSet<RecipientId>,
  private val mode: Mode
) : CoroutineJob(parameters) {

  companion object {
    const val KEY = "RetrieveProfileJobV2"
    private val TAG = Log.tag(RetrieveProfileJobV2::class)

    private const val MAX_PARALLEL_FETCHES = 32

    private val PROFILE_FETCH_DEBOUNCE_TIME = 5.minutes
  }

  internal constructor(recipientIds: Set<RecipientId>, mode: Mode) : this(
    parameters = Parameters.Builder()
      .addConstraint(NetworkConstraint.KEY)
      .addConstraint(DataRestoreConstraint.KEY)
      .apply {
        if (recipientIds.size < 5) {
          setQueue(RetrieveProfileJob.buildQueueName(recipientIds))
          setMaxInstancesForQueue(2)
        }
      }
      .setMaxAttempts(3)
      .build(),
    recipientIds = recipientIds.toMutableSet(),
    mode = mode
  )

  override fun serialize(): ByteArray? {
    return RetrieveProfileJobV2Data(
      recipientIds = recipientIds.map { it.toLong() },
      mode = mode.proto
    ).encode()
  }

  override fun getFactoryKey(): String = KEY

  override fun onFailure() = Unit

  override suspend fun doRun(): Result {
    if (!SignalStore.account.isRegistered) {
      Log.w(TAG, "Unregistered. Skipping.")
      return Result.success()
    }

    val stopwatch = Stopwatch("RetrieveProfileV2")
    val now = System.currentTimeMillis().milliseconds

    val debounceThreshold = (now - PROFILE_FETCH_DEBOUNCE_TIME).takeUnless { mode.skipDebounce }
    val unregisteredDebounceThreshold = (now - RetrieveProfileJob.UNREGISTERED_PROFILE_FETCH_DEBOUNCE_TIME).takeUnless { mode.skipDebounce }
    val recipientsToFetch = SignalDatabase
      .recipients
      .getRecordsForProfileFetch(recipientIds, debounceThreshold, unregisteredDebounceThreshold)
      .map { RecipientCreator.forRecord(it) }
    stopwatch.split("resolve")

    if (recipientsToFetch.isEmpty()) {
      Log.i(TAG, "All ${recipientIds.size} recipients have been fetched recently (within $PROFILE_FETCH_DEBOUNCE_TIME) or are not eligible. Skipping network requests.")
      return Result.success()
    }

    val targets: List<FetchTarget> = recipientsToFetch.mapNotNull { recipient ->
      val aci = recipient.aci.orElse(null)
      val profileKey = ProfileKeyUtil.profileKeyOrNull(recipient.profileKey)

      if (aci != null && profileKey != null) {
        FetchTarget(recipient, aci, profileKey)
      } else {
        null
      }
    }

    if (runAttempt == 0) {
      AppDependencies.jobManager.add(RetrieveCapabilitiesJob(recipientsToFetch.map { it.id }.toSet()))
    }

    val unfetchableIds: Set<RecipientId> = recipientsToFetch.map { it.id }.toSet() - targets.map { it.recipient.id }.toSet()

    val syncConfirmedIdentityKey = mode == Mode.FORCE_FULL_REFRESH
    val etags: Map<RecipientId, ByteArray> = if (mode == Mode.FORCE_FULL_REFRESH) {
      emptyMap()
    } else {
      SignalDatabase.recipients.getProfileEtags(targets.map { it.recipient.id })
    }
    stopwatch.split("requests")

    val outcomes: List<Pair<FetchTarget, FetchOutcome>> = fetchAll(targets, etags)
    stopwatch.split("responses")

    val changed: List<Pair<FetchTarget, FetchOutcome.Changed>> = outcomes.mapNotNull { (target, outcome) -> if (outcome is FetchOutcome.Changed) target to outcome else null }
    val unchanged: List<Pair<FetchTarget, FetchOutcome.Unchanged>> = outcomes.mapNotNull { (target, outcome) -> if (outcome is FetchOutcome.Unchanged) target to outcome else null }
    val unregisteredIds: Set<RecipientId> = outcomes.filter { it.second is FetchOutcome.Unregistered }.map { it.first.recipient.id }.toSet()
    val retryableIds: Set<RecipientId> = outcomes.filter { it.second is FetchOutcome.RetryableFailure }.map { it.first.recipient.id }.toSet()
    val retryAfter: Duration? = outcomes.firstNotNullOfOrNull { (it.second as? FetchOutcome.RetryableFailure)?.retryAfter }
    val unreadableIds: Set<RecipientId> = outcomes.filter { it.second is FetchOutcome.Unreadable }.map { it.first.recipient.id }.toSet()

    val badgeIds: Set<String> = changed.flatMap { it.second.fetched.profile.badgeIds }.toSet()
    val badgeConfiguration: Map<String, Badge>? = if (badgeIds.isNotEmpty()) fetchBadgeConfiguration(badgeIds) else emptyMap()
    stopwatch.split("badges")

    val avatarJobs = mutableListOf<RetrieveProfileAvatarJob>()
    var anyUpdated = false
    changed.chunked(150).forEach { chunk ->
      val updates: List<ResolvedUpdate?> = chunk.map { (target, outcome) ->
        val badges: List<AppBadge>? = badgeConfiguration?.let { resolveBadges(outcome.fetched.profile.badgeIds, it) }
        buildProfileUpdate(target, outcome, badges)
      }

      SignalDatabase.runInTransaction {
        chunk.zip(updates).forEach { (entry, update) ->
          val (target, outcome) = entry

          if (update != null) {
            SignalDatabase.recipients.applyProfileUpdate(target.recipient.id, update.profileUpdate)
            update.profileNameResult?.let { handleProfileNameSideEffects(target.recipient, it) }
            anyUpdated = true
          }

          val avatarUrl = outcome.fetched.profile.avatar?.takeIf { it.isNotEmpty() }
          if (avatarUrl != target.recipient.profileAvatar) {
            avatarJobs += RetrieveProfileAvatarJob(target.recipient, avatarUrl)
            anyUpdated = true
          }

          val badgesResolved = badgeConfiguration != null && badgeConfiguration.keys.containsAll(outcome.fetched.profile.badgeIds)
          SignalDatabase.recipients.setProfileEtag(target.recipient.id, target.profileKey, outcome.fetched.etag.takeIf { badgesResolved })
        }
      }
    }

    for ((target, outcome) in unchanged) {
      if (outcome.credential != null) {
        SignalDatabase.recipients.setProfileKeyCredential(target.recipient.id, target.profileKey, outcome.credential)
      }
    }
    stopwatch.split("process")

    val successIds: Set<RecipientId> = (changed.map { it.first.recipient.id } + unchanged.map { it.first.recipient.id }).toSet()
    SignalDatabase.recipients.markProfilesFetched(successIds + unregisteredIds + unreadableIds + unfetchableIds, System.currentTimeMillis())
    stopwatch.split("mark-fetched")

    val newlyRegisteredIds: Set<RecipientId> = outcomes
      .asSequence()
      .filter { it.second is FetchOutcome.Changed || it.second is FetchOutcome.Unchanged || it.second is FetchOutcome.Unreadable }
      .map { it.first.recipient }
      .filterNot { it.isRegistered }
      .map { it.id }
      .toSet()

    if (newlyRegisteredIds.isNotEmpty()) {
      Log.i(TAG, "Marking ${newlyRegisteredIds.size} users as registered.")
      SignalDatabase.recipients.bulkUpdatedRegisteredStatus(newlyRegisteredIds, emptySet())
    }
    if (unregisteredIds.isNotEmpty()) {
      Log.i(TAG, "Marking ${unregisteredIds.size} users as unregistered.")
      SignalDatabase.recipients.markUnregistered(unregisteredIds)
    }
    stopwatch.split("registered-update")

    outcomes
      .filter { it.second is FetchOutcome.Unreadable && it.first.recipient.sealedSenderAccessMode != SealedSenderAccessMode.DISABLED }
      .forEach { SignalDatabase.recipients.setSealedSenderAccessMode(it.first.recipient.id, SealedSenderAccessMode.DISABLED) }

    for ((target, outcome) in changed) {
      setIdentityKey(target.recipient, outcome.fetched.identityKey, syncConfirmedIdentityKey)
    }
    stopwatch.split("identityKeys")

    Log.d(TAG, "Started with ${recipientIds.size} recipient(s). Fetched ${targets.size} with v2: ${changed.size} changed, ${unchanged.size} unchanged, ${unregisteredIds.size} unregistered, ${unreadableIds.size} unreadable. Unable to fetch ${unfetchableIds.size}. Will retry ${retryableIds.size}.")
    stopwatch.stop(TAG)

    if (avatarJobs.isNotEmpty()) {
      AppDependencies.jobManager.addAll(avatarJobs)
    }

    if (anyUpdated) {
      StorageSyncHelper.scheduleSyncForDataChange()
    }

    val identityCheckIds: Set<RecipientId> = unreadableIds + unfetchableIds
    if (identityCheckIds.isNotEmpty()) {
      AppDependencies.jobManager.add(IdentityCheckJob(identityCheckIds, syncConfirmedIdentityKey))
    }

    recipientIds.clear()
    recipientIds.addAll(retryableIds)

    return if (recipientIds.isNotEmpty()) {
      Result.retry(retryAfter?.inWholeMilliseconds ?: defaultBackoff())
    } else {
      Result.success()
    }
  }

  /**
   * The badge configuration, refreshed if it's missing any of the [badgeIds] we just saw on a profile.
   *
   * @return null if we have no configuration at all.
   */
  private suspend fun fetchBadgeConfiguration(badgeIds: Set<String>): Map<String, Badge>? {
    val configuration = SignalNetwork.profileServiceV2.getBadges().getOrElse { error ->
      Log.w(TAG, "Failed to fetch the badge configuration. Leaving badges alone. $error")
      return null
    }

    if (configuration.keys.containsAll(badgeIds)) {
      return configuration
    }

    Log.i(TAG, "Found a badge that isn't in our badge configuration. Refreshing it.")
    return SignalNetwork.profileServiceV2.getBadges(forceRefresh = true).getOrElse { error ->
      Log.w(TAG, "Failed to refresh the badge configuration. Using the one we have. $error")
      configuration
    }
  }

  /**
   * Fetches every profile in parallel. Once any request reports a failure that would affect them all, the requests that haven't started yet are skipped.
   */
  private suspend fun fetchAll(targets: List<FetchTarget>, etags: Map<RecipientId, ByteArray>): List<Pair<FetchTarget, FetchOutcome>> = coroutineScope {
    val semaphore = Semaphore(MAX_PARALLEL_FETCHES)
    val stopEarly = AtomicBoolean(false)

    targets
      .map { target ->
        async {
          semaphore.withPermit {
            if (stopEarly.get()) {
              return@withPermit target to FetchOutcome.RetryableFailure(null)
            }

            val outcome = fetch(target, etags[target.recipient.id])
            if (outcome is FetchOutcome.RetryableFailure && outcome.retryAfter != null) {
              Log.w(TAG, "Hit a rate limit! Skipping the remaining requests. Retry-After: ${outcome.retryAfter}")
              stopEarly.set(true)
            }

            target to outcome
          }
        }
      }
      .awaitAll()
  }

  private suspend fun fetch(target: FetchTarget, etag: ByteArray?): FetchOutcome {
    val recipient = target.recipient
    val accessKey = UnidentifiedAccess.deriveAccessKeyFrom(target.profileKey)

    return SignalNetwork.profileServiceV2.getProfile(target.aci, target.profileKey, etag, accessKey).fold(
      ifLeft = { error ->
        when (error) {
          is ProfileError.NotFound -> {
            resolveNotFound(target)
          }
          is ProfileError.CantBeDecoded -> {
            Log.w(TAG, "Unable to read the profile for ${recipient.id} with our profile key. Only checking their identity key.")
            FetchOutcome.Unreadable
          }
          is ProfileError.NetworkError -> {
            FetchOutcome.RetryableFailure(error.retryAfter)
          }
          is ProfileError.ApplicationError -> {
            Log.w(TAG, "Unexpected error fetching the profile for ${recipient.id}. Skipping it.", error.exception)
            FetchOutcome.Skipped
          }
          is ProfileError.InvalidProfile,
          is ProfileError.DataConflict,
          is ProfileError.UnreadableProfile,
          is ProfileError.VersionConflict,
          is ProfileError.PaymentsForbiddenInRegion -> {
            Log.w(TAG, "Unexpected error fetching the profile for ${recipient.id}. Skipping it. $error")
            FetchOutcome.Skipped
          }
        }
      },
      ifRight = { fetched ->
        val credential = fetchCredentialIfNeeded(target)

        if (fetched != null) {
          FetchOutcome.Changed(fetched, credential)
        } else {
          FetchOutcome.Unchanged(credential)
        }
      }
    )
  }

  /**
   * A profile can be missing because the account is gone, or because the account has no profile for the version of the profile key we have.
   */
  private suspend fun resolveNotFound(target: FetchTarget): FetchOutcome {
    return when (val result = SignalNetwork.profileApiV2.accountExists(target.aci)) {
      is RequestResult.Success -> {
        if (result.result) {
          Log.w(TAG, "No profile for ${target.recipient.id} at our profile key version, but the account exists. Only checking their identity key.")
          FetchOutcome.Unreadable
        } else {
          FetchOutcome.Unregistered
        }
      }
      is RequestResult.NonSuccess -> {
        error("Code branch is unreachable")
      }
      is RequestResult.RetryableNetworkError -> {
        FetchOutcome.RetryableFailure(result.retryAfter?.toKotlinDuration())
      }
      is RequestResult.ApplicationError -> {
        Log.w(TAG, "Unexpected error checking if ${target.recipient.id} is registered. Skipping it.", result.cause)
        FetchOutcome.Skipped
      }
    }
  }

  private suspend fun fetchCredentialIfNeeded(target: FetchTarget): ExpiringProfileKeyCredential? {
    if (ExpiringProfileCredentialUtil.isValid(target.recipient.expiringProfileKeyCredential)) {
      return null
    }

    return when (val result = SignalNetwork.profileApiV2.getProfileKeyCredential(target.aci, target.profileKey)) {
      is RequestResult.Success -> {
        result.result
      }
      is RequestResult.NonSuccess -> {
        Log.w(TAG, "Unable to fetch a profile key credential for ${target.recipient.id}: ${result.error}")
        null
      }
      is RequestResult.RetryableNetworkError -> {
        Log.w(TAG, "Network error fetching a profile key credential for ${target.recipient.id}. Will try again on the next fetch.", result.networkError)
        null
      }
      is RequestResult.ApplicationError -> {
        Log.w(TAG, "Unexpected error fetching a profile key credential for ${target.recipient.id}.", result.cause)
        null
      }
    }
  }

  /**
   * @param badges The recipient's badges, or null if we were unable to resolve them and they should be left alone.
   * @return null if nothing we store has changed.
   */
  private fun buildProfileUpdate(target: FetchTarget, outcome: FetchOutcome.Changed, badges: List<AppBadge>?): ResolvedUpdate? {
    val recipient = target.recipient
    val fetched = outcome.fetched
    val profile = fetched.profile

    val accessMode = deriveUnidentifiedAccessMode(target.profileKey, fetched.unidentifiedAccessKeyFingerprint, fetched.unrestrictedUnidentifiedAccess)
    if (accessMode != recipient.sealedSenderAccessMode) {
      Log.i(TAG, "Marking recipient UD status as ${accessMode.name}.")
    }

    if (badges != null && badges.size != recipient.badges.size) {
      Log.i(TAG, "Likely change in badges for ${recipient.id}. Going from ${recipient.badges.size} badge(s) to ${badges.size}.")
    }

    val remoteProfileName = ProfileName.fromParts(profile.givenName, profile.familyName)
    val profileNameResult = if (remoteProfileName.isEmpty) {
      Log.w(TAG, "No name set on the profile for ${recipient.id} -- Leaving it alone")
      null
    } else {
      resolveProfileName(recipient, remoteProfileName)
    }

    val remotePhoneNumberSharing = when (profile.phoneNumberSharing) {
      true -> {
        PhoneNumberSharingState.ENABLED
      }
      false -> {
        PhoneNumberSharingState.DISABLED
      }
      null -> {
        PhoneNumberSharingState.UNKNOWN
      }
    }

    val nameChanged = profileNameResult?.changed == true
    val aboutChanged = recipient.about.orEmpty() != profile.about || recipient.aboutEmoji.orEmpty() != profile.aboutEmoji
    val badgesChanged = badges != null && badges != recipient.badges
    val accessModeChanged = accessMode != recipient.sealedSenderAccessMode
    val phoneNumberSharingChanged = remotePhoneNumberSharing != recipient.phoneNumberSharing
    val clearUsername = (recipient.username.isPresent && recipient.hasPersistentDisplayName(context)) || nameChanged
    val clearSharedName = (!recipient.sharedName.isEmpty && recipient.hasDisplayNameOutrankingSharedName()) || nameChanged

    if (phoneNumberSharingChanged) {
      Log.i(TAG, "Updating phone number sharing state for ${recipient.id} to $remotePhoneNumberSharing")
    }

    val hasChanges = profileNameResult != null ||
      aboutChanged ||
      badgesChanged ||
      accessModeChanged ||
      phoneNumberSharingChanged ||
      outcome.credential != null ||
      (clearUsername && recipient.username.isPresent) ||
      (clearSharedName && !recipient.sharedName.isEmpty)

    if (!hasChanges) {
      return null
    }

    return ResolvedUpdate(
      profileUpdate = RecipientTable.ProfileUpdate(
        profileName = if (nameChanged) remoteProfileName else null,
        about = if (aboutChanged) Pair(profile.about, profile.aboutEmoji) else null,
        badges = if (badgesChanged) badges else null,
        sealedSenderAccessMode = if (accessModeChanged) accessMode else null,
        phoneNumberSharing = if (phoneNumberSharingChanged) remotePhoneNumberSharing else null,
        expiringProfileKeyCredential = outcome.credential?.let { Pair(target.profileKey, it) },
        clearUsername = clearUsername,
        clearSharedName = clearSharedName
      ),
      profileNameResult = profileNameResult
    )
  }

  private fun deriveUnidentifiedAccessMode(profileKey: ProfileKey, unidentifiedAccessKeyFingerprint: ByteArray?, unrestrictedUnidentifiedAccess: Boolean): SealedSenderAccessMode {
    return if (unrestrictedUnidentifiedAccess && unidentifiedAccessKeyFingerprint != null) {
      SealedSenderAccessMode.UNRESTRICTED
    } else if (unidentifiedAccessKeyFingerprint != null && ProfileCipher(profileKey).verifyUnidentifiedAccess(unidentifiedAccessKeyFingerprint)) {
      SealedSenderAccessMode.ENABLED
    } else {
      SealedSenderAccessMode.DISABLED
    }
  }

  /**
   * Profiles only carry badge ids, so the rest comes from the badge configuration. Badges on someone else's profile are always visible, and we aren't told
   * when they expire.
   */
  private fun resolveBadges(badgeIds: List<String>, badgeConfiguration: Map<String, Badge>): List<AppBadge> {
    return badgeIds
      .mapNotNull { badgeConfiguration[it] }
      .filter { it.sprites6.size == 6 }
      .map { badge ->
        Badges.fromServiceBadge(
          SignalServiceProfile.Badge(
            id = badge.id,
            category = badge.category,
            name = badge.name,
            description = badge.description,
            sprites6 = badge.sprites6,
            visible = true
          )
        )
      }
  }

  /**
   * Compares a non-empty [remoteProfileName] to what we have stored.
   *
   * @return null if there's nothing to do.
   */
  private fun resolveProfileName(recipient: Recipient, remoteProfileName: ProfileName): ProfileNameResult? {
    val localProfileName = recipient.profileName
    val changed = remoteProfileName != localProfileName

    val learnedFirstTime = localProfileName.isEmpty &&
      !recipient.isSystemContact &&
      recipient.isProfileSharing &&
      !recipient.isGroup &&
      !recipient.isSelf

    val previousName: PreviousName? = if (learnedFirstTime) {
      recipient.sharedName.takeUnless { it.isEmpty }?.let { PreviousName.SharedName(it.toString()) }
        ?: SignalDatabase.recipients.getUsername(recipient.id)?.let { PreviousName.Username(it) }
        ?: SignalDatabase.recipients.getE164sForIds(listOf(recipient.id)).firstOrNull()?.let { PreviousName.E164(it) }
    } else {
      null
    }

    return if (changed) {
      ProfileNameResult(remoteProfileName, localProfileName, changed = true, learnedFirstTime, previousName)
    } else if (learnedFirstTime) {
      ProfileNameResult(remoteProfileName, localProfileName, changed = false, learnedFirstTime, previousName)
    } else {
      null
    }
  }

  private fun handleProfileNameSideEffects(recipient: Recipient, result: ProfileNameResult) {
    if (result.learnedFirstTime) {
      val previous = result.previousName
      if (previous == null) {
        Log.w(TAG, "Learned profile name for first time, but have no previous name for ${recipient.id}")
      } else {
        Log.i(TAG, "Learned profile name for first time, inserting event")
        when (previous) {
          is PreviousName.SharedName -> SignalDatabase.messages.insertLearnedProfileNameChangeMessage(recipient, sharedName = previous.sharedName)
          is PreviousName.Username -> SignalDatabase.messages.insertLearnedProfileNameChangeMessage(recipient, username = previous.username)
          is PreviousName.E164 -> SignalDatabase.messages.insertLearnedProfileNameChangeMessage(recipient, e164 = previous.e164)
        }
      }
    }

    if (result.changed) {
      Log.i(TAG, "Profile name updated. Writing new value.")

      val remoteDisplayName = result.remoteProfileName.toString()
      val localDisplayName = result.localProfileName.toString()
      val writeChangeEvent = !recipient.isBlocked &&
        !recipient.isGroup &&
        !recipient.isSelf &&
        localDisplayName.isNotEmpty() &&
        remoteDisplayName != localDisplayName

      if (writeChangeEvent) {
        Log.i(TAG, "Writing a profile name change event for ${recipient.id}")
        SignalDatabase.messages.insertProfileNameChangeMessages(recipient, remoteDisplayName, localDisplayName)
      } else {
        Log.i(TAG, "Name changed, but wasn't relevant to write an event. blocked: ${recipient.isBlocked}, group: ${recipient.isGroup}, self: ${recipient.isSelf}, firstSet: ${localDisplayName.isEmpty()}, displayChange: ${remoteDisplayName != localDisplayName}")
      }

      if (writeChangeEvent || localDisplayName.isEmpty()) {
        AppDependencies.databaseObserver.notifyConversationListListeners()
        val threadId = SignalDatabase.threads.getThreadIdFor(recipient.id)
        if (threadId != null) {
          SignalDatabase.runPostSuccessfulTransaction {
            AppDependencies.messageNotifier.updateNotification(context, forConversation(threadId))
          }
        }
      }
    }
  }

  /**
   * Saves the identity key from a profile if it differs from the one we have. Does nothing if we've never seen an identity key for the recipient.
   *
   * @param syncConfirmedIdentityKey If true and the key matches ours, the recipient is synced to storage service so a conflicting peer record gets replaced.
   */
  private fun setIdentityKey(recipient: Recipient, identityKey: IdentityKey, syncConfirmedIdentityKey: Boolean) {
    val existingIdentityKey = AppDependencies.protocolStore.aci().identities().getIdentityRecord(recipient)
      .map { (_, identityKey): IdentityRecord -> identityKey }
      .orElse(null)

    if (existingIdentityKey == null) {
      Log.w(TAG, "Still first use for ${recipient.id}")
      return
    }

    if (existingIdentityKey == identityKey) {
      if (syncConfirmedIdentityKey) {
        Log.i(TAG, "Server confirmed our identity key for ${recipient.id}. Syncing it so the conflicting peer record is replaced.")
        SignalDatabase.recipients.markNeedsSync(recipient.id)
        StorageSyncHelper.scheduleSyncForDataChange()
      }
      return
    }

    IdentityUtil.saveIdentity(recipient.requireServiceId().toString(), identityKey)
  }

  private class FetchTarget(val recipient: Recipient, val aci: ACI, val profileKey: ProfileKey)

  private class ResolvedUpdate(val profileUpdate: RecipientTable.ProfileUpdate, val profileNameResult: ProfileNameResult?)

  private sealed interface FetchOutcome {
    /** The profile is new or different from the one our etag was for. */
    class Changed(val fetched: FetchedProfile, val credential: ExpiringProfileKeyCredential?) : FetchOutcome

    /** The profile still matches our etag. */
    class Unchanged(val credential: ExpiringProfileKeyCredential?) : FetchOutcome

    data object Unregistered : FetchOutcome

    /** The account exists, but we can't read its profile with the profile key we have. */
    data object Unreadable : FetchOutcome

    class RetryableFailure(val retryAfter: Duration?) : FetchOutcome

    /** Failed in a way that retrying won't fix. */
    data object Skipped : FetchOutcome
  }

  private data class ProfileNameResult(
    val remoteProfileName: ProfileName,
    val localProfileName: ProfileName,
    val changed: Boolean,
    val learnedFirstTime: Boolean,
    val previousName: PreviousName?
  )

  /** The name a chat displayed before we learned a profile name. */
  private sealed interface PreviousName {
    data class SharedName(val sharedName: String) : PreviousName
    data class Username(val username: String) : PreviousName
    data class E164(val e164: String) : PreviousName
  }

  enum class Mode(val proto: RetrieveProfileJobV2Data.Mode, val skipDebounce: Boolean) {
    /** Skips recipients whose profile was fetched recently. Used for routine syncs. */
    DEBOUNCED(RetrieveProfileJobV2Data.Mode.DEBOUNCED, false),

    /** Fetches every recipient, no matter how recently their profile was fetched. */
    SKIP_DEBOUNCE(RetrieveProfileJobV2Data.Mode.SKIP_DEBOUNCE, true),

    /** Skips the debounce and ignores stored etags. */
    FORCE_FULL_REFRESH(RetrieveProfileJobV2Data.Mode.FORCE_FULL_REFRESH, true);

    companion object {
      fun from(proto: RetrieveProfileJobV2Data.Mode): Mode {
        return entries.first { it.proto == proto }
      }
    }
  }

  class Factory : Job.Factory<RetrieveProfileJobV2> {
    override fun create(parameters: Parameters, serializedData: ByteArray?): RetrieveProfileJobV2 {
      val data = RetrieveProfileJobV2Data.ADAPTER.decode(serializedData!!)
      val recipientIds: MutableSet<RecipientId> = data.recipientIds.map { RecipientId.from(it) }.toMutableSet()

      return RetrieveProfileJobV2(parameters, recipientIds, Mode.from(data.mode))
    }
  }
}
