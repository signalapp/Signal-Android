package org.thoughtcrime.securesms.gcm

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.signal.core.util.PendingIntentFlags.mutable
import org.signal.core.util.concurrent.SignalDispatchers
import org.signal.core.util.concurrent.SignalExecutors
import org.signal.core.util.logging.Log
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobs.MessageFetchJob
import org.thoughtcrime.securesms.jobs.SendDeliveryReceiptJob
import org.thoughtcrime.securesms.messages.DrainResult
import org.thoughtcrime.securesms.messages.WebSocketDrainer
import org.thoughtcrime.securesms.notifications.NotificationChannels
import org.thoughtcrime.securesms.notifications.NotificationIds
import org.thoughtcrime.securesms.util.SignalLocalMetrics
import org.thoughtcrime.securesms.util.concurrent.SerialMonoLifoExecutor
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Our goals with FCM processing are as follows:
 * (1) Ensure some service is active for the duration of the fetch and processing stages.
 * (2) Do not make unnecessary network requests.
 *
 * To fulfill goal 1, this class will not stop the services until there is no more running
 * requests.
 *
 * To fulfill goal 2, this class  will not enqueue a fetch if there are already 2 active fetches
 * (or rather, 1 active and 1 waiting, since we use a single thread executor).
 *
 * Unfortunately we can't do this all in [FcmReceiveService] because it won't let us process
 * the next FCM message until [FcmReceiveService.onMessageReceived] returns,
 * but as soon as that method returns, it could also destroy the service. By not letting us control
 * when the service is destroyed, we can't accomplish both goals within that service.
 */
object FcmFetchManager {

  private val TAG = Log.tag(FcmFetchManager::class.java)
  private val EXECUTOR = SerialMonoLifoExecutor(SignalExecutors.UNBOUNDED)

  private val KEEP_ALIVE_TOKEN = "FcmFetch"

  @VisibleForTesting
  internal const val DELIVERY_RECEIPTS_KEY = "delivery-receipts"
  private val DELIVERY_RECEIPTS_TIMEOUT = 15.seconds
  private val DELIVERY_RECEIPTS_SETTLE = 1.seconds

  val WEBSOCKET_DRAIN_TIMEOUT: Long
    get() {
      return if (AppDependencies.signalServiceNetworkAccess.isCensored()) {
        2.minutes.inWholeMilliseconds
      } else {
        5.minutes.inWholeMilliseconds
      }
    }

  @Volatile
  @VisibleForTesting
  internal var activeCount = 0

  @Volatile
  private var highPriority = false

  private val holds = mutableMapOf<String, Long>()

  private val holdScope = CoroutineScope(SupervisorJob())

  private var deliveryReceiptsSettle: Job? = null

  private val deliveryReceiptListener by lazy {
    AppDependencies.jobManager.addFactoryEmptyListener(SendDeliveryReceiptJob.KEY) { onDeliveryReceiptsEmpty() }
  }

  @JvmStatic
  fun startBackgroundService(context: Context) {
    Log.i(TAG, "Starting in the background.")
    context.startService(Intent(context, FcmFetchBackgroundService::class.java))
    SignalLocalMetrics.FcmServiceStartSuccess.onFcmStarted()
  }

  @JvmStatic
  fun startForegroundService(context: Context) {
    Log.i(TAG, "Starting in the foreground.")
    if (FcmFetchForegroundService.startServiceIfNecessary(context)) {
      SignalLocalMetrics.FcmServiceStartSuccess.onFcmStarted()
    } else {
      SignalLocalMetrics.FcmServiceStartFailure.onFcmFailedToStart()
    }
  }

  private fun postMayHaveMessagesNotification(context: Context) {
    if (RemoteConfig.fcmMayHaveMessagesNotificationKillSwitch) {
      Log.w(TAG, "May have messages notification kill switch")
      return
    }

    if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
      Log.w(TAG, "Missing permission to post notifications.")
      return
    }

    Log.w(TAG, "Notifying the user that they may have new messages.")

    val mayHaveMessagesNotification: Notification = NotificationCompat.Builder(context, NotificationChannels.getInstance().ADDITIONAL_MESSAGE_NOTIFICATIONS)
      .setSmallIcon(R.drawable.ic_notification)
      .setContentTitle(context.getString(R.string.FcmFetchManager__you_may_have_messages))
      .setCategory(NotificationCompat.CATEGORY_MESSAGE)
      .setContentIntent(PendingIntent.getActivity(context, 0, MainActivity.clearTop(context), mutable()))
      .setVibrate(longArrayOf(0))
      .setOnlyAlertOnce(true)
      .build()

