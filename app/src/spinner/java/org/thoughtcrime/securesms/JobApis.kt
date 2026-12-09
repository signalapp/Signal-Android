/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms

import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.readToList
import org.signal.core.util.requireInt
import org.signal.core.util.requireString
import org.signal.spinner.PluginResult
import org.thoughtcrime.securesms.database.JobDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobs.ArchiveAttachmentReconciliationJob
import org.thoughtcrime.securesms.jobs.BackupMessagesJob
import org.thoughtcrime.securesms.jobs.DirectoryRefreshJob
import org.thoughtcrime.securesms.jobs.LocalBackupJob
import org.thoughtcrime.securesms.jobs.MultiDeviceContactUpdateJob
import org.thoughtcrime.securesms.jobs.ProfileUploadJob
import org.thoughtcrime.securesms.jobs.RefreshAttributesJob
import org.thoughtcrime.securesms.jobs.RefreshOwnProfileJob
import org.thoughtcrime.securesms.jobs.RemoteConfigRefreshJob
import org.thoughtcrime.securesms.jobs.RequestGroupV2InfoJob
import org.thoughtcrime.securesms.jobs.RetrieveProfileJob
import org.thoughtcrime.securesms.jobs.RotateProfileKeyJob
import org.thoughtcrime.securesms.jobs.StorageForcePushJob
import org.thoughtcrime.securesms.jobs.StorageSyncJob

/**
 * Kicks off real app work on demand, instead of nudging state and restarting the app to get it to run.
 */
object JobApis {

  private const val POLL_INTERVAL_MS = 250L

  private sealed interface Trigger {
    data class Create(val create: () -> Job) : Trigger

    data class CreateForGroup(val create: (GroupId.V2) -> Job) : Trigger

    data class Enqueue(val enqueue: () -> Unit) : Trigger

    data class EnqueueForRecipient(val enqueue: (RecipientId) -> Unit) : Trigger
  }

  private val triggers: Map<String, Trigger> = linkedMapOf(
    "storageSync" to Trigger.Create { StorageSyncJob.forRemoteChange() },
    "storageForcePush" to Trigger.Create { StorageForcePushJob() },
    "refreshOwnProfile" to Trigger.Create { RefreshOwnProfileJob() },
    "profileUpload" to Trigger.Create { ProfileUploadJob.create() },
    "rotateProfileKey" to Trigger.Create { RotateProfileKeyJob() },
    "refreshAttributes" to Trigger.Create { RefreshAttributesJob(true) },
    "remoteConfigRefresh" to Trigger.Create { RemoteConfigRefreshJob() },
    "directoryRefresh" to Trigger.Create { DirectoryRefreshJob(false) },
    "multiDeviceContactUpdate" to Trigger.Create { MultiDeviceContactUpdateJob(true) },
    "archiveReconciliation" to Trigger.Create { ArchiveAttachmentReconciliationJob(forced = true) },
    "requestGroupInfo" to Trigger.CreateForGroup { groupId -> RequestGroupV2InfoJob(groupId) },
    "retrieveProfile" to Trigger.EnqueueForRecipient { recipientId -> RetrieveProfileJob.enqueue(recipientId, true) },
    "localBackup" to Trigger.Enqueue { LocalBackupJob.enqueue(true) },
    "localArchive" to Trigger.Enqueue { LocalBackupJob.enqueueArchive(false) },
    "remoteBackup" to Trigger.Enqueue { BackupMessagesJob.enqueue() }
  )

  val apis: Map<String, ApiSpec> = mapOf(
    "runJob" to ApiSpec(
      ::runJob,
      listOf(
        Param("name", "storageSync", placeholder = triggers.keys.joinToString("|")),
        Param("groupId", "", placeholder = "requestGroupInfo"),
        Param("recipientId", "", placeholder = "retrieveProfile"),
        Param("wait", "false", placeholder = "true = block until the job finishes"),
        Param("timeoutMs", "60000")
      )
    ),
    "waitForJobs" to ApiSpec(
      ::waitForJobs,
      listOf(
        Param("factory", "", placeholder = "job factory key, e.g. StorageSyncJobV2"),
        Param("queue", "", placeholder = "queue key"),
        Param("timeoutMs", "30000")
      )
    )
  )

