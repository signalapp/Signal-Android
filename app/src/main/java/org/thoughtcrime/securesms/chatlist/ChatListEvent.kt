/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.conversationlist.chatfilter.ConversationFilterSource
import org.thoughtcrime.securesms.conversationlist.chatfilter.FilterPullState
import org.thoughtcrime.securesms.conversationlist.model.ConversationFilter
import org.thoughtcrime.securesms.search.SearchFilter

/**
 * Things that happen on [ChatListScreen]. These can be logged, so they carry ids only.
 */
sealed interface ChatListEvent {

  /** The screen was put up, which happens again each time the user comes back to it. */
  data object ScreenShown : ChatListEvent

  /** The screen came to the foreground. */
  data object ScreenResumed : ChatListEvent

  /** The screen left the foreground. */
  data object ScreenPaused : ChatListEvent

  /** The app came to the foreground while the screen was showing. */
  data object AppForegrounded : ChatListEvent

  /** The chat open beside the list changed. Null when no chat is open there, or the list is shown on its own. */
  data class ActiveConversationChanged(val recipientId: RecipientId?) : ChatListEvent

  /** The user tapped a chat. */
  data class ThreadClicked(val threadId: Long) : ChatListEvent

  /** The user long-pressed a chat. */
  data class ThreadLongClicked(val threadId: Long) : ChatListEvent

  /** The user dismissed a chat's long-press menu without choosing anything. */
  data object ContextMenuDismissed : ChatListEvent

  /** The user chose something from a chat's long-press menu. */
  data class ContextMenuActionClicked(val threadId: Long, val action: ChatListMenuAction) : ChatListEvent

  /** The user chose something from the bar shown while chats are selected. */
  data class SelectionActionClicked(val action: ChatListMenuAction) : ChatListEvent

  /** The user left selection mode, by the toolbar's close button or by going back. */
  data object SelectionClosed : ChatListEvent

  /** The user picked how long to mute chats for. */
  data class MuteUntilSelected(val threadIds: Set<Long>, val until: Long) : ChatListEvent

  /** The user confirmed that the chats they were asked about should be deleted. */
  data object DeleteConfirmed : ChatListEvent

  /** The user dismissed the dialog on screen without confirming it. */
  data object DialogDismissed : ChatListEvent

  /** The user tapped undo on the notice that chats were archived. */
  data class ArchiveUndone(val threadIds: Set<Long>) : ChatListEvent

  /** The user tapped undo on the notice that chats were moved back to the chat list. */
  data class UnarchiveUndone(val threadIds: Set<Long>) : ChatListEvent

  /** The sheet for adding chats to a folder was closed. */
  data object AddToFolderSheetDismissed : ChatListEvent

  /** The toolbar went into its search mode. */
  data object SearchOpened : ChatListEvent

  /** The toolbar left its search mode. */
  data object SearchClosed : ChatListEvent

  /** The user changed what is typed into the search field. */
  data class SearchQueryChanged(val query: String) : ChatListEvent {
    override fun toString(): String = "SearchQueryChanged(length=${query.length})"
  }

  /** The user went back while searching. */
  data object SearchBackPressed : ChatListEvent

  /** A message was sent from somewhere else in the app, which ends any search. */
  data object MessageSent : ChatListEvent

  /** The user tapped the toolbar's button for limiting which messages a search finds. */
  data object SearchFilterClicked : ChatListEvent

  /** The user chose, or cleared, the limits on which messages a search finds. */
  data class SearchFilterChanged(val filter: SearchFilter) : ChatListEvent

  /** The user tapped a chat among the search results. */
  data class SearchThreadClicked(val recipientId: RecipientId, val threadId: Long, val distributionType: Int) : ChatListEvent

  /** The user tapped a message among the search results. */
  data class SearchMessageClicked(val recipientId: RecipientId, val threadId: Long, val receivedTimestamp: Long) : ChatListEvent

  /** The user tapped a contact, or a group found by one of its members, among the search results. */
  data class SearchContactClicked(val recipientId: RecipientId) : ChatListEvent

  /** The user chose something from the long-press menu of a chat among the search results. */
  data class SearchContextMenuActionClicked(val thread: ChatListRow.Thread, val action: ChatListMenuAction) : ChatListEvent

  /** The user swiped a chat away. */
  data class ThreadSwiped(val threadId: Long) : ChatListEvent

  /** The user tapped undo on the notice that a chat they swiped away was archived. */
  data class SwipeArchiveUndone(val threadId: Long, val pinnedThreadIds: List<Long>) : ChatListEvent

  /** The user tapped undo on the notice that a chat they swiped away was moved back to the chat list. */
  data class SwipeUnarchiveUndone(val threadId: Long) : ChatListEvent

  /** The user tapped a chat's avatar. */
  data class AvatarClicked(val threadId: Long) : ChatListEvent

  /** The user tapped the archived chats row at the end of the list. */
  data object ArchivedChatsClicked : ChatListEvent

  /** The user tapped the clear filter button on a filtered list, or closed the chip that says the list is filtered. */
  data object ClearFilterClicked : ChatListEvent

  /** The pull-to-filter latch above the list moved on to another stage of opening or closing. */
  data class FilterPullStateChanged(val state: FilterPullState, val source: ConversationFilterSource) : ChatListEvent

  /** The filter was turned on or off from the toolbar's menu. */
  data class ToolbarFilterChanged(val filter: ConversationFilter) : ChatListEvent

  /** The user tapped the folder settings button, either on an empty chat folder or in a folder's menu. */
  data object FolderSettingsClicked : ChatListEvent

  /** The user tapped a chat folder's chip. */
  data class FolderClicked(val folderId: Long) : ChatListEvent

  /** The user long-pressed a chat folder's chip. */
  data class FolderLongClicked(val folderId: Long) : ChatListEvent

  /** The user dismissed a chat folder's menu without choosing anything. */
  data object FolderMenuDismissed : ChatListEvent

  /** The user chose to mark every chat in a folder as read. */
  data class FolderMarkAllReadClicked(val folderId: Long) : ChatListEvent

  /** The user chose to mute every chat in a folder. */
  data class FolderMuteAllClicked(val folderId: Long) : ChatListEvent

  /** The user picked how long to mute a folder's chats for. */
  data class FolderMuteUntilSelected(val folderId: Long, val until: Long) : ChatListEvent

  /** The user chose to unmute every chat in a folder. */
  data class FolderUnmuteAllClicked(val folderId: Long) : ChatListEvent

  /** The user chose to edit a folder. */
  data class FolderEditClicked(val folderId: Long) : ChatListEvent

  /** The range of rows on screen changed, by scrolling or by the list changing. */
  data class VisibleRowsChanged(val firstIndex: Int, val lastIndex: Int) : ChatListEvent
}