    NotificationManagerCompat.from(context)
      .notify(NotificationIds.MAY_HAVE_MESSAGES_NOTIFICATION_ID, mayHaveMessagesNotification)
  }

  @JvmStatic
  fun cancelMayHaveMessagesNotification(context: Context) {
    NotificationManagerCompat.from(context).cancel(NotificationIds.MAY_HAVE_MESSAGES_NOTIFICATION_ID)
  }

  private fun fetch(context: Context) {
    val hasHighPriorityContext = highPriority

    val metricId = SignalLocalMetrics.PushWebsocketFetch.startFetch()
    val result = retrieveMessages(context)
    when (result) {
      DrainResult.DRAINED -> {
        SignalLocalMetrics.PushWebsocketFetch.onDrained(metricId)
        cancelMayHaveMessagesNotification(context)
      }
      DrainResult.FAILED -> {
        SignalLocalMetrics.PushWebsocketFetch.onTimedOut(metricId)
        if (hasHighPriorityContext) {
          postMayHaveMessagesNotification(context)
        }
      }
      DrainResult.DEFERRED -> {
        SignalLocalMetrics.PushWebsocketFetch.onDeferred(metricId)
      }
    }

    synchronized(this) {
      activeCount--
      stopIfIdle(context)
    }
  }

  private fun stopIfIdle(context: Context) {
    if (activeCount > 0) {
      return
    }

    if (holds.isNotEmpty()) {
      Log.i(TAG, "No more active, but waiting on holds: ${holds.keys}")
      return
    }

    Log.i(TAG, "No more active. Stopping.")
    context.stopService(Intent(context, FcmFetchBackgroundService::class.java))
    FcmFetchForegroundService.stopServiceIfNecessary(context)
    highPriority = false
  }

  /**
   * Keeps the fetch services running until [key] is released or [timeoutMs] passes. Ignored when nothing is running.
   */
  @JvmStatic
  fun hold(key: String, timeoutMs: Long): Boolean {
    synchronized(this) {
      if (activeCount <= 0 && holds.isEmpty()) {
        return false
      }

      val expiresAt = System.currentTimeMillis() + timeoutMs
      val previous = holds[key]
      if (previous == null || previous < expiresAt) {
        holds[key] = expiresAt
        holdScope.launch(SignalDispatchers.Default) {
          delay(timeoutMs)
          expire(key, expiresAt)
        }
      }

      if (previous == null) {
        Log.i(TAG, "Holding for $key. Holds: ${holds.size}")
      }
      return previous == null
    }
  }

  @JvmStatic
  fun release(key: String) {
    synchronized(this) {
      if (holds.remove(key) != null) {
        Log.i(TAG, "Released hold $key. Holds: ${holds.size}")
        stopIfIdle(AppDependencies.application)
      }
    }
  }

  /**
   * Must be called before enqueuing the receipts, since the hold is released whenever no receipt jobs remain.
   */
  @JvmStatic
  fun holdForDeliveryReceipts() {
    deliveryReceiptListener
    synchronized(this) {
      deliveryReceiptsSettle?.cancel()
      deliveryReceiptsSettle = null
      hold(DELIVERY_RECEIPTS_KEY, DELIVERY_RECEIPTS_TIMEOUT.inWholeMilliseconds)
    }
  }

  /**
   * Rechecks after a delay because a new batch extends the hold before its receipts reach job storage.
   */
  @VisibleForTesting
  internal fun onDeliveryReceiptsEmpty() {
    synchronized(this) {
      if (DELIVERY_RECEIPTS_KEY !in holds) {
        return
      }

      deliveryReceiptsSettle?.cancel()
      deliveryReceiptsSettle = holdScope.launch(SignalDispatchers.IO) {
        delay(DELIVERY_RECEIPTS_SETTLE)
        AppDependencies.jobManager.flush()
        synchronized(this@FcmFetchManager) {
          if (isActive && AppDependencies.jobManager.areFactoriesEmpty(setOf(SendDeliveryReceiptJob.KEY))) {
            deliveryReceiptsSettle = null
            release(DELIVERY_RECEIPTS_KEY)
          }
        }
      }
    }
  }

  private fun expire(key: String, expiresAt: Long) {
    synchronized(this) {
      if (holds[key] == expiresAt) {
        holds.remove(key)
        Log.w(TAG, "Hold $key timed out. Holds: ${holds.size}")
        stopIfIdle(AppDependencies.application)
      }
    }
  }

  @JvmStatic
  fun onForeground(context: Context) {
    cancelMayHaveMessagesNotification(context)
    FcmFetchForegroundService.stopServiceIfNecessary(context)
  }

  @JvmStatic
  fun enqueueFetch(context: Context, highPriority: Boolean) {
    synchronized(this) {
      if (highPriority) {
        this.highPriority = true
      }
      val performedReplace = EXECUTOR.enqueue { fetch(context) }
      if (performedReplace) {
        Log.i(TAG, "Already have one running and one enqueued. Ignoring.")
      } else {
        activeCount++
        Log.i(TAG, "Incrementing active count to $activeCount")
      }
    }
  }

  @JvmStatic
  fun retrieveMessages(context: Context): DrainResult {
    val result = WebSocketDrainer.blockUntilDrainedAndProcessed(WEBSOCKET_DRAIN_TIMEOUT, KEEP_ALIVE_TOKEN)

    if (result == DrainResult.DRAINED) {
      Log.i(TAG, "Successfully retrieved messages.")
    } else if (result == DrainResult.DEFERRED) {
      Log.i(TAG, "Fetch deferred until the connection cooldown ends.")
    } else {
      if (Build.VERSION.SDK_INT >= 26) {
        Log.w(TAG, "[API ${Build.VERSION.SDK_INT}] Failed to retrieve messages. Scheduling on the system JobScheduler (API " + Build.VERSION.SDK_INT + ").")
        FcmJobService.schedule(context)
      } else {
        Log.w(TAG, "[API ${Build.VERSION.SDK_INT}] Failed to retrieve messages. Scheduling on JobManager (API " + Build.VERSION.SDK_INT + ").")
        AppDependencies.jobManager.add(MessageFetchJob())
      }
    }

    return result
  }
}