  private fun runJob(params: ApiParams): PluginResult = guarded("runJob") {
    val name = params.string("name") ?: return errorResult("Missing 'name'. Use one of ${triggers.keys}")
    val trigger = triggers[name] ?: return errorResult("Unknown job '$name'. Use one of ${triggers.keys}")
    val timeoutMs = params.long("timeoutMs") ?: 60_000L

    val job: Job = when (trigger) {
      is Trigger.Enqueue -> {
        trigger.enqueue()
        return jsonResult(mapOf("name" to name, "enqueued" to true, "waitSupported" to false))
      }
      is Trigger.EnqueueForRecipient -> {
        val recipientId = params.long("recipientId") ?: return errorResult("'$name' needs 'recipientId'")
        trigger.enqueue(RecipientId.from(recipientId))
        return jsonResult(mapOf("name" to name, "enqueued" to true, "waitSupported" to false))
      }
      is Trigger.Create -> trigger.create()
      is Trigger.CreateForGroup -> {
        val encoded = params.string("groupId") ?: return errorResult("'$name' needs 'groupId'")
        val groupId = parseGroupId(encoded)?.takeIf { it.isV2 } ?: return errorResult("'$encoded' is not a valid GV2 groupId")
        trigger.create(groupId.requireV2())
      }
    }

    if (params.bool("wait", false)) {
      val state = AppDependencies.jobManager.runSynchronously(job, timeoutMs)
      jsonResult(mapOf("name" to name, "factory" to job.factoryKey, "jobId" to job.id, "state" to (state.orElse(null)?.name ?: "TIMED_OUT")))
    } else {
      AppDependencies.jobManager.add(job)
      jsonResult(mapOf("name" to name, "factory" to job.factoryKey, "jobId" to job.id, "enqueued" to true))
    }
  }

  private fun waitForJobs(params: ApiParams): PluginResult = guarded("waitForJobs") {
    val factory = params.string("factory")
    val queue = params.string("queue")
    if (factory == null && queue == null) return errorResult("Need 'factory' or 'queue'")

    val start = System.currentTimeMillis()
    val deadline = start + (params.long("timeoutMs") ?: 30_000L)
    val db = JobDatabase.getInstance(AppDependencies.application).sqlCipherDatabase
    val where = listOfNotNull(factory?.let { "factory_key = ?" }, queue?.let { "queue_key = ?" }).joinToString(" AND ")
    val args = listOfNotNull(factory, queue).toTypedArray()

    AppDependencies.jobManager.flush()

    var pending: List<Map<String, Any?>>
    do {
      pending = db.rawQuery("SELECT factory_key, queue_key, is_running, run_attempt FROM job_spec WHERE $where", args).readToList { cursor ->
        mapOf(
          "factory" to cursor.requireString("factory_key"),
          "queue" to cursor.requireString("queue_key"),
          "running" to (cursor.requireInt("is_running") == 1),
          "runAttempt" to cursor.requireInt("run_attempt")
        )
      }

      val queueIdle = queue == null || AppDependencies.jobManager.areQueuesEmpty(setOf(queue))
      if (pending.isEmpty() && queueIdle) {
        return jsonResult(mapOf("idle" to true, "waitedMs" to System.currentTimeMillis() - start))
      }

      Thread.sleep(POLL_INTERVAL_MS)
    } while (System.currentTimeMillis() < deadline)

    jsonResult(mapOf("idle" to false, "waitedMs" to System.currentTimeMillis() - start, "pending" to pending))
  }
}
