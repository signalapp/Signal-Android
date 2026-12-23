/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

/**
 * Something the user can do to a chat from its long-press menu, or to the selected chats from the bar shown while
 * selecting.
 */
enum class ChatListMenuAction {
  MARK_READ,
  MARK_UNREAD,
  PIN,
  UNPIN,
  MUTE,
  UNMUTE,
  OPEN_INCOGNITO,
  SELECT,
  SELECT_ALL,
  ARCHIVE,
  UNARCHIVE,
  ADD_TO_FOLDER,
  REMOVE_FROM_FOLDER,
  DELETE
}

/**
 * Decides which actions are on offer, and in what order.
 */
object ChatListMenus {

  /**
   * The long-press menu for [thread].
   *
   * @param isAllChatsFolder Whether the list is showing every chat, as opposed to one of the user's own folders.
   * @param isFromSearch Whether the chat was found by searching, where it cannot be selected or moved between folders.
   */
  fun contextMenu(
    thread: ChatListRow.Thread,
    isAllChatsFolder: Boolean,
    isIncognitoEnabled: Boolean,
    isFromSearch: Boolean = false
  ): List<ChatListMenuAction> {
    return buildList {
      if (!thread.isArchived) {
        add(if (thread.isRead) ChatListMenuAction.MARK_UNREAD else ChatListMenuAction.MARK_READ)
        add(if (thread.isPinned) ChatListMenuAction.UNPIN else ChatListMenuAction.PIN)
        add(if (thread.isMuted) ChatListMenuAction.UNMUTE else ChatListMenuAction.MUTE)

        if (isIncognitoEnabled) {
          add(ChatListMenuAction.OPEN_INCOGNITO)
        }
      }

      if (!isFromSearch) {
        add(ChatListMenuAction.SELECT)
      }

      if (thread.isArchived) {
        add(ChatListMenuAction.UNARCHIVE)
      } else {
        if (!isFromSearch) {
          if (isAllChatsFolder && canAddToFolder(thread)) {
            add(ChatListMenuAction.ADD_TO_FOLDER)
          } else if (!isAllChatsFolder) {
            add(ChatListMenuAction.REMOVE_FROM_FOLDER)
          }
        }
        add(ChatListMenuAction.ARCHIVE)
      }

      add(ChatListMenuAction.DELETE)
    }
  }

  /**
   * The bar shown while [selected] chats are selected.
   *
   * @param isArchived Whether this is the archive, rather than the chat list.
   * @param pinnedCount How many chats are pinned already, which counts against [pinLimit].
   */
  fun selectionBar(selected: Collection<ChatListRow.Thread>, isArchived: Boolean, pinnedCount: Int, pinLimit: Int): List<ChatListMenuAction> {
    val hasUnread = selected.any { !it.isRead }
    val hasUnpinned = selected.any { !it.isPinned }
    val hasUnmuted = selected.any { !it.isMuted }
    val canPin = pinnedCount < pinLimit

    return buildList {
      add(if (hasUnread) ChatListMenuAction.MARK_READ else ChatListMenuAction.MARK_UNREAD)

      if (!isArchived && hasUnpinned && canPin) {
        add(ChatListMenuAction.PIN)
      } else if (!isArchived && !hasUnpinned) {
        add(ChatListMenuAction.UNPIN)
      }

      add(if (isArchived) ChatListMenuAction.UNARCHIVE else ChatListMenuAction.ARCHIVE)
      add(ChatListMenuAction.DELETE)
      add(if (hasUnmuted) ChatListMenuAction.MUTE else ChatListMenuAction.UNMUTE)
      add(ChatListMenuAction.SELECT_ALL)

      if (!isArchived && selected.any(::canAddToFolder)) {
        add(ChatListMenuAction.ADD_TO_FOLDER)
      }
    }
  }

  fun canAddToFolder(thread: ChatListRow.Thread): Boolean = thread.isIndividual || thread.isPushV2Group
}
