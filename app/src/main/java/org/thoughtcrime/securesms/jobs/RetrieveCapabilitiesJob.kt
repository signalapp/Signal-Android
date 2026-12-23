/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.jobs

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.logging.Log
import org.signal.libsignal.net.DeviceCapability
import org.signal.libsignal.net.RequestResult
import org.signal.libsignal.net.RequestUnauthorizedException
import org.signal.libsignal.net.ServiceIdNotFoundException
import org.signal.libsignal.net.UserBasedAuthorization
import org.signal.libsignal.zkgroup.groupsend.GroupSendFullToken
import org.signal.libsignal.zkgroup.profiles.ProfileKey
import org.signal.network.crypto.UnidentifiedAccess
import org.thoughtcrime.securesms.crypto.ProfileKeyUtil
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.jobmanager.CoroutineJob
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobmanager.impl.DataRestoreConstraint
import org.thoughtcrime.securesms.jobmanager.impl.NetworkConstraint
import org.thoughtcrime.securesms.jobs.protos.RetrieveCapabilitiesJobData
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.net.SignalNetwork
import org.thoughtcrime.securesms.recipients.Recipient
import org.whispersystems.signalservice.api.profiles.SignalServiceProfile
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.toKotlinDuration

/**
 * Retrieves the capabilities of other accounts, which aren't part of a v2 profile. Enqueued by [RetrieveProfileJobV2] to run alongside its profile fetches.
 *
 * There's no bulk endpoint, but all of the recipients are still handled by one job to keep from flooding the job queue.
 *
 * Requests are authorized with the access key derived from the recipient's profile key. If we have no profile key or the access key is rejected, we fall back
 * to a group send token from a group we share with them.
 */
