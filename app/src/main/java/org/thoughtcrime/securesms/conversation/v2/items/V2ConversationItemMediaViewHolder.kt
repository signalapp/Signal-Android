/*
 * Copyright 2023 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2.items

import android.util.TypedValue
import android.view.View
import androidx.constraintlayout.widget.ConstraintSet
import org.signal.core.util.dp
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.components.QuoteView
import org.thoughtcrime.securesms.conversation.v2.data.ConversationMessageElement
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.util.adapter.mapping.MappingModel
import org.thoughtcrime.securesms.util.changeConstraints
import org.thoughtcrime.securesms.util.isStoryReaction
import org.thoughtcrime.securesms.util.visible

/**
 * Represents a media-backed conversation item.
 */
class V2ConversationItemMediaViewHolder<Model : MappingModel<Model>>(
  private val binding: V2ConversationItemMediaBindingBridge,
  private val conversationContext: V2ConversationContext
) : V2ConversationItemTextOnlyViewHolder<Model>(
  binding.textBridge,
  conversationContext,
  V2FooterPositionDelegate(binding)
) {

  init {
    binding.textBridge.bodyWrapper.clipToOutline = true
  }

  override fun bind(model: Model) {
    conversationMessage = (model as ConversationMessageElement).conversationMessage

    if (payload.isNotEmpty()) {
      super.bind(model)
      return
    }

    presentThumbnail()
    super.bind(model)
    presentQuote()
    updateMediaConstraints()
  }

  private fun updateMediaConstraints() {
    binding.bodyContentSpacer.visible = (hasGroupSenderName() && hasThumbnail()) || hasQuote()

    binding.textBridge.root.changeConstraints {
      val maxBodyWidth = if (hasThumbnail()) {
        binding.thumbnailStub.get().thumbWidth
      } else {
        0
      }

      this.constrainMaxWidth(binding.textBridge.bodyWrapper.id, maxBodyWidth)

      if (!binding.textBridge.isIncoming) {
        if (hasThumbnail()) {
          this.connect(R.id.footer_start_pad, ConstraintSet.START, binding.textBridge.bodyWrapper.id, ConstraintSet.START, 0)
        } else {
          this.connect(R.id.footer_start_pad, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, 48.dp)
        }
      }
    }
  }

  private fun presentQuote() {
    val record = requireMediaMessage()
    val quote = record.quote

    if (quote == null) {
      binding.quoteStub.visibility = View.GONE
      return
    }

    val quoteView = binding.quoteStub.get()
    quoteView.setOnClickListener {
      if (conversationContext.selectedItems.isEmpty()) {
        conversationContext.clickListener.onQuoteClicked(record)
      } else {
        conversationContext.clickListener.onItemClick(getMultiselectPartForLatestTouch())
      }
    }

    binding.quoteStub.visibility = View.VISIBLE

    quoteView.setMessageType(
      when {
        conversationMessage.messageRecord.isStoryReaction() && binding.textBridge.isIncoming -> QuoteView.MessageType.STORY_REPLY_INCOMING
        conversationMessage.messageRecord.isStoryReaction() -> QuoteView.MessageType.STORY_REPLY_OUTGOING
        binding.textBridge.isIncoming -> QuoteView.MessageType.INCOMING
        else -> QuoteView.MessageType.OUTGOING
      }
    )

    quoteView.setQuote(
      conversationContext.requestManager,
      quote.id,
      Recipient.live(quote.author).get(),
      quote.displayText,
      quote.missingState,
      quote.attachment,
      if (conversationMessage.messageRecord.isStoryReaction()) conversationMessage.messageRecord.body else null,
      quote.quoteType,
      false,
      conversationMessage.quoteMemberLabel,
      quote.groupRecipientId?.let { Recipient.live(it).get() }
    )

    quoteView.setWallpaperEnabled(conversationContext.hasWallpaper())
    quoteView.setLightChatColorEnabled(
      themeDelegate.isLightChatColor() && conversationMessage.messageRecord.isOutgoing
    )
    quoteView.setTextSize(TypedValue.COMPLEX_UNIT_SP, SignalStore.settings.getMessageQuoteFontSize(context).toFloat())

    val isOutgoing = conversationMessage.messageRecord.isOutgoing
    when (shape) {
      V2ConversationItemShape.MessageShape.SINGLE, V2ConversationItemShape.MessageShape.START -> {
        val isGroupThread = conversationMessage.threadRecipient.isGroup
        quoteView.setTopCornerSizes(
          isOutgoing || !isGroupThread,
          isOutgoing || !isGroupThread
        )
      }

      V2ConversationItemShape.MessageShape.MIDDLE, V2ConversationItemShape.MessageShape.END -> {
        quoteView.setTopCornerSizes(isOutgoing, !isOutgoing)
      }
    }
  }

  private fun presentThumbnail() {
    if (binding.thumbnailStub.resolved() || requireMediaMessage().slideDeck.thumbnailSlides.size == 1) {
      binding.thumbnailStub.get().presentThumbnail(
        mediaMessage = requireMediaMessage(),
        conversationContext = conversationContext
      )
    }
  }

  private fun hasGroupSenderName(): Boolean {
    return binding.textBridge.senderNameWithLabel?.visible == true
  }

  private fun hasThumbnail(): Boolean {
    return binding.thumbnailStub.isVisible
  }

  private fun hasQuote(): Boolean {
    return binding.quoteStub.isVisible
  }

  private fun hasMedia(): Boolean {
    return hasThumbnail() || hasQuote()
  }

  private fun requireMediaMessage(): MmsMessageRecord {
    return conversationMessage.messageRecord as MmsMessageRecord
  }
}
