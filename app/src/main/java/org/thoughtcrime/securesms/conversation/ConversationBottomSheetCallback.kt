package org.thoughtcrime.securesms.conversation

import org.thoughtcrime.securesms.conversation.v2.ConversationAdapterV2
import org.thoughtcrime.securesms.database.model.MessageRecord

/**
 * Callback interface for bottom sheets that show conversation data in a conversation and
 * want to manipulate the conversation view.
 */
interface ConversationBottomSheetCallback {
  fun getConversationAdapterListener(): ConversationAdapterV2.ItemClickListener
  fun jumpToMessage(messageRecord: MessageRecord)
  fun unpin(conversationMessage: ConversationMessage)
  fun edit(conversationMessage: ConversationMessage)
  fun onScheduledMessageDeleted(messageId: Long)
  fun copy(conversationMessage: ConversationMessage)
  fun delete(conversationMessage: ConversationMessage)
  fun save(conversationMessage: ConversationMessage)
}
