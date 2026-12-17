package org.thoughtcrime.securesms.messages

import android.content.Context
import android.os.PowerManager
import androidx.annotation.AnyThread
import androidx.annotation.WorkerThread
import org.signal.core.util.ServiceUtil
import org.signal.core.util.Stopwatch
import org.signal.core.util.ThreadUtil
import org.signal.core.util.logging.Log
import org.signal.storage.keyvalue.isDecisionPending
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobmanager.JobTracker
import org.thoughtcrime.securesms.jobmanager.JobTracker.JobListener
import org.thoughtcrime.securesms.jobs.MarkerJob
import org.thoughtcrime.securesms.jobs.PushProcessMessageJob
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.util.NetworkUtil
import org.thoughtcrime.securesms.util.PowerManagerCompat
import org.thoughtcrime.securesms.util.WakeLockUtil
import org.whispersystems.signalservice.api.websocket.WebSocketConnectionState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Forces the websocket to stay open until all messages have been drained and processed or until a user-specified timeout has been hit.
 */
object WebSocketDrainer {
  private val TAG = Log.tag(WebSocketDrainer::class.java)

  private const val KEEP_ALIVE_TOKEN = "WebsocketStrategy"
  private const val WAKELOCK_TAG = "websocket-strategy"

  private val QUEUE_TIMEOUT = 30.seconds.inWholeMilliseconds

  private val NO_NETWORK_WEBSOCKET_TIMEOUT = 5.seconds.inWholeMilliseconds

  private val MAX_INLINE_COOLDOWN_WAIT = 15.seconds

  @JvmStatic
  @WorkerThread
  fun blockUntilDrainedAndProcessed(): DrainResult {
    return blockUntilDrainedAndProcessed(1.minutes.inWholeMilliseconds)
  }

  /**
   * Blocks until the websocket is drained and all resulting processing jobs have finished, or until the [requestedWebsocketDrainTimeoutMs] has been hit.
   * Note: the timeout specified here is only for draining the websocket. There is currently a non-configurable timeout for waiting for the job queues.
   * Also, if it is discovered that it's unlikely that we'll be able to fetch messages (i.e. no network), then the timeout may be reduced.
   */
  @WorkerThread
  fun blockUntilDrainedAndProcessed(requestedWebsocketDrainTimeoutMs: Long, keepAliveToken: String = KEEP_ALIVE_TOKEN): DrainResult {
    Log.d(TAG, "blockUntilDrainedAndProcessed() requestedWebsocketDrainTimeout: $requestedWebsocketDrainTimeoutMs ms")

    if (SignalStore.registration.restoreDecisionState.isDecisionPending) {
      Log.i(TAG, "Restore decision pending. Messages are not processed until it is made, so skipping the drain.")
      return DrainResult.DRAINED
    }

    waitOutShortCooldown()

    val cooldown = ConnectionCooldown.deferConnectionStart(AppDependencies.application)
    if (cooldown.isPositive()) {
      Log.i(TAG, "Connection cooldown has $cooldown left (${ConnectionCooldown.describe()}). Skipping the drain and fetching when it ends instead.")
      return DrainResult.DEFERRED
    }

    val context = AppDependencies.application
    val powerManager = ServiceUtil.getPowerManager(context)

    val doze = PowerManagerCompat.isDeviceIdleMode(powerManager)
    val network = NetworkUtil.isConnected(context)

    if (doze || !network) {
      Log.w(TAG, "We may be operating in a constrained environment. Doze: $doze Network: $network.")
    }

    val initialTimeout = if (!network) {
      Log.w(TAG, "Network is unavailable. Starting with reduced websocket timeout of $NO_NETWORK_WEBSOCKET_TIMEOUT ms.")
      NO_NETWORK_WEBSOCKET_TIMEOUT
    } else {
      requestedWebsocketDrainTimeoutMs
    }

    val wakeLock = WakeLockUtil.acquire(AppDependencies.application, PowerManager.PARTIAL_WAKE_LOCK, requestedWebsocketDrainTimeoutMs + QUEUE_TIMEOUT, WAKELOCK_TAG)

    return try {
      if (drainAndProcess(context, initialTimeout, requestedWebsocketDrainTimeoutMs, keepAliveToken)) DrainResult.DRAINED else DrainResult.FAILED
    } finally {
      WakeLockUtil.release(wakeLock, WAKELOCK_TAG)
    }
  }

