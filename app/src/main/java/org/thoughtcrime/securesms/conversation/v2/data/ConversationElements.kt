/*
 * Copyright 2023 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2.data

import android.content.Context
import org.thoughtcrime.securesms.conversation.ConversationMessage
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.messagerequests.MessageRequestRecipientInfo
import org.thoughtcrime.securesms.util.adapter.mapping.MappingModel

sealed interface ConversationMessageElement {
  val conversationMessage: ConversationMessage
}

fun ConversationMessage.toConversationElement(context: Context): MappingModel<*> {
  return if (messageRecord.isUpdate) {
    ConversationUpdate(this)
  } else if (messageRecord.isOutgoing) {
    if (isTextOnly(context)) OutgoingTextOnly(this) else OutgoingMedia(this)
  } else {
    if (isTextOnly(context)) IncomingTextOnly(this) else IncomingMedia(this)
  }
}

/**
 * Revisions of an edited message count as the same item so that an edit is treated as a change instead of an insert.
 */
private fun ConversationMessageElement.isSameMessageAs(other: ConversationMessageElement): Boolean {
  return conversationMessage.messageRecord.originalOrOwnId == other.conversationMessage.messageRecord.originalOrOwnId
}

private val MessageRecord.originalOrOwnId: Long
  get() = originalMessageId?.id ?: id

data class ConversationUpdate(
  override val conversationMessage: ConversationMessage
) : ConversationMessageElement, MappingModel<ConversationUpdate> {
  override fun areItemsTheSame(newItem: ConversationUpdate): Boolean {
    return isSameMessageAs(newItem)
  }

  override fun areContentsTheSame(newItem: ConversationUpdate): Boolean {
    return false
  }
}

data class OutgoingTextOnly(
  override val conversationMessage: ConversationMessage
) : ConversationMessageElement, MappingModel<OutgoingTextOnly> {
  override fun areItemsTheSame(newItem: OutgoingTextOnly): Boolean {
    return isSameMessageAs(newItem)
  }

  override fun areContentsTheSame(newItem: OutgoingTextOnly): Boolean {
    return false
  }
}

data class OutgoingMedia(
  override val conversationMessage: ConversationMessage
) : ConversationMessageElement, MappingModel<OutgoingMedia> {
  override fun areItemsTheSame(newItem: OutgoingMedia): Boolean {
    return isSameMessageAs(newItem)
  }

  override fun areContentsTheSame(newItem: OutgoingMedia): Boolean {
    return false
  }
}

data class IncomingTextOnly(
  override val conversationMessage: ConversationMessage
) : ConversationMessageElement, MappingModel<IncomingTextOnly> {
  override fun areItemsTheSame(newItem: IncomingTextOnly): Boolean {
    return isSameMessageAs(newItem)
  }

  override fun areContentsTheSame(newItem: IncomingTextOnly): Boolean {
    return false
  }
}

data class IncomingMedia(
  override val conversationMessage: ConversationMessage
) : ConversationMessageElement, MappingModel<IncomingMedia> {
  override fun areItemsTheSame(newItem: IncomingMedia): Boolean {
    return isSameMessageAs(newItem)
  }

  override fun areContentsTheSame(newItem: IncomingMedia): Boolean {
    return false
  }
}

data class ThreadHeader(val recipientInfo: MessageRequestRecipientInfo, val avatarDownloadState: AvatarDownloadStateCache.DownloadState) : MappingModel<ThreadHeader> {
  override fun areItemsTheSame(newItem: ThreadHeader): Boolean {
    return true
  }

  override fun areContentsTheSame(newItem: ThreadHeader): Boolean {
    return false
  }
}
