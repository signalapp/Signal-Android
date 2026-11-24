/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.jobs

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.signal.core.util.concurrent.SignalDispatchers
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobs.protos.DeleteThreadMessagesJobData

/**
 * Deletes the messages in a thread received before the thread's pending message delete watermark, then clears it.
 */
class DeleteThreadMessagesJob private constructor(
  private val threadId: Long,
  parameters: Parameters
) : Job(parameters) {

  companion object {
    const val KEY = "DeleteThreadMessagesJob"

    private val TAG = Log.tag(DeleteThreadMessagesJob::class)

    @JvmStatic
    fun enqueue(threadId: Long) {
      AppDependencies.jobManager.add(
        DeleteThreadMessagesJob(
          threadId = threadId,
          parameters = Parameters.Builder()
            .setQueue("DeleteThreadMessagesJob_$threadId")
            .setMaxAttempts(Parameters.UNLIMITED)
            .build()
        )
      )
    }

    @JvmStatic
    fun enqueuePending() {
      CoroutineScope(SignalDispatchers.Default).launch {
        val threadIds = SignalDatabase.threads.getThreadIdsWithPendingMessageDeletes()
        if (threadIds.isNotEmpty()) {
          Log.i(TAG, "Enqueuing pending message deletes for ${threadIds.size} threads")
          threadIds.forEach { enqueue(it) }
        }
      }
    }
  }

  override fun serialize(): ByteArray = DeleteThreadMessagesJobData(threadId = threadId).encode()

  override fun getFactoryKey(): String = KEY

  override fun run(): Result {
    val beforeDateReceived = SignalDatabase.threads.getPendingMessageDelete(threadId)
    if (beforeDateReceived <= 0) {
      Log.i(TAG, "No pending message delete for thread $threadId")
      return Result.success()
    }

    Log.i(TAG, "Deleting messages in thread $threadId before $beforeDateReceived")
    SignalDatabase.threads.trimThread(threadId = threadId, syncThreadTrimDeletes = false, trimBeforeDate = beforeDateReceived, inclusive = false)

    if (!SignalDatabase.threads.clearPendingMessageDelete(threadId, beforeDateReceived)) {
      Log.i(TAG, "Pending message delete for thread $threadId moved forward, leaving it for the next run")
    }

    AppDependencies.messageNotifier.updateNotification(context)
    return Result.success()
  }

  override fun onFailure() {
    Log.w(TAG, "Failed to delete messages in thread $threadId")
  }

  class Factory : Job.Factory<DeleteThreadMessagesJob> {
    override fun create(parameters: Parameters, serializedData: ByteArray?): DeleteThreadMessagesJob {
      val data = DeleteThreadMessagesJobData.ADAPTER.decode(serializedData!!)
      return DeleteThreadMessagesJob(data.threadId, parameters)
    }
  }
}
