/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import android.content.Context
import androidx.annotation.WorkerThread
import org.thoughtcrime.securesms.chatlist.ChatListRow.DeliveryStatus
import org.thoughtcrime.securesms.conversationlist.model.Conversation
import org.thoughtcrime.securesms.conversationlist.model.ConversationReader
import org.thoughtcrime.securesms.database.MessageTypes
import org.thoughtcrime.securesms.database.model.ThreadWithRecipient

/**
 * Turns what the conversation list data source loads into what [ChatListScreen] displays. Runs wherever the
 * data source does, which is off the main thread.
 *
 * @param showPins Whether pinned chats are marked on their rows, rather than sectioned off under a header.
 */
class ChatListRowMapper(
  private val context: Context,
  private val showPins: Boolean,
  private val snippetMapper: ChatListSnippetMapper = ChatListSnippetMapper(context)
) {

  @WorkerThread
  fun map(conversation: Conversation): ChatListRow {
    val record = conversation.threadRecord

    return when (conversation.type) {
      Conversation.Type.THREAD -> mapThread(record)
      Conversation.Type.PINNED_HEADER -> ChatListRow.PinnedHeader
      Conversation.Type.UNPINNED_HEADER -> ChatListRow.ChatsHeader
      Conversation.Type.ARCHIVED_FOOTER -> ChatListRow.ArchivedFooter(archivedCount = record.unreadCount)
      Conversation.Type.CONVERSATION_FILTER_FOOTER -> ChatListRow.ClearFilterFooter(showTip = record.type == ConversationReader.TYPE_SHOW_TIP)
      Conversation.Type.CONVERSATION_FILTER_EMPTY -> ChatListRow.FilterEmpty(showTip = record.type == ConversationReader.TYPE_SHOW_TIP)
      Conversation.Type.CHAT_FOLDER_EMPTY -> ChatListRow.FolderEmpty
      Conversation.Type.ARCHIVED_EMPTY -> ChatListRow.ArchivedEmpty
      Conversation.Type.EMPTY -> ChatListRow.Empty
    }
  }

  private fun mapThread(record: ThreadWithRecipient): ChatListRow.Thread {
    val recipient = record.recipient
    val hasUnreadMention = !record.isRead && record.unreadSelfMentionsCount > 0
    val failed = hasFailedAlert(record)

    return ChatListRow.Thread(
      threadId = record.threadId,
      recipientId = recipient.id,
      title = recipient.getDisplayName(context),
      isSelf = recipient.isSelf,
      isPushGroup = recipient.isPushGroup,
      isPushV2Group = recipient.isPushV2Group,
      isIndividual = recipient.isIndividual,
      isActiveGroup = recipient.isActiveGroup,
      isPinned = record.isPinned,
      snippet = snippetMapper.map(record),
      date = record.date,
      isRead = record.isRead,
      unreadCount = record.unreadCount,
      distributionType = record.distributionType,
      showUnreadCount = !record.isRead && !(hasUnreadMention && record.unreadCount == 1),
      showUnreadMention = hasUnreadMention,
      deliveryStatus = if (failed) DeliveryStatus.NONE else deliveryStatus(record),
      hasFailedAlert = failed,
      isMuted = recipient.isMuted,
      isVerified = recipient.showVerified,
      showPin = showPins && record.isPinned,
      isArchived = record.isArchived,
      badge = if (recipient.isSelf) null else recipient.featuredBadge
    )
  }

  private fun hasFailedAlert(record: ThreadWithRecipient): Boolean {
    return MessageTypes.isBadDecryptType(record.type) || (showsOutgoingStatus(record) && record.isFailed)
  }

  private fun deliveryStatus(record: ThreadWithRecipient): DeliveryStatus {
    return when {
      !showsOutgoingStatus(record) -> DeliveryStatus.NONE
      record.isPending -> DeliveryStatus.PENDING
      record.extra?.deletedBy != null -> DeliveryStatus.NONE
      record.hasReadReceipt() -> DeliveryStatus.READ
      record.isDelivered -> DeliveryStatus.DELIVERED
      else -> DeliveryStatus.SENT
    }
  }

  private fun showsOutgoingStatus(record: ThreadWithRecipient): Boolean {
    return record.isOutgoing &&
      !MessageTypes.isBadDecryptType(record.type) &&
      !record.isOutgoingAudioCall &&
      !record.isOutgoingVideoCall &&
      !record.isVerificationStatusChange &&
      !record.isScheduledMessage &&
      !record.recipient.isBlocked &&
      !MessageTypes.isPinnedMessageUpdate(record.type)
  }
}
