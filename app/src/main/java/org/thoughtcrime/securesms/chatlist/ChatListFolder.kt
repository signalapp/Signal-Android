/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

/**
 * A chat folder, as one of the chips above the chat list.
 *
 * @param name What the user called the folder. Not used for the all chats folder, which has a name of its own.
 * @param isEmpty Whether the folder has no chats in it.
 * @param isMuted Whether every chat in the folder is muted.
 */
data class ChatListFolder(
  val id: Long,
  val name: String,
  val isAllChats: Boolean,
  val unreadCount: Int = 0,
  val isEmpty: Boolean = false,
  val isMuted: Boolean = false,
  val isSelected: Boolean = false
) {
  override fun toString(): String {
    return "ChatListFolder(id=$id, isAllChats=$isAllChats, unreadCount=$unreadCount, isEmpty=$isEmpty, isMuted=$isMuted, isSelected=$isSelected)"
  }
}
