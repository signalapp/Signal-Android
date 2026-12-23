package org.thoughtcrime.securesms.ratelimit

import androidx.annotation.WorkerThread
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobmanager.persistence.JobSpec
import org.thoughtcrime.securesms.jobs.IndividualSendJob
import org.thoughtcrime.securesms.jobs.IndividualSendJobV2
import org.thoughtcrime.securesms.jobs.PushGroupSendJob

/**
 * Resets the backoff on queued message send jobs so they run again, either after a rate limit challenge is resolved or after their message is deleted.
 */
object RateLimitUtil {

  private val TAG = Log.tag(RateLimitUtil::class)

  private val SEND_JOB_KEYS = setOf(IndividualSendJob.KEY, IndividualSendJobV2.KEY, PushGroupSendJob.KEY)

  /**
   * Forces a retry of all rate limited messages by editing jobs that are in the queue.
   */
  @JvmStatic
  @WorkerThread
  fun retryAllRateLimitedMessages() {
    val messageIds = SignalDatabase.messages.getAllRateLimitedMessageIds()

    if (messageIds.isNotEmpty()) {
      Log.i(TAG, "Retrying ${messageIds.size} message records.")
      SignalDatabase.messages.clearRateLimitStatus(messageIds)
    }

    resetSendJobBackoffs(messageIds)
  }

  @JvmStatic
  @WorkerThread
  fun unblockSendJobsForDeletedMessages() {
    resetSendJobBackoffs(emptySet())
  }

  @WorkerThread
  private fun resetSendJobBackoffs(rateLimitedMessageIds: Set<Long>) {
    val backedOffJobIds = AppDependencies.jobManager
      .findMinimalJobs { it.factoryKey in SEND_JOB_KEYS && it.nextBackoffInterval > 0 }
      .map { it.id }
      .toSet()

    if (backedOffJobIds.isEmpty()) {
      return
    }

    val backedOffMessageIds = AppDependencies.jobManager
      .getJobSpecs(backedOffJobIds)
      .mapNotNull { getSendJobMessageId(it) }
      .toSet()

    val existingMessageIds = SignalDatabase.messages.checkMessagesStillExist(backedOffMessageIds)
    val deletedMessageIds = backedOffMessageIds - existingMessageIds
    val messageIdsToUnblock = (rateLimitedMessageIds intersect backedOffMessageIds) + deletedMessageIds

    if (messageIdsToUnblock.isEmpty()) {
      return
    }

    AppDependencies.jobManager.update { job ->
      if (job.id in backedOffJobIds && getSendJobMessageId(job) in messageIdsToUnblock) {
        job.withNextBackoffInterval(0)
      } else {
        job
      }
    }
  }

  private fun getSendJobMessageId(job: JobSpec): Long? {
    return when (job.factoryKey) {
      IndividualSendJob.KEY -> IndividualSendJob.getMessageId(job.serializedData)
      IndividualSendJobV2.KEY -> IndividualSendJobV2.getMessageId(job.serializedData)
      PushGroupSendJob.KEY -> PushGroupSendJob.getMessageId(job.serializedData)
      else -> null
    }
  }
}
