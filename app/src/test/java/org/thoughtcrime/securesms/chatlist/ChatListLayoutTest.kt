/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import androidx.test.core.app.ApplicationProvider
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.signal.core.ui.SignalLayoutStressTest
import org.signal.core.ui.fonts.SignalSymbols
import org.signal.emoji.EmojiDependenciesRule
import org.thoughtcrime.securesms.chatlist.ChatListTestData.snippet
import org.thoughtcrime.securesms.chatlist.ChatListTestData.thread
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule
import org.thoughtcrime.securesms.testutil.SignalStoreRule

class ChatListLayoutTest : SignalLayoutStressTest() {

  companion object {
    /** Names and messages are whatever people typed, so they may have words too long for the space they get. */
    private val USER_TEXT = setOf(ChatListTestTags.THREAD_TITLE, ChatListTestTags.THREAD_SNIPPET, ChatListTestTags.FOLDER_NAME)

    /**
     * A chat's avatar takes taps from the leading edge of its row to the far side of the avatar, on top of the row's own
     * tap target. That overlap is how the chat list has always worked.
     */
    private val IGNORED = USER_TEXT + (1L..5L).map { ChatListTestTags.avatar(it) }
  }

  /**
   * Rows draw their avatars with AvatarImageView, which reads the recipient cache out of AppDependencies and chat colors
   * out of SignalStore.
   */
  @get:Rule
  val dependencies: RuleChain = RuleChain
    .outerRule(MockAppDependenciesRule())
    .around(SignalStoreRule())
    .around(EmojiDependenciesRule(ApplicationProvider.getApplicationContext()))

  private val populated = listOf(
    ChatListRow.PinnedHeader,
    thread(
      1,
      title = "Weekend hiking crew and assorted friends from the climbing gym",
      snippet = snippet("Does anyone have a spare headlamp I could borrow for the overnight trip? Mine finally gave out.", sender = "Bartholomew"),
      unreadCount = 1234,
      showUnreadMention = true,
      isMuted = true,
      isVerified = true,
      showPin = true
    ),
    thread(2, title = "", isSelf = true, snippet = snippet("Groceries"), deliveryStatus = ChatListRow.DeliveryStatus.READ),
    ChatListRow.ChatsHeader,
    thread(3, title = "Alexandria Montgomery-Fitzgerald", snippet = snippet("Missed voice call", glyph = SignalSymbols.Glyph.PHONE), isForcedUnread = true),
    thread(4, title = "Bartholomew Featherstonehaugh", snippet = snippet(""), date = System.currentTimeMillis() - 3 * 24 * 60 * 60 * 1000L, hasFailedAlert = true),
    thread(5, title = "Gwen Stacy", snippet = snippet("Band practice moved to seven"), deliveryStatus = ChatListRow.DeliveryStatus.PENDING, isArchived = true),
    null,
    ChatListRow.ArchivedFooter(archivedCount = 128)
  )

  private val folders = listOf(
    ChatListFolder(id = 1, name = "", isAllChats = true, unreadCount = 1234, isSelected = true),
    ChatListFolder(id = 2, name = "Family and the neighbours", isAllChats = false, unreadCount = 3),
    ChatListFolder(id = 3, name = "Work", isAllChats = false, isMuted = true),
    ChatListFolder(id = 4, name = "Weekend hiking crew", isAllChats = false, isEmpty = true)
  )

  @Test
  fun `populated`() = assertPassesLayoutChecks(ignoreTags = IGNORED) {
    ChatListScreen(state = ChatListState(isLoaded = true, rows = populated), onEvent = {})
  }

  @Test
  fun `someone typing`() = assertPassesLayoutChecks(ignoreTags = IGNORED) {
    ChatListScreen(state = ChatListState(isLoaded = true, rows = populated, typingThreadIds = setOf(1L, 3L)), onEvent = {})
  }

  @Test
  fun `chat open beside the list`() = assertPassesLayoutChecks(ignoreTags = IGNORED) {
    ChatListScreen(state = ChatListState(isLoaded = true, rows = populated, activeRecipientId = thread(3).recipientId), onEvent = {})
  }

  @Test
  fun `folders`() = assertPassesLayoutChecks(ignoreTags = IGNORED) {
    ChatListScreen(state = ChatListState(isLoaded = true, rows = populated, folders = folders), onEvent = {})
  }

  @Test
  fun `folder menu open`() = assertPassesLayoutChecks(ignoreTags = IGNORED) {
    ChatListScreen(state = ChatListState(isLoaded = true, rows = populated, folders = folders, folderMenuId = 2), onEvent = {})
  }

  /**
   * The bar of actions for the selection is left out: it is a View, which these checks cannot see into.
   */
  @Test
  fun `selecting`() = assertPassesLayoutChecks(ignoreTags = IGNORED) {
    ChatListScreen(state = ChatListState(isLoaded = true, rows = populated, selection = setOf(1L, 3L)), onEvent = {})
  }

  @Test
  fun `chat menu open`() = assertPassesLayoutChecks(ignoreTags = IGNORED) {
    ChatListScreen(state = ChatListState(isLoaded = true, rows = populated, contextMenuThreadId = 3, isIncognitoEnabled = true), onEvent = {})
  }

  @Test
  fun `confirming delete`() = assertPassesLayoutChecks(ignoreTags = IGNORED) {
    ChatListScreen(
      state = ChatListState(
        isLoaded = true,
        rows = populated,
        dialog = ChatListState.Dialog.ConfirmDelete(threadIds = setOf(1L, 3L), isMultiDevice = true, containsActiveGroup = true)
      ),
      onEvent = {}
    )
  }

  @Test
  fun `filtered`() = assertPassesLayoutChecks(ignoreTags = IGNORED) {
    ChatListScreen(
      state = ChatListState(isLoaded = true, rows = listOf(thread(1, unreadCount = 2), ChatListRow.ClearFilterFooter(showTip = true))),
      onEvent = {}
    )
  }

  @Test
  fun `no chats`() = assertPassesLayoutChecks {
    ChatListScreen(state = ChatListState(isLoaded = true, rows = listOf(ChatListRow.Empty)), onEvent = {})
  }

  @Test
  fun `nothing archived`() = assertPassesLayoutChecks {
    ChatListScreen(state = ChatListState(isArchived = true, isLoaded = true, rows = listOf(ChatListRow.ArchivedEmpty)), onEvent = {})
  }

  @Test
  fun `filter matches nothing`() = assertPassesLayoutChecks {
    ChatListScreen(state = ChatListState(isLoaded = true, rows = listOf(ChatListRow.FilterEmpty(showTip = true))), onEvent = {})
  }

  @Test
  fun `empty folder`() = assertPassesLayoutChecks {
    ChatListScreen(state = ChatListState(isLoaded = true, rows = listOf(ChatListRow.FolderEmpty)), onEvent = {})
  }
}
