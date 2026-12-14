/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import assertk.assertThat
import assertk.assertions.containsExactly
import org.junit.Test
import org.thoughtcrime.securesms.chatlist.ChatListMenuAction.ADD_TO_FOLDER
import org.thoughtcrime.securesms.chatlist.ChatListMenuAction.ARCHIVE
import org.thoughtcrime.securesms.chatlist.ChatListMenuAction.DELETE
import org.thoughtcrime.securesms.chatlist.ChatListMenuAction.MARK_READ
import org.thoughtcrime.securesms.chatlist.ChatListMenuAction.MARK_UNREAD
import org.thoughtcrime.securesms.chatlist.ChatListMenuAction.MUTE
import org.thoughtcrime.securesms.chatlist.ChatListMenuAction.OPEN_INCOGNITO
import org.thoughtcrime.securesms.chatlist.ChatListMenuAction.PIN
import org.thoughtcrime.securesms.chatlist.ChatListMenuAction.REMOVE_FROM_FOLDER
import org.thoughtcrime.securesms.chatlist.ChatListMenuAction.SELECT
import org.thoughtcrime.securesms.chatlist.ChatListMenuAction.SELECT_ALL
import org.thoughtcrime.securesms.chatlist.ChatListMenuAction.UNARCHIVE
import org.thoughtcrime.securesms.chatlist.ChatListMenuAction.UNMUTE
import org.thoughtcrime.securesms.chatlist.ChatListMenuAction.UNPIN
import org.thoughtcrime.securesms.chatlist.ChatListTestData.thread

class ChatListMenusTest {

  @Test
  fun `a read, unpinned, unmuted chat in all chats`() {
    assertThat(contextMenu(thread(1))).containsExactly(MARK_UNREAD, PIN, MUTE, SELECT, ADD_TO_FOLDER, ARCHIVE, DELETE)
  }

  @Test
  fun `an unread, pinned, muted chat offers the opposites`() {
    assertThat(contextMenu(thread(1, unreadCount = 2, isPinned = true, isMuted = true))).containsExactly(MARK_READ, UNPIN, UNMUTE, SELECT, ADD_TO_FOLDER, ARCHIVE, DELETE)
  }

  @Test
  fun `incognito is offered when it is turned on`() {
    assertThat(contextMenu(thread(1), isIncognitoEnabled = true)).containsExactly(MARK_UNREAD, PIN, MUTE, OPEN_INCOGNITO, SELECT, ADD_TO_FOLDER, ARCHIVE, DELETE)
  }

  @Test
  fun `a group that folders support can be added to a folder`() {
    assertThat(contextMenu(thread(1, isIndividual = false, isPushV2Group = true))).containsExactly(MARK_UNREAD, PIN, MUTE, SELECT, ADD_TO_FOLDER, ARCHIVE, DELETE)
  }

  @Test
  fun `a chat that is neither a person nor a current group cannot be added to a folder`() {
    assertThat(contextMenu(thread(1, isIndividual = false))).containsExactly(MARK_UNREAD, PIN, MUTE, SELECT, ARCHIVE, DELETE)
  }

  @Test
  fun `inside a folder, a chat can be removed from it`() {
    assertThat(contextMenu(thread(1), isAllChatsFolder = false)).containsExactly(MARK_UNREAD, PIN, MUTE, SELECT, REMOVE_FROM_FOLDER, ARCHIVE, DELETE)
  }

  @Test
  fun `an archived chat can only be selected, unarchived or deleted`() {
    assertThat(contextMenu(thread(1, unreadCount = 2, isArchived = true), isIncognitoEnabled = true)).containsExactly(SELECT, UNARCHIVE, DELETE)
  }

  @Test
  fun `a chat found by searching cannot be selected or moved between folders`() {
    assertThat(ChatListMenus.contextMenu(thread(1), isAllChatsFolder = true, isIncognitoEnabled = false, isFromSearch = true))
      .containsExactly(MARK_UNREAD, PIN, MUTE, ARCHIVE, DELETE)
    assertThat(ChatListMenus.contextMenu(thread(1, isArchived = true), isAllChatsFolder = true, isIncognitoEnabled = false, isFromSearch = true))
      .containsExactly(UNARCHIVE, DELETE)
  }

  @Test
  fun `a selection with something unread, unpinned and unmuted`() {
    assertThat(selectionBar(thread(1, unreadCount = 1), thread(2, isPinned = true, isMuted = true))).containsExactly(MARK_READ, PIN, ARCHIVE, DELETE, MUTE, SELECT_ALL, ADD_TO_FOLDER)
  }

  @Test
  fun `a selection that is all read, pinned and muted offers the opposites`() {
    assertThat(selectionBar(thread(1, isPinned = true, isMuted = true))).containsExactly(MARK_UNREAD, UNPIN, ARCHIVE, DELETE, UNMUTE, SELECT_ALL, ADD_TO_FOLDER)
  }

  @Test
  fun `pinning is not offered once the pin limit is reached`() {
    assertThat(selectionBar(thread(1), pinnedCount = 4)).containsExactly(MARK_UNREAD, ARCHIVE, DELETE, MUTE, SELECT_ALL, ADD_TO_FOLDER)
  }

  @Test
  fun `adding to a folder is offered as long as one selected chat can go in a folder`() {
    val releaseNotes = thread(2, isIndividual = false, isPushV2Group = false)

    assertThat(selectionBar(thread(1), releaseNotes)).containsExactly(MARK_UNREAD, PIN, ARCHIVE, DELETE, MUTE, SELECT_ALL, ADD_TO_FOLDER)
    assertThat(selectionBar(releaseNotes)).containsExactly(MARK_UNREAD, PIN, ARCHIVE, DELETE, MUTE, SELECT_ALL)
  }

  @Test
  fun `the archive offers unarchive, and neither pins nor folders`() {
    assertThat(selectionBar(thread(1, isArchived = true), isArchived = true)).containsExactly(MARK_UNREAD, UNARCHIVE, DELETE, MUTE, SELECT_ALL)
  }

  private fun contextMenu(thread: ChatListRow.Thread, isAllChatsFolder: Boolean = true, isIncognitoEnabled: Boolean = false): List<ChatListMenuAction> {
    return ChatListMenus.contextMenu(thread, isAllChatsFolder = isAllChatsFolder, isIncognitoEnabled = isIncognitoEnabled)
  }

  private fun selectionBar(vararg threads: ChatListRow.Thread, isArchived: Boolean = false, pinnedCount: Int = 0): List<ChatListMenuAction> {
    return ChatListMenus.selectionBar(threads.toList(), isArchived = isArchived, pinnedCount = pinnedCount, pinLimit = 4)
  }
}
