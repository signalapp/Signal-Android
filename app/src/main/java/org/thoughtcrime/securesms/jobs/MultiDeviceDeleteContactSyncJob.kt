/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.jobs

import org.signal.core.models.ServiceId
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobmanager.CoroutineJob
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobmanager.impl.NetworkConstraint
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.net.SignalNetwork
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.util.OutgoingContent
import org.whispersystems.signalservice.internal.push.SyncMessage
import kotlin.time.Duration.Companion.days

/**
 * Tells linked devices that we deleted a contact, so they can delete them too.
 */
class MultiDeviceDeleteContactSyncJob private constructor(
  private val deleteContact: SyncMessage.DeleteContact,
  parameters: Parameters = Parameters.Builder()
    .addConstraint(NetworkConstraint.KEY)
    .setMaxAttempts(Parameters.UNLIMITED)
    .setLifespan(1.days.inWholeMilliseconds)
    .build()
) : CoroutineJob(parameters) {

  companion object {
    const val KEY = "MultiDeviceDeleteContactSyncJob"
    private val TAG = Log.tag(MultiDeviceDeleteContactSyncJob::class)

    fun enqueue(serviceId: ServiceId?) {
      if (!SignalStore.account.isMultiDevice) {
        return
      }

      if (serviceId == null) {
        Log.w(TAG, "No service ID to sync!")
        return
      }

      AppDependencies.jobManager.add(MultiDeviceDeleteContactSyncJob(SyncMessage.DeleteContact(serviceId = serviceId.toByteString())))
    }
  }

  override fun serialize(): ByteArray = deleteContact.encode()

  override fun getFactoryKey(): String = KEY

  override suspend fun doRun(): Result {
    if (!Recipient.self().isRegistered) {
      Log.w(TAG, "Not registered")
      return Result.failure()
    }

    if (!SignalStore.account.isMultiDevice) {
      Log.w(TAG, "Not multi-device")
      return Result.failure()
    }

    Log.d(TAG, "Sending delete contact sync")
    val result = SignalNetwork.messageService.sendSyncMessage(
      timestamp = System.currentTimeMillis(),
      envelopeContent = OutgoingContent.syncDeleteContact(deleteContact),
      urgent = false,
      onEncrypted = null
    )

    return result.fold(
      ifRight = { Result.success() },
      ifLeft = { error ->
        error.toSyncJobResult(TAG, "delete contact sync", defaultBackoff())
      }
    )
  }

  override fun onFailure() = Unit

  class Factory : Job.Factory<MultiDeviceDeleteContactSyncJob> {
    override fun create(parameters: Parameters, serializedData: ByteArray?): MultiDeviceDeleteContactSyncJob {
      return MultiDeviceDeleteContactSyncJob(SyncMessage.DeleteContact.ADAPTER.decode(serializedData!!), parameters)
    }
  }
}
