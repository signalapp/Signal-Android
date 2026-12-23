/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderRecord

/**
 * The parts of a [ChatFolderRecord] that decide which threads it contains. Thread queries are built from this, so two
 * folders with equal queries always list the same threads.
 */
data class ChatFolderQuery(
  val id: Long,
  val folderType: ChatFolderRecord.FolderType,
  val includedChats: List<Long>,
  val excludedChats: List<Long>,
  val showUnread: Boolean,
  val showMutedChats: Boolean,
  val showIndividualChats: Boolean,
  val showGroupChats: Boolean
) {
  companion object {
    fun from(folder: ChatFolderRecord): ChatFolderQuery {
      return ChatFolderQuery(
        id = folder.id,
        folderType = folder.folderType,
        includedChats = folder.includedChats,
        excludedChats = folder.excludedChats,
        showUnread = folder.showUnread,
        showMutedChats = folder.showMutedChats,
        showIndividualChats = folder.showIndividualChats,
        showGroupChats = folder.showGroupChats
      )
    }
  }
}
