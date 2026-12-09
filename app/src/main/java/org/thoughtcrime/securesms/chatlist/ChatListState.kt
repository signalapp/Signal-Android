/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.conversationlist.chatfilter.ConversationFilterSource
import org.thoughtcrime.securesms.conversationlist.model.ConversationFilter
import org.thoughtcrime.securesms.search.SearchFilter

/**
 * Everything [ChatListScreen] needs to render.
 *
 * @param rows One entry per row of the list. Rows that have not been paged in yet are null.
 * @param folders The chat folders to choose between. Empty when there is only the one, or in the archive.
 * @param folderMenuId The folder whose menu is open.
 * @param isAllChatsFolder Whether the list is showing every chat, as opposed to one of the user's own folders.
 * @param filter Which chats the list is limited to, if any.
 * @param filterSource How [filter] was turned on, which decides whether the user is told about pulling to filter.
 * @param isSearchOpen Whether the toolbar is in its search mode.
 * @param searchQuery What the user has typed into the search field, trimmed. Results replace the list once this is not
 * empty.
 * @param searchFilter Limits on which messages a search finds.
 * @param selection The selected chats. The screen is in selection mode whenever there are any.
 * @param selectionActions What can be done to the selected chats.
 * @param contextMenuThreadId The chat whose long-press menu is open.
 * @param rowsGeneration Goes up each time [rows] starts over with a different folder or filter, as opposed to changing
 * in place.
 * @param typingThreadIds The chats someone is typing in right now.
 * @param activeRecipientId Who the chat open beside the list is with, when the list and a chat are shown side by side.
 * @param timestampTick Counts up as time passes, so that relative dates are worked out again.
 */
data class ChatListState(
  val isArchived: Boolean = false,
  val rows: List<ChatListRow?> = emptyList(),
  val isLoaded: Boolean = false,
  val rowsGeneration: Int = 0,
  val folders: List<ChatListFolder> = emptyList(),
  val folderMenuId: Long? = null,
  val isAllChatsFolder: Boolean = true,
  val filter: ConversationFilter = ConversationFilter.OFF,
  val filterSource: ConversationFilterSource = ConversationFilterSource.DRAG,
  val isSearchOpen: Boolean = false,
  val searchQuery: String = "",
  val searchFilter: SearchFilter = SearchFilter.EMPTY,
  val isIncognitoEnabled: Boolean = false,
  val selection: Set<Long> = emptySet(),
  val selectionActions: List<ChatListMenuAction> = emptyList(),
  val contextMenuThreadId: Long? = null,
  val dialog: Dialog = Dialog.None,
  val typingThreadIds: Set<Long> = emptySet(),
  val activeRecipientId: RecipientId? = null,
  val timestampTick: Int = 0
) {
  val isSelecting: Boolean
    get() = selection.isNotEmpty()

  val isShowingSearchResults: Boolean
    get() = searchQuery.isNotEmpty()

  sealed interface Dialog {
    data object None : Dialog

    /** Asks whether to delete [threadIds] for good. */
    data class ConfirmDelete(val threadIds: Set<Long>, val isMultiDevice: Boolean, val containsActiveGroup: Boolean) : Dialog

    /** Holds the screen while [count] chats are deleted. */
    data class Deleting(val count: Int) : Dialog

    /** Holds the screen while something that should be quick is carried out. */
    data object Working : Dialog
  }

  override fun toString(): String {
    return "ChatListState(isArchived=$isArchived, rows=${rows.size}, rowsGeneration=$rowsGeneration, isLoaded=$isLoaded, folders=$folders, folderMenuId=$folderMenuId, isAllChatsFolder=$isAllChatsFolder, filter=$filter, isSearchOpen=$isSearchOpen, searchQueryLength=${searchQuery.length}, selection=$selection, contextMenuThreadId=$contextMenuThreadId, dialog=$dialog, typingThreadIds=$typingThreadIds, activeRecipientId=$activeRecipientId, timestampTick=$timestampTick)"
  }
}
