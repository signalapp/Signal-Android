package org.thoughtcrime.securesms.conversationlist

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderRecord
import org.thoughtcrime.securesms.util.adapter.mapping.MappingModel

/**
 * Mapping model of folders used in [ChatFolderAdapter]
 */
@Parcelize
data class ChatFolderMappingModel(
  val chatFolder: ChatFolderRecord,
  val unreadCount: Int,
  val isEmpty: Boolean,
  val isMuted: Boolean,
  val isSelected: Boolean
) : MappingModel<ChatFolderMappingModel>, Parcelable {
  override fun areItemsTheSame(newItem: ChatFolderMappingModel): Boolean {
    return chatFolder.id == newItem.chatFolder.id
  }

  override fun areContentsTheSame(newItem: ChatFolderMappingModel): Boolean {
    return chatFolder == newItem.chatFolder &&
      unreadCount == newItem.unreadCount &&
      isEmpty == newItem.isEmpty &&
      isMuted == newItem.isMuted &&
      isSelected == newItem.isSelected
  }

  override fun getChangePayload(newItem: ChatFolderMappingModel): Any? {
    return if (chatFolder == newItem.chatFolder && isSelected == newItem.isSelected && unreadCount != newItem.unreadCount) {
      UNREAD_COUNT_CHANGED
    } else {
      null
    }
  }

  companion object {
    const val UNREAD_COUNT_CHANGED = "unread_count_changed"
  }
}
