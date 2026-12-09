/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderRecord

/**
 * A chat folder as stored, along with what is in it right now.
 */
@Parcelize
data class ChatListFolderData(
  val record: ChatFolderRecord,
  val unreadCount: Int = 0,
  val isEmpty: Boolean = false,
  val isMuted: Boolean = false
) : Parcelable
