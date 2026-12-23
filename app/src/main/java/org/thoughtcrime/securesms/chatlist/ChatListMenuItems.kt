/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import android.content.res.Resources
import androidx.annotation.DrawableRes
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import org.thoughtcrime.securesms.R
import org.signal.core.ui.R as CoreUiR

@get:DrawableRes
internal val ChatListMenuAction.iconRes: Int
  get() = when (this) {
    ChatListMenuAction.MARK_READ -> CoreUiR.drawable.symbol_chat_24
    ChatListMenuAction.MARK_UNREAD -> R.drawable.symbol_chat_badge_24
    ChatListMenuAction.PIN -> R.drawable.symbol_pin_24
    ChatListMenuAction.UNPIN -> R.drawable.symbol_pin_slash_24
    ChatListMenuAction.MUTE -> R.drawable.symbol_bell_slash_24
    ChatListMenuAction.UNMUTE -> R.drawable.symbol_bell_24
    ChatListMenuAction.OPEN_INCOGNITO -> CoreUiR.drawable.symbol_view_once_24
    ChatListMenuAction.SELECT -> CoreUiR.drawable.symbol_check_circle_24
    ChatListMenuAction.SELECT_ALL -> CoreUiR.drawable.symbol_check_circle_24
    ChatListMenuAction.ARCHIVE -> R.drawable.symbol_archive_24
    ChatListMenuAction.UNARCHIVE -> R.drawable.symbol_archive_up_24
    ChatListMenuAction.ADD_TO_FOLDER -> R.drawable.symbol_folder_add
    ChatListMenuAction.REMOVE_FROM_FOLDER -> R.drawable.symbol_folder_minus
    ChatListMenuAction.DELETE -> CoreUiR.drawable.symbol_trash_24
  }

/**
 * What the action is called when it applies to [count] chats.
 */
@Composable
internal fun ChatListMenuAction.label(count: Int): String {
  val plural = labelPlural
  val string = labelString
  return when {
    plural != null -> pluralStringResource(plural, count)
    string != null -> stringResource(string)
    else -> INCOGNITO_LABEL
  }
}

/**
 * [label] for menus that are put together outside of a composition.
 */
internal fun ChatListMenuAction.label(resources: Resources, count: Int): String {
  val plural = labelPlural
  val string = labelString
  return when {
    plural != null -> resources.getQuantityString(plural, count)
    string != null -> resources.getString(string)
    else -> INCOGNITO_LABEL
  }
}

private const val INCOGNITO_LABEL = "Open Incognito (Labs)"

private val ChatListMenuAction.labelPlural: Int?
  @PluralsRes get() = when (this) {
    ChatListMenuAction.MARK_READ -> R.plurals.ConversationListFragment_read_plural
    ChatListMenuAction.MARK_UNREAD -> R.plurals.ConversationListFragment_unread_plural
    else -> null
  }

private val ChatListMenuAction.labelString: Int?
  @StringRes get() = when (this) {
    ChatListMenuAction.MARK_READ, ChatListMenuAction.MARK_UNREAD, ChatListMenuAction.OPEN_INCOGNITO -> null
    ChatListMenuAction.PIN -> R.string.ConversationListFragment_pin
    ChatListMenuAction.UNPIN -> R.string.ConversationListFragment_unpin
    ChatListMenuAction.MUTE -> R.string.ConversationListFragment_mute
    ChatListMenuAction.UNMUTE -> R.string.ConversationListFragment_unmute
    ChatListMenuAction.SELECT -> R.string.ConversationListFragment_select
    ChatListMenuAction.SELECT_ALL -> R.string.ConversationListFragment_select_all
    ChatListMenuAction.ARCHIVE -> R.string.ConversationListFragment_archive
    ChatListMenuAction.UNARCHIVE -> R.string.ConversationListFragment_unarchive
    ChatListMenuAction.ADD_TO_FOLDER -> R.string.ConversationListFragment_add_to_folder
    ChatListMenuAction.REMOVE_FROM_FOLDER -> R.string.ConversationListFragment_remove_from_folder
    ChatListMenuAction.DELETE -> R.string.ConversationListFragment_delete
  }
