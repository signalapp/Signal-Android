/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import org.signal.core.models.badges.Badge
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderRecord
import org.thoughtcrime.securesms.search.SearchFilter

/**
 * Things [ChatListViewModel] needs its host to do.
 */
sealed interface ChatListAction {

  /**
   * Open a chat in the detail pane.
   *
   * @param isIncognito Open it without marking anything as read or sending read receipts.
   * @param startingPosition The message to open the chat at, or -1 for wherever it would open anyway.
   * @param hideKeyboard Whether the keyboard should be put away first, as it is up while searching.
   */
  data class OpenConversation(
    val recipientId: RecipientId,
    val threadId: Long,
    val distributionType: Int,
    val isIncognito: Boolean = false,
    val startingPosition: Int = -1,
    val hideKeyboard: Boolean = false
  ) : ChatListAction

  /** Tell the user that checking their own account's keys failed. */
  data object ShowSelfVerificationFailureSheet : ChatListAction

  /** Ask the user to rate the app, if it is time to. */
  data object ShowRatingPromptIfDue : ChatListAction

  /** Ask the user to prove they are not a robot before they can send again. */
  data object ShowRecaptchaSheet : ChatListAction

  /** Tell the user that their monthly donation was cancelled without them asking. */
  data object ShowDonationCanceledSheet : ChatListAction

  /** Tell the user that a badge from a one-time donation has expired. */
  data class ShowExpiredBadgeSheet(val badge: Badge) : ChatListAction

  /** Take the toolbar out of its search mode. */
  data object CloseToolbarSearch : ChatListAction

  /** Offer the limits on which messages a search finds. */
  data class ShowSearchFilterSheet(val filter: SearchFilter) : ChatListAction

  /** Ask how long to mute chats for. */
  data class ShowMuteDialog(val threadIds: Set<Long>) : ChatListAction

  /** Offer the folders that chats could be added to. */
  data class ShowAddToFolderSheet(val folders: List<ChatFolderRecord>, val threads: List<ChatListRow.Thread>) : ChatListAction

  /** Tell the user that chats were archived, with a way to undo it. */
  data class ShowArchivedNotice(val threadIds: Set<Long>) : ChatListAction

  /** Tell the user that chats were moved back to the chat list, with a way to undo it. */
  data class ShowUnarchivedNotice(val threadIds: Set<Long>) : ChatListAction

  /**
   * Tell the user that the chat they swiped away was archived, with a way to undo it.
   *
   * @param pinnedThreadIds The chats that were pinned beforehand, as archiving a pinned chat unpins it.
   */
  data class ShowSwipeArchivedNotice(val threadId: Long, val pinnedThreadIds: List<Long>) : ChatListAction

  /** Tell the user that the chat they swiped away was moved back to the chat list, with a way to undo it. */
  data class ShowSwipeUnarchivedNotice(val threadId: Long) : ChatListAction

  /** Tell the user that no more chats can be pinned. */
  data class ShowPinLimitNotice(val limit: Int) : ChatListAction

  /** Show the sheet about the person a chat is with. */
  data class ShowRecipientSheet(val recipientId: RecipientId) : ChatListAction

  /** Open the settings of a group chat. */
  data class OpenConversationSettings(val recipientId: RecipientId) : ChatListAction

  /** Show the archive in place of the chat list. */
  data object OpenArchive : ChatListAction

  /** Open the chat folders settings screen. */
  data object OpenChatFolderSettings : ChatListAction

  /** Open the screen that edits one chat folder. */
  data class OpenChatFolderEditor(val folderId: Long) : ChatListAction

  /** Ask how long to mute a folder's chats for. */
  data class ShowMuteFolderDialog(val folderId: Long) : ChatListAction
}
