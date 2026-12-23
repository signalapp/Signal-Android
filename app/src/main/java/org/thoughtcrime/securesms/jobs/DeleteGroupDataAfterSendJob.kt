/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.jobs

import okio.ByteString.Companion.toByteString
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobs.protos.DeleteGroupDataAfterSendJobData

/**
 * Deletes the group send data retained after we terminate a group with delete data. Runs on the group's send queue so
 * the group update is sent before the membership, endorsements, and sender keys it needs are removed.
 */
class DeleteGroupDataAfterSendJob private constructor(
  private val groupId: GroupId.V2,
  parameters: Parameters
) : Job(parameters) {

  companion object {
    const val KEY = "DeleteGroupDataAfterSendJob"

    private val TAG = Log.tag(DeleteGroupDataAfterSendJob::class)

    @JvmStatic
    fun enqueue(groupRecipientId: RecipientId, groupId: GroupId.V2) {
      AppDependencies.jobManager.add(
        DeleteGroupDataAfterSendJob(
          groupId = groupId,
          parameters = Parameters.Builder()
            .setQueue(groupRecipientId.toQueueKey())
            .setMaxAttempts(Parameters.UNLIMITED)
            .build()
        )
      )
    }
  }

  override fun serialize(): ByteArray {
    return DeleteGroupDataAfterSendJobData(
      groupId = groupId.decodedId.toByteString()
    ).encode()
  }

  override fun getFactoryKey(): String = KEY

  override fun run(): Result {
    Log.i(TAG, "Deleting group send data for $groupId after send")
    SignalDatabase.groups.deleteGroupSendData(groupId)
    return Result.success()
  }

  override fun onFailure() {
    Log.w(TAG, "Failed to delete group data for $groupId")
  }

  class Factory : Job.Factory<DeleteGroupDataAfterSendJob> {
    override fun create(parameters: Parameters, serializedData: ByteArray?): DeleteGroupDataAfterSendJob {
      val data = DeleteGroupDataAfterSendJobData.ADAPTER.decode(serializedData!!)
      return DeleteGroupDataAfterSendJob(
        groupId = GroupId.v2orThrow(data.groupId.toByteArray()),
        parameters = parameters
      )
    }
  }
}
