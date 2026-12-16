/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.containsExactly
import assertk.assertions.doesNotContain
import assertk.assertions.isEmpty
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.emoji.EmojiDependenciesRule
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.chatlist.ChatListTestData.snippet
import org.thoughtcrime.securesms.chatlist.ChatListTestData.thread
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule
import org.thoughtcrime.securesms.testutil.SignalStoreRule

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ChatListScreenTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  /**
   * Rows draw their avatars with AvatarImageView, which reads the recipient cache out of AppDependencies and chat colors
   * out of SignalStore.
   */
  @get:Rule
  val dependencies: RuleChain = RuleChain
    .outerRule(MockAppDependenciesRule())
    .around(SignalStoreRule())
    .around(EmojiDependenciesRule(ApplicationProvider.getApplicationContext()))

  private val events = mutableListOf<ChatListEvent>()

  private val interactions: List<ChatListEvent>
    get() = events.filterNot { it is ChatListEvent.VisibleRowsChanged }

  @Test
  fun `the rows on screen are reported so that they can be paged in`() {
    setContent(thread(1), thread(2), thread(3))

    composeTestRule.waitForIdle()

    assertThat(events).contains(ChatListEvent.VisibleRowsChanged(firstIndex = 0, lastIndex = 2))
  }

  @Test
  fun `a chat shows its title and snippet`() {
    setContent(thread(1, title = "Miles Morales", snippet = snippet("On my way.")))

    composeTestRule.onNodeWithText("Miles Morales").assertIsDisplayed()
    composeTestRule.onNodeWithText("On my way.").assertIsDisplayed()
  }

  @Test
  fun `the chat with yourself is titled Note to Self`() {
    setContent(thread(1, title = "Peter Parker", isSelf = true))

    composeTestRule.onNodeWithText("Note to Self").assertIsDisplayed()
    composeTestRule.onNodeWithText("Peter Parker").assertDoesNotExist()
  }

  @Test
  fun `an unread chat shows how many messages are unread`() {
    setContent(thread(1, unreadCount = 12))

    composeTestRule.onNodeWithText("12").assertIsDisplayed()
  }

  @Test
  fun `a group message is led by who sent it`() {
    setContent(thread(1, snippet = snippet("On my way.", sender = "Miles")))

    composeTestRule.onNodeWithText("Miles: On my way.").assertIsDisplayed()
  }

  @Test
  fun `the snippet is hidden behind the typing indicator while someone is typing`() {
    setContent(ChatListState(isLoaded = true, rows = listOf(thread(1), thread(2)), typingThreadIds = setOf(2L)))

    composeTestRule.onNodeWithTag(ChatListTestTags.TYPING_INDICATOR, useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithText("Message 1").assertIsDisplayed()
    composeTestRule.onNodeWithText("Message 2").assertDoesNotExist()
  }

  @Test
  fun `a plain chat has none of the markers`() {
    setContent(thread(1))

    listOf(
      ChatListTestTags.PIN,
      ChatListTestTags.VERIFIED,
      ChatListTestTags.MUTED,
      ChatListTestTags.FAILED_ALERT,
      ChatListTestTags.TYPING_INDICATOR,
      ChatListTestTags.DELIVERY_STATUS,
      ChatListTestTags.UNREAD_MENTION,
      ChatListTestTags.UNREAD_COUNT,
      ChatListTestTags.ARCHIVED_CHIP
    ).forEach { composeTestRule.onNodeWithTag(it).assertDoesNotExist() }
  }

  @Test
  fun `a pinned, verified, muted chat shows each marker`() {
    setContent(thread(1, showPin = true, isVerified = true, isMuted = true))

    composeTestRule.onNodeWithTag(ChatListTestTags.PIN, useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ChatListTestTags.VERIFIED, useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ChatListTestTags.MUTED, useUnmergedTree = true).assertIsDisplayed()
  }

  @Test
  fun `an outgoing message shows how far it has got`() {
    setContent(
      thread(1, deliveryStatus = ChatListRow.DeliveryStatus.SENT),
      thread(2, deliveryStatus = ChatListRow.DeliveryStatus.DELIVERED),
      thread(3, deliveryStatus = ChatListRow.DeliveryStatus.READ)
    )

    composeTestRule.onNodeWithContentDescription("Sent").assertIsDisplayed()
    composeTestRule.onNodeWithContentDescription("Delivered").assertIsDisplayed()
    composeTestRule.onNodeWithContentDescription("Message read").assertIsDisplayed()
  }

  @Test
  fun `a failed send shows the alert`() {
    setContent(thread(1, hasFailedAlert = true))

    composeTestRule.onNodeWithTag(ChatListTestTags.FAILED_ALERT, useUnmergedTree = true).assertIsDisplayed()
  }

  @Test
  fun `an unread mention is marked alongside the unread count`() {
    setContent(thread(1, unreadCount = 4, showUnreadMention = true))

    composeTestRule.onNodeWithTag(ChatListTestTags.UNREAD_MENTION, useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithText("4").assertIsDisplayed()
  }

  @Test
  fun `an archived chat is labelled`() {
    setContent(thread(1, isArchived = true))

    composeTestRule.onNodeWithTag(ChatListTestTags.ARCHIVED_CHIP, useUnmergedTree = true).assertIsDisplayed()
  }

  @Test
  fun `the chat open beside the list is highlighted`() {
    setContent(ChatListState(isLoaded = true, rows = listOf(thread(1), thread(2)), activeRecipientId = thread(2).recipientId))

    composeTestRule.onNodeWithTag(ChatListTestTags.thread(2)).assertIsSelected()
    composeTestRule.onNodeWithTag(ChatListTestTags.thread(1)).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
  }

  @Test
  fun `a list showing its start stays there when a chat arrives ahead of it`() {
    val state = mutableStateOf(ChatListState(isLoaded = true, rows = (1L..30L).map { thread(it) }))
    composeTestRule.setContent {
      ChatListScreen(state = state.value, onEvent = { events += it })
    }

    state.value = state.value.copy(rows = listOf(thread(99)) + state.value.rows)

    composeTestRule.onNodeWithTag(ChatListTestTags.thread(99)).assertIsDisplayed()
  }

  @Test
  fun `a chat that leaves the list fades out before the rest close up`() {
    val state = mutableStateOf(ChatListState(isLoaded = true, rows = listOf(thread(1), thread(2), thread(3))))
    composeTestRule.setContent {
      ChatListScreen(state = state.value, onEvent = { events += it })
    }
    composeTestRule.mainClock.autoAdvance = false

    state.value = state.value.copy(rows = listOf(thread(1), thread(3)))
    composeTestRule.mainClock.advanceTimeBy(60)
    composeTestRule.onNodeWithTag(ChatListTestTags.thread(2)).assertExists()

    composeTestRule.mainClock.advanceTimeBy(200)
    composeTestRule.onNodeWithTag(ChatListTestTags.thread(2)).assertDoesNotExist()
    composeTestRule.onNodeWithTag(ChatListTestTags.thread(3)).assertIsDisplayed()
  }

  @Test
  fun `a scrolled list keeps its place when a chat arrives ahead of it`() {
    val state = mutableStateOf(ChatListState(isLoaded = true, rows = (1L..30L).map { thread(it) }))
    composeTestRule.setContent {
      ChatListScreen(state = state.value, onEvent = { events += it })
    }
    scrollTo(ChatListTestTags.thread(20))

    state.value = state.value.copy(rows = listOf(thread(99)) + state.value.rows)

    composeTestRule.onNodeWithTag(ChatListTestTags.thread(20)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ChatListTestTags.thread(99)).assertDoesNotExist()
  }

  @Test
  fun `there is no folder strip without folders to choose between`() {
    setContent(thread(1))

    composeTestRule.onNodeWithTag(ChatListTestTags.FOLDER_STRIP).assertDoesNotExist()
  }

  @Test
  fun `folders are shown by name with the selected one marked`() {
    setContent(folderState())

    composeTestRule.onNodeWithText("All chats").assertIsDisplayed()
    composeTestRule.onNodeWithText("Family").assertIsDisplayed()
    composeTestRule.onNodeWithTag(ChatListTestTags.folder(1)).assertIsSelected()
    composeTestRule.onNodeWithTag(ChatListTestTags.folder(2)).assertIsNotSelected()
  }

  @Test
  fun `a folder shows its unread count, capped at 99`() {
    setContent(folderState())

    composeTestRule.onNodeWithText("12").assertIsDisplayed()
    composeTestRule.onNodeWithText("99+").assertIsDisplayed()
  }

  @Test
  fun `clicking a folder emits FolderClicked`() {
    setContent(folderState())

    composeTestRule.onNodeWithTag(ChatListTestTags.folder(2)).performClick()

    assertThat(interactions).containsExactly(ChatListEvent.FolderClicked(2))
  }

  @Test
  fun `long-pressing a folder emits FolderLongClicked`() {
    setContent(folderState())

    composeTestRule.onNodeWithTag(ChatListTestTags.folder(2)).performTouchInput { longClick() }

    assertThat(interactions).containsExactly(ChatListEvent.FolderLongClicked(2))
  }

  @Test
  fun `the all chats menu offers mark all read, mute all and folder settings`() {
    setContent(folderState(folderMenuId = 1))

    composeTestRule.onNodeWithTag(ChatListTestTags.FOLDER_MENU_MARK_ALL_READ).performClick()
    composeTestRule.onNodeWithTag(ChatListTestTags.FOLDER_MENU_MUTE_ALL).performClick()
    composeTestRule.onNodeWithTag(ChatListTestTags.FOLDER_MENU_SETTINGS).performClick()
    composeTestRule.onNodeWithTag(ChatListTestTags.FOLDER_MENU_EDIT).assertDoesNotExist()

    assertThat(interactions).containsExactly(
      ChatListEvent.FolderMarkAllReadClicked(1),
      ChatListEvent.FolderMuteAllClicked(1),
      ChatListEvent.FolderSettingsClicked
    )
  }

  @Test
  fun `a muted folder with nothing unread offers unmute all and edit`() {
    setContent(folderState(folderMenuId = 3))

    composeTestRule.onNodeWithTag(ChatListTestTags.FOLDER_MENU_MARK_ALL_READ).assertDoesNotExist()
    composeTestRule.onNodeWithTag(ChatListTestTags.FOLDER_MENU_MUTE_ALL).assertDoesNotExist()
    composeTestRule.onNodeWithTag(ChatListTestTags.FOLDER_MENU_UNMUTE_ALL).performClick()
    composeTestRule.onNodeWithTag(ChatListTestTags.FOLDER_MENU_EDIT).performClick()

    assertThat(interactions).containsExactly(
      ChatListEvent.FolderUnmuteAllClicked(3),
      ChatListEvent.FolderEditClicked(3)
    )
  }

  @Test
  fun `an empty folder cannot be muted or unmuted`() {
    setContent(folderState(folderMenuId = 4))

    composeTestRule.onNodeWithTag(ChatListTestTags.FOLDER_MENU_MUTE_ALL).assertDoesNotExist()
    composeTestRule.onNodeWithTag(ChatListTestTags.FOLDER_MENU_UNMUTE_ALL).assertDoesNotExist()
    composeTestRule.onNodeWithTag(ChatListTestTags.FOLDER_MENU_EDIT).assertIsDisplayed()
  }

  @Test
  fun `choosing another folder starts its chats from the top`() {
    val state = mutableStateOf(folderState(rows = (1L..30L).map { thread(it) }))
    composeTestRule.setContent {
      ChatListScreen(state = state.value, onEvent = { events += it })
    }
    scrollTo(ChatListTestTags.thread(20))

    state.value = state.value.copy(folders = state.value.folders.map { it.copy(isSelected = it.id == 2L) })

    composeTestRule.onNodeWithTag(ChatListTestTags.thread(1)).assertIsDisplayed()
  }

  @Test
  fun `swiping a chat most of the way towards the end emits ThreadSwiped`() {
    setContent(thread(1), thread(2))

    composeTestRule.onNodeWithTag(ChatListTestTags.thread(2)).performTouchInput { swipeRight(startX = left + 20f, endX = right - 20f, durationMillis = 400) }
    composeTestRule.waitForIdle()

    assertThat(interactions).containsExactly(ChatListEvent.ThreadSwiped(2))
  }

  @Test
  fun `a short swipe lets the chat settle back`() {
    setContent(thread(1), thread(2))

    composeTestRule.onNodeWithTag(ChatListTestTags.thread(2)).performTouchInput { swipeRight(startX = left + 20f, endX = left + width * 0.25f, durationMillis = 1500) }
    composeTestRule.waitForIdle()

    assertThat(interactions).isEmpty()
  }

  @Test
  fun `swiping towards the start does not swipe the chat away`() {
    setContent(thread(1), thread(2))

    composeTestRule.onNodeWithTag(ChatListTestTags.thread(2)).performTouchInput { swipeLeft(startX = right - 20f, endX = left + 20f, durationMillis = 400) }
    composeTestRule.waitForIdle()

    assertThat(interactions).doesNotContain(ChatListEvent.ThreadSwiped(2))
  }

  @Test
  fun `chats cannot be swiped away while selecting`() {
    setContent(ChatListState(isLoaded = true, rows = listOf(thread(1), thread(2)), selection = setOf(1L)))

    composeTestRule.onNodeWithTag(ChatListTestTags.thread(2)).performTouchInput { swipeRight(startX = left + 20f, endX = right - 20f, durationMillis = 400) }
    composeTestRule.waitForIdle()

    assertThat(interactions).doesNotContain(ChatListEvent.ThreadSwiped(2))
  }

  @Test
  fun `the host's header is shown above the list`() {
    composeTestRule.setContent {
      ChatListScreen(
        state = ChatListState(isLoaded = true, rows = listOf(thread(1))),
        onEvent = { events += it },
        header = { Text("a banner") }
      )
    }

    composeTestRule.onNodeWithText("a banner").assertIsDisplayed()
    composeTestRule.onNodeWithTag(ChatListTestTags.thread(1)).assertIsDisplayed()
  }

  @Test
  fun `search results take the place of the list once something is typed`() {
    composeTestRule.setContent {
      ChatListScreen(
        state = ChatListState(isLoaded = true, rows = listOf(thread(1)), isSearchOpen = true, searchQuery = "miles"),
        onEvent = { events += it },
        searchResults = { Text("results for miles") }
      )
    }

    composeTestRule.onNodeWithText("results for miles").assertIsDisplayed()
    composeTestRule.onNodeWithTag(ChatListTestTags.LIST).assertDoesNotExist()
  }

  @Test
  fun `the list stays while the search field is empty`() {
    composeTestRule.setContent {
      ChatListScreen(
        state = ChatListState(isLoaded = true, rows = listOf(thread(1)), isSearchOpen = true),
        onEvent = { events += it },
        searchResults = { Text("results") }
      )
    }

    composeTestRule.onNodeWithTag(ChatListTestTags.LIST).assertIsDisplayed()
    composeTestRule.onNodeWithText("results").assertDoesNotExist()
  }

  @Test
  fun `long-pressing a chat emits ThreadLongClicked`() {
    setContent(thread(1), thread(2))

    composeTestRule.onNodeWithTag(ChatListTestTags.thread(2)).performTouchInput { longClick() }

    assertThat(interactions).containsExactly(ChatListEvent.ThreadLongClicked(2))
  }

  @Test
  fun `a chat's open menu offers its actions, and choosing one emits it`() {
    setContent(ChatListState(isLoaded = true, rows = listOf(thread(1), thread(2)), contextMenuThreadId = 2))

    composeTestRule.onNodeWithTag(ChatListTestTags.menuAction(ChatListMenuAction.MARK_UNREAD)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ChatListTestTags.menuAction(ChatListMenuAction.REMOVE_FROM_FOLDER)).assertDoesNotExist()
    composeTestRule.onNodeWithTag(ChatListTestTags.menuAction(ChatListMenuAction.ARCHIVE)).performClick()

    assertThat(interactions).containsExactly(ChatListEvent.ContextMenuActionClicked(2, ChatListMenuAction.ARCHIVE))
  }

  @Test
  fun `inside a folder the menu offers to remove the chat from it`() {
    setContent(ChatListState(isLoaded = true, rows = listOf(thread(1)), contextMenuThreadId = 1, isAllChatsFolder = false))

    composeTestRule.onNodeWithTag(ChatListTestTags.menuAction(ChatListMenuAction.REMOVE_FROM_FOLDER)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ChatListTestTags.menuAction(ChatListMenuAction.ADD_TO_FOLDER)).assertDoesNotExist()
  }

  @Test
  fun `no menu is shown until a chat's menu is opened`() {
    setContent(thread(1))

    composeTestRule.onNodeWithTag(ChatListTestTags.menuAction(ChatListMenuAction.DELETE)).assertDoesNotExist()
  }

  @Test
  fun `while selecting, every chat is marked as selected or not`() {
    setContent(ChatListState(isLoaded = true, rows = listOf(thread(1), thread(2)), selection = setOf(2L)))

    composeTestRule.onAllNodesWithTag(ChatListTestTags.SELECTED_MARK, useUnmergedTree = true).assertCountEquals(1)
    composeTestRule.onAllNodesWithTag(ChatListTestTags.UNSELECTED_MARK, useUnmergedTree = true).assertCountEquals(1)
    composeTestRule.onNodeWithTag(ChatListTestTags.thread(2)).assertIsSelected()
  }

  @Test
  fun `chats are not marked when nothing is selected`() {
    setContent(thread(1), thread(2))

    composeTestRule.onAllNodesWithTag(ChatListTestTags.SELECTED_MARK, useUnmergedTree = true).assertCountEquals(0)
    composeTestRule.onAllNodesWithTag(ChatListTestTags.UNSELECTED_MARK, useUnmergedTree = true).assertCountEquals(0)
  }

  @Test
  fun `while selecting, the avatar has no tap target of its own`() {
    setContent(ChatListState(isLoaded = true, rows = listOf(thread(1)), selection = setOf(1L)))

    composeTestRule.onNodeWithTag(ChatListTestTags.avatar(1)).assertDoesNotExist()
  }

  @Test
  fun `confirming the delete question emits DeleteConfirmed`() {
    setContent(deleteState())

    composeTestRule.onNodeWithText("Delete").performClick()

    assertThat(interactions).containsExactly(ChatListEvent.DeleteConfirmed)
  }

  @Test
  fun `cancelling the delete question emits DialogDismissed`() {
    setContent(deleteState())

    composeTestRule.onNodeWithText("Cancel").performClick()

    assertThat(interactions).containsExactly(ChatListEvent.DialogDismissed)
  }

  @Test
  fun `the delete question warns about linked devices and groups when they are involved`() {
    setContent(deleteState(isMultiDevice = true, containsActiveGroup = true))
    val expected = ApplicationProvider.getApplicationContext<Application>().resources.getQuantityString(
      R.plurals.ConversationListFragment_this_will_permanently_delete_all_n_selected_conversations_linked_device_group,
      2,
      2
    )

    composeTestRule.onNodeWithText(expected).assertIsDisplayed()
  }

  @Test
  fun `clicking a chat's avatar emits AvatarClicked`() {
    setContent(thread(1), thread(2))

    composeTestRule.onNodeWithTag(ChatListTestTags.avatar(2)).performClick()

    assertThat(interactions).containsExactly(ChatListEvent.AvatarClicked(2))
  }

  @Test
  fun `the avatar's tap target runs from the leading edge and the full height of the row`() {
    setContent(thread(1))

    composeTestRule.onNodeWithTag(ChatListTestTags.avatar(1)).performTouchInput { click(Offset(1f, height - 1f)) }

    assertThat(interactions).containsExactly(ChatListEvent.AvatarClicked(1))
  }

  @Test
  fun `clicking a chat emits ThreadClicked`() {
    setContent(thread(1), thread(2))

    composeTestRule.onNodeWithTag(ChatListTestTags.thread(2)).performClick()

    assertThat(interactions).containsExactly(ChatListEvent.ThreadClicked(2))
  }

  @Test
  fun `rows that are not loaded yet leave the loaded ones in place`() {
    setContent(thread(1), null, thread(3))

    composeTestRule.onNodeWithTag(ChatListTestTags.thread(1)).assertIsDisplayed()
    scrollTo(ChatListTestTags.thread(3))
    composeTestRule.onNodeWithTag(ChatListTestTags.thread(3)).assertIsDisplayed()
  }

  @Test
  fun `pinned and unpinned chats get their headers`() {
    setContent(ChatListRow.PinnedHeader, thread(1), ChatListRow.ChatsHeader, thread(2))

    composeTestRule.onNodeWithTag(ChatListTestTags.PINNED_HEADER).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ChatListTestTags.CHATS_HEADER).assertIsDisplayed()
  }

  @Test
  fun `clicking the archived footer emits ArchivedChatsClicked`() {
    setContent(thread(1), ChatListRow.ArchivedFooter(archivedCount = 4))

    composeTestRule.onNodeWithText("Archived chats (4)").assertIsDisplayed()
    composeTestRule.onNodeWithTag(ChatListTestTags.ARCHIVED_FOOTER).performClick()

    assertThat(interactions).containsExactly(ChatListEvent.ArchivedChatsClicked)
  }

  @Test
  fun `clicking clear filter under a filtered list emits ClearFilterClicked`() {
    setContent(thread(1), ChatListRow.ClearFilterFooter(showTip = false))

    composeTestRule.onNodeWithTag(ChatListTestTags.CLEAR_FILTER_TIP).assertDoesNotExist()
    composeTestRule.onNodeWithTag(ChatListTestTags.CLEAR_FILTER_BUTTON).performClick()

    assertThat(interactions).containsExactly(ChatListEvent.ClearFilterClicked)
  }

  @Test
  fun `the pull down tip is shown when asked for`() {
    setContent(thread(1), ChatListRow.ClearFilterFooter(showTip = true))

    composeTestRule.onNodeWithTag(ChatListTestTags.CLEAR_FILTER_TIP).assertIsDisplayed()
  }

  @Test
  fun `clicking clear filter when the filter matches nothing emits ClearFilterClicked`() {
    setContent(ChatListRow.FilterEmpty(showTip = false))

    composeTestRule.onNodeWithTag(ChatListTestTags.FILTER_EMPTY).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ChatListTestTags.CLEAR_FILTER_BUTTON).performClick()

    assertThat(interactions).containsExactly(ChatListEvent.ClearFilterClicked)
  }

  @Test
  fun `clicking folder settings in an empty folder emits FolderSettingsClicked`() {
    setContent(ChatListRow.FolderEmpty)

    composeTestRule.onNodeWithTag(ChatListTestTags.FOLDER_EMPTY).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ChatListTestTags.FOLDER_SETTINGS_BUTTON).performClick()

    assertThat(interactions).containsExactly(ChatListEvent.FolderSettingsClicked)
  }

  @Test
  fun `with no chats the empty notice is shown`() {
    setContent(ChatListRow.Empty)

    composeTestRule.onNodeWithTag(ChatListTestTags.EMPTY).assertIsDisplayed()
  }

  @Test
  fun `with nothing archived the archive's empty notice is shown`() {
    setContent(ChatListRow.ArchivedEmpty)

    composeTestRule.onNodeWithTag(ChatListTestTags.ARCHIVED_EMPTY).assertIsDisplayed()
  }

  private fun deleteState(isMultiDevice: Boolean = false, containsActiveGroup: Boolean = false): ChatListState {
    return ChatListState(
      isLoaded = true,
      rows = listOf(thread(1), thread(2)),
      dialog = ChatListState.Dialog.ConfirmDelete(threadIds = setOf(1L, 2L), isMultiDevice = isMultiDevice, containsActiveGroup = containsActiveGroup)
    )
  }

  private fun folderState(folderMenuId: Long? = null, rows: List<ChatListRow?> = listOf(thread(1))): ChatListState {
    return ChatListState(
      isLoaded = true,
      rows = rows,
      folderMenuId = folderMenuId,
      folders = listOf(
        ChatListFolder(id = 1, name = "", isAllChats = true, unreadCount = 12, isSelected = true),
        ChatListFolder(id = 2, name = "Family", isAllChats = false, unreadCount = 150),
        ChatListFolder(id = 3, name = "Work", isAllChats = false, isMuted = true),
        ChatListFolder(id = 4, name = "Gym", isAllChats = false, isEmpty = true)
      )
    )
  }

  private fun setContent(vararg rows: ChatListRow?) {
    setContent(ChatListState(isLoaded = true, rows = rows.toList()))
  }

  private fun setContent(state: ChatListState) {
    composeTestRule.setContent {
      ChatListScreen(
        state = state,
        onEvent = { events += it }
      )
    }
  }

  private fun scrollTo(testTag: String) {
    composeTestRule.onNodeWithTag(ChatListTestTags.LIST)
      .performScrollToNode(hasTestTag(testTag))
  }
}
