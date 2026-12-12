/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.appsettings.chats

import androidx.annotation.StringRes
import org.signal.appsettings.R

/**
 * Action a chat list row swipe can run, as offered on the chats settings screen.
 *
 * Mirrors `SettingsValues.ChatListSwipeAction` in the app module, which is where the choice is
 * persisted; the chats settings repository converts between the two.
 */
enum class ChatSwipeAction(@StringRes val labelRes: Int) {
  ARCHIVE(R.string.ChatsSettingsFragment__swipe_action_archive),
  MARK_UNREAD(R.string.ChatsSettingsFragment__swipe_action_mark_unread),
  MUTE(R.string.ChatsSettingsFragment__swipe_action_mute),
  PIN(R.string.ChatsSettingsFragment__swipe_action_pin),
  NONE(R.string.ChatsSettingsFragment__swipe_action_none)
}