class RetrieveCapabilitiesJob private constructor(
  parameters: Parameters,
  private val recipientIds: MutableSet<RecipientId>
) : CoroutineJob(parameters) {

  companion object {
    const val KEY = "RetrieveCapabilitiesJob"
    private val TAG = Log.tag(RetrieveCapabilitiesJob::class)

    private const val MAX_PARALLEL_FETCHES = 32
  }

  constructor(recipientIds: Set<RecipientId>) : this(
    parameters = Parameters.Builder()
      .addConstraint(NetworkConstraint.KEY)
      .addConstraint(DataRestoreConstraint.KEY)
      .setMaxAttempts(3)
      .build(),
    recipientIds = recipientIds.toMutableSet()
  )

  override fun serialize(): ByteArray? {
    return RetrieveCapabilitiesJobData(recipientIds = recipientIds.map { it.toLong() }).encode()
  }

  override fun getFactoryKey(): String = KEY

  override fun onFailure() = Unit

  override suspend fun doRun(): Result {
    if (!SignalStore.account.isRegistered) {
      Log.w(TAG, "Unregistered. Skipping.")
      return Result.success()
    }

    val targets: List<FetchTarget> = Recipient.resolvedList(recipientIds).mapNotNull { recipient ->
      val aci = recipient.aci.orElse(null)
      val profileKey = ProfileKeyUtil.profileKeyOrNull(recipient.profileKey)
      if (aci != null) FetchTarget(recipient.id, aci, profileKey) else null
    }

    val outcomes: List<Pair<FetchTarget, FetchOutcome>> = fetchAll(targets)

    val fetched: List<Pair<RecipientId, Set<DeviceCapability>>> = outcomes.mapNotNull { (target, outcome) -> if (outcome is FetchOutcome.Fetched) target.recipientId to outcome.capabilities else null }
    val retryableIds: Set<RecipientId> = outcomes.filter { it.second is FetchOutcome.RetryableFailure }.map { it.first.recipientId }.toSet()
    val retryAfter: Duration? = outcomes.firstNotNullOfOrNull { (it.second as? FetchOutcome.RetryableFailure)?.retryAfter }

    fetched.chunked(150).forEach { chunk ->
      SignalDatabase.runInTransaction {
        for ((recipientId, capabilities) in chunk) {
          SignalDatabase.recipients.setCapabilities(recipientId, capabilities.toProfileCapabilities())
        }
      }
    }

    Log.d(TAG, "Started with ${recipientIds.size} recipient(s). Fetched capabilities for ${fetched.size} of ${targets.size} eligible. Will retry ${retryableIds.size}.")

    recipientIds.clear()
    recipientIds.addAll(retryableIds)

    return if (recipientIds.isNotEmpty()) {
      Result.retry(retryAfter?.inWholeMilliseconds ?: defaultBackoff())
    } else {
      Result.success()
    }
  }

  /**
   * Fetches every set of capabilities in parallel. Once any request reports a rate limit, the requests that haven't started yet are skipped.
   */
  private suspend fun fetchAll(targets: List<FetchTarget>): List<Pair<FetchTarget, FetchOutcome>> = coroutineScope {
    val semaphore = Semaphore(MAX_PARALLEL_FETCHES)
    val stopEarly = AtomicBoolean(false)

    targets
      .map { target ->
        async {
          semaphore.withPermit {
            if (stopEarly.get()) {
              return@withPermit target to FetchOutcome.RetryableFailure(null)
            }

            val outcome = fetch(target)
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

  private suspend fun fetch(target: FetchTarget): FetchOutcome {
    if (target.profileKey != null) {
      val outcome = fetch(target, UserBasedAuthorization.AccessKey(UnidentifiedAccess.deriveAccessKeyFrom(target.profileKey)))
      if (outcome != FetchOutcome.Unauthorized) {
        return outcome
      }
    }

    val groupSendToken = findGroupSendToken(target.recipientId)
    if (groupSendToken == null) {
      Log.w(TAG, "Unable to authorize a capabilities fetch for ${target.recipientId} with an access key, and we have no group send token for them. Skipping it.")
      return FetchOutcome.Skipped
    }

    val outcome = fetch(target, UserBasedAuthorization.GroupSend(groupSendToken))
    if (outcome == FetchOutcome.Unauthorized) {
      Log.w(TAG, "Our group send token for ${target.recipientId} was rejected. Skipping it.")
      return FetchOutcome.Skipped
    }

    return outcome
  }

  private suspend fun fetch(target: FetchTarget, auth: UserBasedAuthorization): FetchOutcome {
    return when (val result = SignalNetwork.profileApiV2.getCapabilities(target.aci, auth)) {
      is RequestResult.Success -> {
        FetchOutcome.Fetched(result.result)
      }
      is RequestResult.NonSuccess -> {
        when (result.error) {
          is RequestUnauthorizedException -> {
            FetchOutcome.Unauthorized
          }
          is ServiceIdNotFoundException -> {
            Log.w(TAG, "No account for ${target.recipientId}. Skipping it.")
            FetchOutcome.Skipped
          }
        }
      }
      is RequestResult.RetryableNetworkError -> {
        FetchOutcome.RetryableFailure(result.retryAfter?.toKotlinDuration())
      }
      is RequestResult.ApplicationError -> {
        Log.w(TAG, "Unexpected error fetching capabilities for ${target.recipientId}. Skipping it.", result.cause)
        FetchOutcome.Skipped
      }
    }
  }

  /**
   * A token from any group we share with the recipient that has an unexpired endorsement for them.
   */
  private fun findGroupSendToken(recipientId: RecipientId): GroupSendFullToken? {
    val now = System.currentTimeMillis()

    return SignalDatabase.groups.getPushGroupsContainingMember(recipientId)
      .filter { it.isV2Group && it.groupSendEndorsementExpiration > now }
      .firstNotNullOfOrNull { SignalDatabase.groups.getGroupSendFullToken(it.id.requireV2(), recipientId) }
  }

  private fun Set<DeviceCapability>.toProfileCapabilities(): SignalServiceProfile.Capabilities {
    return SignalServiceProfile.Capabilities(
      storage = contains(DeviceCapability.STORAGE),
      usernameSyncMessages = contains(DeviceCapability.USERNAME_CHANGE_SYNC_MESSAGE),
      optionalPhoneNumber = contains(DeviceCapability.OPTIONAL_PHONE_NUMBER),
      replyPrivately = contains(DeviceCapability.REPLY_PRIVATELY),
      adminRemoveAndDelete = contains(DeviceCapability.ADMIN_REMOVE_AND_DELETE)
    )
  }

  private class FetchTarget(val recipientId: RecipientId, val aci: ACI, val profileKey: ProfileKey?)

  private sealed interface FetchOutcome {
    class Fetched(val capabilities: Set<DeviceCapability>) : FetchOutcome

    class RetryableFailure(val retryAfter: Duration?) : FetchOutcome

    /** The authorization we used was rejected. A different one might work. */
    data object Unauthorized : FetchOutcome

    /** Failed in a way that retrying won't fix. */
    data object Skipped : FetchOutcome
  }

  class Factory : Job.Factory<RetrieveCapabilitiesJob> {
    override fun create(parameters: Parameters, serializedData: ByteArray?): RetrieveCapabilitiesJob {
      val data = RetrieveCapabilitiesJobData.ADAPTER.decode(serializedData!!)
      val recipientIds: MutableSet<RecipientId> = data.recipientIds.map { RecipientId.from(it) }.toMutableSet()

      return RetrieveCapabilitiesJob(parameters, recipientIds)
    }
  }
}
