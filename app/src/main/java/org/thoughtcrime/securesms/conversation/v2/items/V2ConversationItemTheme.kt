/*
 * Copyright 2023 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2.items

import android.content.Context
import android.graphics.Color
import androidx.annotation.ColorInt
import androidx.core.content.ContextCompat
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.conversation.ConversationMessage
import org.thoughtcrime.securesms.conversation.v2.items.V2ConversationItemUtils.isThumbnailAtBottomOfBubble
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.util.hasNoBubble
import org.signal.core.ui.R as CoreUiR

/**
 * Color information for conversation items.
 */
class V2ConversationItemTheme(
  private val context: Context,
  private val conversationContext: V2ConversationContext
) {

  fun isLightChatColor(): Boolean {
    return conversationContext.getChatColorsData().chatColors?.isLightChatColor() == true
  }

  @ColorInt
  fun getIncomingGroupSenderColor(recipient: Recipient): Int {
    return conversationContext.getColorizer().getIncomingGroupSenderColor(context, recipient)
  }

  @ColorInt
  fun getReplyIconBackgroundColor(): Int {
    return if (conversationContext.hasWallpaper()) {
      ContextCompat.getColor(context, CoreUiR.color.signal_colorSurface1)
    } else {
      Color.TRANSPARENT
    }
  }

  @ColorInt
  fun getFooterForegroundColor(
    conversationMessage: ConversationMessage
  ): Int {
    if (isLightChatColor() && conversationMessage.messageRecord.isOutgoing) {
      return Color.BLACK
    }

    if (conversationMessage.messageRecord.isThumbnailAtBottomOfBubble(context)) {
      return ContextCompat.getColor(context, CoreUiR.color.signal_colorOnCustom)
    }

    if (conversationMessage.messageRecord.isOutgoing && conversationMessage.messageRecord.hasNoBubble(context) && !conversationContext.hasWallpaper()) {
      return conversationContext.getColorizer().getIncomingFooterTextColor(context, conversationContext.hasWallpaper())
    }

    if (!conversationMessage.messageRecord.isOutgoing && conversationMessage.threadRecipient.isReleaseNotes) {
      return ContextCompat.getColor(context, R.color.release_notes_bubble_text)
    }

    return getColor(
      conversationMessage,
      conversationContext.getColorizer()::getOutgoingFooterTextColor,
      conversationContext.getColorizer()::getIncomingFooterTextColor
    )
  }

  @ColorInt
  fun getBodyTextColor(
    conversationMessage: ConversationMessage
  ): Int {
    if (isLightChatColor() && conversationMessage.messageRecord.isOutgoing) {
      return Color.BLACK
    }

    if (!conversationMessage.messageRecord.isOutgoing && conversationMessage.threadRecipient.isReleaseNotes) {
      return ContextCompat.getColor(context, R.color.release_notes_bubble_text)
    }
    return getColor(
      conversationMessage,
      conversationContext.getColorizer()::getOutgoingBodyTextColor,
      conversationContext.getColorizer()::getIncomingBodyTextColor
    )
  }

  @ColorInt
  fun getBodyBubbleColor(
    conversationMessage: ConversationMessage
  ): Int {
    if (conversationMessage.messageRecord.hasNoBubble(context)) {
      return Color.TRANSPARENT
    }

    return getFooterBubbleColor(conversationMessage)
  }

  @ColorInt
  fun getFooterBubbleColor(
    conversationMessage: ConversationMessage
  ): Int {
    if (isLightChatColor() && conversationMessage.messageRecord.isOutgoing) {
      return Color.WHITE
    }

    return if (conversationMessage.messageRecord.isOutgoing) {
      Color.TRANSPARENT
    } else if (conversationMessage.threadRecipient.isReleaseNotes) {
      ContextCompat.getColor(context, R.color.release_notes_bubble)
    } else {
      if (conversationContext.hasWallpaper()) {
        ContextCompat.getColor(context, R.color.conversation_item_recv_bubble_color_wallpaper)
      } else {
        ContextCompat.getColor(context, R.color.conversation_item_recv_bubble_color_normal)
      }
    }
  }

  @ColorInt
  private fun getColor(
    conversationMessage: ConversationMessage,
    outgoingColor: (Context) -> Int,
    incomingColor: (Context, Boolean) -> Int
  ): Int {
    return if (conversationMessage.messageRecord.isOutgoing) {
      outgoingColor(context)
    } else {
      incomingColor(context, conversationContext.hasWallpaper())
    }
  }
}
