/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

object ChatListTestTags {
  const val LIST = "conversation-list"
  const val THREAD_TITLE = "thread-title"
  const val THREAD_SNIPPET = "thread-snippet"
  const val PIN = "pin"
  const val VERIFIED = "verified"
  const val MUTED = "muted"
  const val FAILED_ALERT = "failed-alert"
  const val TYPING_INDICATOR = "typing-indicator"
  const val DELIVERY_STATUS = "delivery-status"
  const val UNREAD_MENTION = "unread-mention"
  const val UNREAD_COUNT = "unread-count"
  const val ARCHIVED_CHIP = "archived-chip"
  const val PINNED_HEADER = "pinned-header"
  const val CHATS_HEADER = "chats-header"
  const val ARCHIVED_FOOTER = "archived-footer"
  const val CLEAR_FILTER_BUTTON = "clear-filter-button"
  const val CLEAR_FILTER_TIP = "clear-filter-tip"
  const val FOLDER_SETTINGS_BUTTON = "folder-settings-button"
  const val EMPTY = "empty"
  const val ARCHIVED_EMPTY = "archived-empty"
  const val FILTER_EMPTY = "filter-empty"
  const val FOLDER_EMPTY = "folder-empty"
  const val FOLDER_STRIP = "folder-strip"
  const val SEARCH_RESULTS = "search-results"
  const val PULL_TO_FILTER = "pull-to-filter"
  const val SWIPE_TO_ARCHIVE = "swipe-to-archive"
  const val SELECTED_MARK = "selected-mark"
  const val UNSELECTED_MARK = "unselected-mark"
  const val SELECTION_BAR = "selection-bar"
  const val DELETE_DIALOG = "delete-dialog"
  const val PROGRESS_DIALOG = "progress-dialog"
  const val FOLDER_NAME = "folder-name"
  const val FOLDER_UNREAD_COUNT = "folder-unread-count"
  const val FOLDER_MENU_MARK_ALL_READ = "folder-menu-mark-all-read"
  const val FOLDER_MENU_MUTE_ALL = "folder-menu-mute-all"
  const val FOLDER_MENU_UNMUTE_ALL = "folder-menu-unmute-all"
  const val FOLDER_MENU_SETTINGS = "folder-menu-settings"
  const val FOLDER_MENU_EDIT = "folder-menu-edit"

  fun thread(threadId: Long): String = "thread-$threadId"

  fun folder(folderId: Long): String = "folder-$folderId"

  fun avatar(threadId: Long): String = "avatar-$threadId"

  fun menuAction(action: ChatListMenuAction): String = "menu-action-${action.name}"

  fun selectionAction(action: ChatListMenuAction): String = "selection-action-${action.name}"
}
