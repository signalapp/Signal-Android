/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import org.signal.core.models.badges.Badge
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.conversationlist.model.Conversation

/**
 * One row of [ChatListScreen], in the order the data source lays them out.
 */
sealed interface ChatListRow {

  /** Stable identity within the list: the thread id for chats, and a fixed negative id for every other kind of row. */
  val key: Long

  /**
   * A chat. This is logged as part of the screen's state, so `toString()` leaves out who it is with and what was said.
   *
   * @param isPushGroup Whether the chat is a group, which decides what tapping its avatar opens.
   * @param isActiveGroup Whether the chat is a group the user is still in, which changes the warning about deleting it.
   * @param showPin Whether the chat is pinned and pinned chats are marked on the row instead of sectioned off.
   * @param showUnreadCount Whether to show [unreadCount], which is zero for a chat that was marked unread by hand.
   */
  data class Thread(
    val threadId: Long,
    val recipientId: RecipientId,
    val title: String,
    val isSelf: Boolean,
    val isPushGroup: Boolean,
    val isPushV2Group: Boolean = false,
    val isIndividual: Boolean = false,
    val isActiveGroup: Boolean = false,
    val isPinned: Boolean = false,
    val snippet: ChatListSnippet,
    val date: Long,
    val isRead: Boolean,
    val unreadCount: Int,
    val distributionType: Int,
    val showUnreadCount: Boolean = false,
    val showUnreadMention: Boolean = false,
    val deliveryStatus: DeliveryStatus = DeliveryStatus.NONE,
    val hasFailedAlert: Boolean = false,
    val isMuted: Boolean = false,
    val isVerified: Boolean = false,
    val showPin: Boolean = false,
    val isArchived: Boolean = false,
    val badge: Badge? = null
  ) : ChatListRow {
    override val key: Long
      get() = threadId

    override fun toString(): String {
      return "Thread(threadId=$threadId, isRead=$isRead, unreadCount=$unreadCount, deliveryStatus=$deliveryStatus)"
    }
  }

  /** How far the chat's newest message has got, when it is one the user sent. */
  enum class DeliveryStatus { NONE, PENDING, SENT, DELIVERED, READ }

  /** Heads the pinned chats, when pinned chats are sectioned off. */
  data object PinnedHeader : ChatListRow {
    override val key: Long = syntheticKey(Conversation.Type.PINNED_HEADER)
  }

  /** Heads the unpinned chats that follow the pinned ones. */
  data object ChatsHeader : ChatListRow {
    override val key: Long = syntheticKey(Conversation.Type.UNPINNED_HEADER)
  }

  /** The link to the archive that ends the unarchived list. */
  data class ArchivedFooter(val archivedCount: Int) : ChatListRow {
    override val key: Long = syntheticKey(Conversation.Type.ARCHIVED_FOOTER)
  }

  /** Ends a filtered list with a way to clear the filter. */
  data class ClearFilterFooter(val showTip: Boolean) : ChatListRow {
    override val key: Long = syntheticKey(Conversation.Type.CONVERSATION_FILTER_FOOTER)
  }

  /** Stands in for the list when the filter matches nothing. */
  data class FilterEmpty(val showTip: Boolean) : ChatListRow {
    override val key: Long = syntheticKey(Conversation.Type.CONVERSATION_FILTER_EMPTY)
  }

  /** Stands in for the list when the selected chat folder has no chats. */
  data object FolderEmpty : ChatListRow {
    override val key: Long = syntheticKey(Conversation.Type.CHAT_FOLDER_EMPTY)
  }

  /** Stands in for the list when nothing is archived. */
  data object ArchivedEmpty : ChatListRow {
    override val key: Long = syntheticKey(Conversation.Type.ARCHIVED_EMPTY)
  }

  /** Stands in for the list when there are no chats at all. */
  data object Empty : ChatListRow {
    override val key: Long = syntheticKey(Conversation.Type.EMPTY)
  }
}

private fun syntheticKey(type: Conversation.Type): Long = -(100L + type.ordinal)
