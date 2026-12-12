/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.reminder

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.PendingIntentFlags
import org.signal.core.util.ServiceUtil
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.keyvalue.SignalStore

/**
 * Fires message reminders scheduled by [MessageReminderScheduler], and re-arms them after
 * reboot / app update (alarms do not survive either).
 */
class MessageReminderReceiver : BroadcastReceiver() {

  companion object {
    private val TAG = Log.tag(MessageReminderReceiver::class.java)

    const val ACTION_FIRE = "org.thoughtcrime.securesms.MESSAGE_REMINDER_FIRE"
    const val EXTRA_MESSAGE_ID = "message_id"
    const val EXTRA_THREAD_ID = "thread_id"
    const val EXTRA_RECIPIENT_ID = "recipient_id"
    const val EXTRA_SNIPPET = "snippet"

    private const val CHANNEL_ID = "message_reminders"
  }

  override fun onReceive(context: Context, intent: Intent) {
    when (intent.action) {
      Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
        MessageReminderScheduler.rescheduleAll(context)
      }

      ACTION_FIRE -> {
        val messageId = intent.getLongExtra(EXTRA_MESSAGE_ID, -1L)
        val threadId = intent.getLongExtra(EXTRA_THREAD_ID, -1L)
        val recipientId = intent.getStringExtra(EXTRA_RECIPIENT_ID)
        val snippet = intent.getStringExtra(EXTRA_SNIPPET).orEmpty()

        if (messageId > 0) {
          MessageReminderScheduler.remove(context, messageId)
        }
        if (threadId <= 0 || recipientId == null) {
          Log.w(TAG, "Dropping reminder with missing thread/recipient")
          return
        }

        showNotification(context, messageId, threadId, recipientId, snippet)
      }
    }
  }

  private fun showNotification(context: Context, messageId: Long, threadId: Long, recipientId: String, snippet: String) {
    ensureChannel(context)

    // Respect the user's notification privacy setting: the snippet is message content.
    val showSnippet = snippet.isNotBlank() && SignalStore.settings.messageNotificationsPrivacy.isDisplayMessage
    val text = if (showSnippet) snippet else context.getString(R.string.MessageReminder__notification_text_generic)

    val conversationIntent = ConversationIntents.createBuilderSync(context, RecipientId.from(recipientId), threadId).build()
    val contentIntent = PendingIntent.getActivity(
      context,
      (messageId % Int.MAX_VALUE).toInt(),
      conversationIntent,
      PendingIntentFlags.updateCurrent()
    )

    val notification = NotificationCompat.Builder(context, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_notification)
      .setColor(ContextCompat.getColor(context, R.color.notification_background_ultramarine))
      .setContentTitle(context.getString(R.string.MessageReminder__notification_title))
      .setContentText(text)
      .setStyle(NotificationCompat.BigTextStyle().bigText(text))
      .setCategory(NotificationCompat.CATEGORY_REMINDER)
      .setPriority(NotificationCompat.PRIORITY_HIGH)
      .setAutoCancel(true)
      .setContentIntent(contentIntent)
      .build()

    ServiceUtil.getNotificationManager(context).notify("message_reminder_$messageId", messageId.hashCode(), notification)
  }

  private fun ensureChannel(context: Context) {
    if (Build.VERSION.SDK_INT < 26) {
      return
    }

    val notificationManager = ServiceUtil.getNotificationManager(context)
    if (notificationManager.getNotificationChannel(CHANNEL_ID) != null) {
      return
    }

    val channel = NotificationChannel(
      CHANNEL_ID,
      context.getString(R.string.MessageReminder__channel_name),
      NotificationManager.IMPORTANCE_HIGH
    ).apply {
      description = context.getString(R.string.MessageReminder__channel_description)
    }
    notificationManager.createNotificationChannel(channel)
  }
}
