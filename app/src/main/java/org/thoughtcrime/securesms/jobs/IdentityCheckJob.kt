/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.jobs

import org.signal.core.models.ServiceId
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.logging.Log
import org.signal.libsignal.net.RequestResult
import org.signal.libsignal.protocol.IdentityKey
import org.signal.network.api.ProfileApiV2
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobmanager.CoroutineJob
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobmanager.impl.DataRestoreConstraint
import org.thoughtcrime.securesms.jobmanager.impl.NetworkConstraint
import org.thoughtcrime.securesms.jobs.protos.IdentityCheckJobData
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.net.SignalNetwork
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.storage.StorageSyncHelper
import org.thoughtcrime.securesms.util.IdentityUtil
import kotlin.time.Duration
import kotlin.time.toKotlinDuration

/**
 * Checks the identity keys we have for other accounts against the server's, saving any that changed. Enqueued by [RetrieveProfileJobV2] for the recipients
 * whose profile it couldn't fetch or read, since the profile is where it would otherwise learn about a new identity key.
 *
 * Recipients we have no identity key for are skipped.
 */
class IdentityCheckJob private constructor(
  parameters: Parameters,
  private val recipientIds: MutableSet<RecipientId>,
  private val syncConfirmedIdentityKey: Boolean
) : CoroutineJob(parameters) {

  companion object {
    const val KEY = "IdentityCheckJob"
    private val TAG = Log.tag(IdentityCheckJob::class)
  }

  /**
   * @param syncConfirmedIdentityKey If true, recipients whose key matches the server's are synced to storage service so a conflicting peer record gets replaced.
   */
  constructor(recipientIds: Set<RecipientId>, syncConfirmedIdentityKey: Boolean = false) : this(
    parameters = Parameters.Builder()
      .addConstraint(NetworkConstraint.KEY)
      .addConstraint(DataRestoreConstraint.KEY)
      .setMaxAttempts(3)
      .build(),
    recipientIds = recipientIds.toMutableSet(),
    syncConfirmedIdentityKey = syncConfirmedIdentityKey
  )

  override fun serialize(): ByteArray? {
    return IdentityCheckJobData(
      recipientIds = recipientIds.map { it.toLong() },
      syncConfirmedIdentityKey = syncConfirmedIdentityKey
    ).encode()
  }

  override fun getFactoryKey(): String = KEY

  override fun onFailure() = Unit

  override suspend fun doRun(): Result {
    if (!SignalStore.account.isRegistered) {
      Log.w(TAG, "Unregistered. Skipping.")
      return Result.success()
    }

    val identityStore = AppDependencies.protocolStore.aci().identities()
    val targets: List<CheckTarget> = Recipient.resolvedList(recipientIds).mapNotNull { recipient ->
      val serviceId = recipient.serviceId.orElse(null)
      val identityKey = identityStore.getIdentityRecord(recipient.id).map { it.identityKey }.orElse(null)
      if (serviceId != null && identityKey != null) CheckTarget(recipient.id, serviceId, identityKey) else null
    }

    val retryableIds = mutableSetOf<RecipientId>()
    var retryAfter: Duration? = null
    var changedCount = 0
    var confirmedCount = 0

    for (batch in targets.chunked(ProfileApiV2.MAX_IDENTITY_CHECK_BATCH_SIZE)) {
      when (val result = SignalNetwork.profileApiV2.checkIdentityKeys(batch.associate { it.serviceId to it.identityKey })) {
        is RequestResult.Success -> {
          val changed: Map<ServiceId, IdentityKey> = result.result
          val confirmed: List<CheckTarget> = batch.filterNot { changed.containsKey(it.serviceId) }

          for ((serviceId, identityKey) in changed) {
            IdentityUtil.saveIdentity(serviceId.toString(), identityKey)
          }

          if (syncConfirmedIdentityKey && confirmed.isNotEmpty()) {
            SignalDatabase.recipients.markNeedsSync(confirmed.map { it.recipientId })
            StorageSyncHelper.scheduleSyncForDataChange()
          }

          changedCount += changed.size
          confirmedCount += confirmed.size
        }
        is RequestResult.NonSuccess -> {
          error("Code branch is unreachable")
        }
        is RequestResult.RetryableNetworkError -> {
          retryableIds += batch.map { it.recipientId }
          retryAfter = retryAfter ?: result.retryAfter?.toKotlinDuration()
        }
        is RequestResult.ApplicationError -> {
          Log.w(TAG, "Unexpected error checking ${batch.size} identity key(s). Skipping them.", result.cause)
        }
      }
    }

    Log.d(TAG, "Started with ${recipientIds.size} recipient(s). Checked ${targets.size} with an identity key: $changedCount changed, $confirmedCount confirmed. Will retry ${retryableIds.size}.")

    recipientIds.clear()
    recipientIds.addAll(retryableIds)

    return if (recipientIds.isNotEmpty()) {
      Result.retry(retryAfter?.inWholeMilliseconds ?: defaultBackoff())
    } else {
      Result.success()
    }
  }

  private class CheckTarget(val recipientId: RecipientId, val serviceId: ServiceId, val identityKey: IdentityKey)

  class Factory : Job.Factory<IdentityCheckJob> {
    override fun create(parameters: Parameters, serializedData: ByteArray?): IdentityCheckJob {
      val data = IdentityCheckJobData.ADAPTER.decode(serializedData!!)
      val recipientIds: MutableSet<RecipientId> = data.recipientIds.map { RecipientId.from(it) }.toMutableSet()

      return IdentityCheckJob(parameters, recipientIds, data.syncConfirmedIdentityKey)
    }
  }
}
