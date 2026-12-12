package org.thoughtcrime.securesms.notifications.v2

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.signal.core.util.PendingIntentFlags
import org.thoughtcrime.securesms.notifications.DeleteNotificationReceiver
import org.thoughtcrime.securesms.notifications.MarkReadReceiver
import org.thoughtcrime.securesms.notifications.NotificationIds
import org.thoughtcrime.securesms.recipients.Recipient

/**
 * Hold all state for notifications for all conversations.
 */
data class NotificationState(
  val conversations: List<NotificationConversation>,
  val muteFilteredMessages: List<FilteredMessage>,
  val profileFilteredMessages: List<FilteredMessage>,
  val reactionsDisabledFilteredMessages: List<FilteredMessage>
) {

  val threadCount: Int = conversations.size
  val isEmpty: Boolean = conversations.isEmpty()

  val messageCount: Int by lazy {
    conversations.fold(0) { messageCount, conversation ->
      messageCount + conversation.messageCount
    }
  }

  val notificationItems: List<NotificationItem> by lazy {
    conversations.map { it.notificationItems }
      .flatten()
      .sorted()
  }

  val notificationIds: Set<Int> by lazy {
    conversations.map { it.notificationId }
      .toSet()
  }

  val mostRecentNotification: NotificationItem?
    get() = notificationItems.lastOrNull()

  val mostRecentSender: Recipient?
    get() = mostRecentNotification?.authorRecipient

  fun getNonVisibleConversation(visibleThread: ConversationId?): List<NotificationConversation> {
    return conversations.filterNot { it.thread == visibleThread }
  }

  fun getConversation(conversationId: ConversationId): NotificationConversation? {
    return conversations.firstOrNull { it.thread == conversationId }
  }

  fun getDeleteIntent(context: Context): PendingIntent? {
    val intent = Intent(context, DeleteNotificationReceiver::class.java)
      .setAction(DeleteNotificationReceiver.DELETE_NOTIFICATION_ACTION)
      .putExtra(DeleteNotificationReceiver.EXTRA_MAX_MESSAGE_ID, notificationItems.maxOfOrNull { it.id } ?: 0L)
      .putParcelableArrayListExtra(DeleteNotificationReceiver.EXTRA_THREADS, ArrayList(conversations.map { it.thread }))
      .makeUniqueToPreventMerging()

    return NotificationPendingIntentHelper.getBroadcast(context, 0, intent, PendingIntentFlags.updateCurrent())
  }

  fun getMarkAsReadIntent(context: Context): PendingIntent? {
    val intent = Intent(context, MarkReadReceiver::class.java).setAction(MarkReadReceiver.CLEAR_ACTION)
      .putParcelableArrayListExtra(MarkReadReceiver.THREADS_EXTRA, ArrayList(conversations.map { it.thread }))
      .putExtra(MarkReadReceiver.NOTIFICATION_ID_EXTRA, NotificationIds.MESSAGE_SUMMARY)
      .makeUniqueToPreventMerging()

    return NotificationPendingIntentHelper.getBroadcast(context, 0, intent, PendingIntentFlags.updateCurrent())
  }

  fun getThreadsWithMostRecentNotificationFromSelf(): Set<ConversationId> {
    return conversations.filter { it.mostRecentNotification.authorRecipient.isSelf }
      .map { it.thread }
      .toSet()
  }

  fun getFirstConversationWithNewIncomingNotification(): ConversationId? {
    return conversations.firstOrNull { conversation -> conversation.notificationItems.any { it.isNewIncomingNotification } }?.thread
  }

  fun getNewIncomingNotificationIds(): Set<Long> {
    return conversations.flatMap { it.notificationItems }.filter { it.isNewIncomingNotification }.map { it.id }.toSet()
  }

  fun withoutNewIncomingNotifications(): NotificationState {
    val remaining = conversations.mapNotNull { conversation ->
      val items = conversation.notificationItems.filterNot { it.isNewIncomingNotification }
      val removedCount = conversation.notificationItems.size - items.size
      when {
        removedCount == 0 -> conversation
        items.isEmpty() -> null
        else -> conversation.copy(
          notificationItems = items,
          totalMessageCount = (conversation.totalMessageCount - removedCount).coerceAtLeast(items.size),
          earliestTimestamp = if (conversation.earliestTimestamp == conversation.notificationItems.first().timestamp) items.first().timestamp else conversation.earliestTimestamp,
          hasNewNotification = items.any { it.isNewNotification }
        )
      }
    }

    return copy(conversations = remaining)
  }

  data class FilteredMessage(val id: Long, val isMms: Boolean)

  companion object {
    val EMPTY = NotificationState(emptyList(), emptyList(), emptyList(), emptyList())
  }
}

private val NotificationItem.isNewIncomingNotification: Boolean
  get() = isNewNotification && !authorRecipient.isSelf