  private fun waitOutShortCooldown() {
    if (AppDependencies.authWebSocket.stateSnapshot == WebSocketConnectionState.CONNECTED) {
      return
    }

    val cooldown = ConnectionCooldown.remaining()
    if (!cooldown.isPositive() || cooldown > MAX_INLINE_COOLDOWN_WAIT) {
      return
    }

    Log.i(TAG, "Waiting out the remaining $cooldown of the connection cooldown (${ConnectionCooldown.describe()}) before draining.")
    val wakeLock = WakeLockUtil.acquire(AppDependencies.application, PowerManager.PARTIAL_WAKE_LOCK, cooldown.inWholeMilliseconds + 1.seconds.inWholeMilliseconds, WAKELOCK_TAG)
    try {
      ThreadUtil.interruptableSleep(cooldown.inWholeMilliseconds)
    } finally {
      WakeLockUtil.release(wakeLock, WAKELOCK_TAG)
    }
  }

  /**
   * This drains the socket and listens for any processing jobs that were enqueued during that time.
   *
   * For every job queue that got a processing job, we'll add a [MarkerJob] and wait for it to finish
   * so that we know the queue has been drained.
   */
  @WorkerThread
  private fun drainAndProcess(context: Context, initialTimeout: Long, fullTimeout: Long, keepAliveToken: String): Boolean {
    val stopwatch = Stopwatch("websocket-strategy")

    val jobManager = AppDependencies.jobManager
    val queueListener = QueueFindingJobListener()

    jobManager.addListener(
      { job: Job -> job.parameters.queue?.startsWith(PushProcessMessageJob.QUEUE_PREFIX) ?: false },
      queueListener
    )

    val successfullyDrained = blockUntilWebsocketDrained(context, initialTimeout, fullTimeout, keepAliveToken)
    if (!successfullyDrained) {
      return false
    }

    stopwatch.split("decryptions-drained")

    val processQueues: Set<String> = queueListener.getQueues()
    Log.d(TAG, "Discovered " + processQueues.size + " queue(s): " + processQueues)

    for (queue in processQueues) {
      val queueDrained = blockUntilJobQueueDrained(queue, QUEUE_TIMEOUT)
      if (!queueDrained) {
        return false
      }
    }

    stopwatch.split("process-drained")
    stopwatch.stop(TAG)
    return true
  }

  private fun blockUntilWebsocketDrained(context: Context, initialTimeoutMs: Long, fullTimeoutMs: Long, keepAliveToken: String): Boolean {
    try {
      val latch = CountDownLatch(1)
      var success = false
      AppDependencies.authWebSocket.registerKeepAliveToken(keepAliveToken)

      AppDependencies.incomingMessageObserver.addDecryptionDrainedListener(object : Runnable {
        override fun run() {
          success = true
          latch.countDown()
          AppDependencies.incomingMessageObserver.removeDecryptionDrainedListener(this)
        }
      })

      try {
        val startTime = System.currentTimeMillis()

        if (latch.await(initialTimeoutMs, TimeUnit.MILLISECONDS)) {
          return success
        }

        // If the first latch times out, check if we can wait longer if network came back
        if (initialTimeoutMs < fullTimeoutMs && NetworkUtil.isConnected(context)) {
          val remaining = ((startTime + fullTimeoutMs) - System.currentTimeMillis()).coerceAtLeast(0)
          Log.i(TAG, "Network returned, extending wait timeout for another $remaining ms.")
          if (latch.await(remaining, TimeUnit.MILLISECONDS)) {
            return success
          }
        }

        Log.w(TAG, "Hit timeout while waiting for decryptions to drain!")
        return success
      } catch (e: InterruptedException) {
        Log.w(TAG, "Interrupted!", e)
        return false
      }
    } finally {
      AppDependencies.authWebSocket.removeKeepAliveToken(keepAliveToken)
    }
  }

  private fun blockUntilJobQueueDrained(queue: String, timeoutMs: Long): Boolean {
    val startTime = System.currentTimeMillis()
    val jobManager = AppDependencies.jobManager
    val markerJob = MarkerJob(queue)
    val jobState = jobManager.runSynchronously(markerJob, timeoutMs)

    if (!jobState.isPresent) {
      Log.w(TAG, "Timed out waiting for $queue job(s) to finish!")
      return false
    }

    val endTime = System.currentTimeMillis()
    val duration = endTime - startTime

    Log.d(TAG, "Waited $duration ms for the $queue job(s) to finish.")
    return true
  }

  private class QueueFindingJobListener : JobListener {
    private val queues: MutableSet<String> = HashSet()

    @AnyThread
    override fun onStateChanged(job: Job, jobState: JobTracker.JobState) {
      synchronized(queues) {
        job.parameters.queue?.let { queue ->
          queues += queue
        }
      }
    }

    fun getQueues(): Set<String> {
      synchronized(queues) {
        return HashSet(queues)
      }
    }
  }
}

enum class DrainResult {
  DRAINED,
  FAILED,

  /** Skipped during a connection cooldown. A fetch is already scheduled for when it ends. */
  DEFERRED
}
