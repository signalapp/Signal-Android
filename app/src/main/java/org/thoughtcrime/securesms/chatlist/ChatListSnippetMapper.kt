/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import android.content.Context
import android.text.SpannableStringBuilder
import androidx.annotation.StringRes
import androidx.annotation.WorkerThread
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.fonts.SignalSymbols.Glyph
import org.signal.core.ui.util.ExpirationUtil
import org.signal.emoji.EmojiStrings
import org.signal.uicomponents.styledtext.StyleRange
import org.signal.uicomponents.styledtext.StyledString
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.conversation.MessageStyler
import org.thoughtcrime.securesms.conversation.toStyledString
import org.thoughtcrime.securesms.database.MessageTypes
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.database.model.ThreadWithRecipient
import org.thoughtcrime.securesms.database.model.UpdateDescription
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.RecipientIds
import org.thoughtcrime.securesms.recipients.isSelfGroupAdmin
import org.thoughtcrime.securesms.util.MediaUtil
import org.thoughtcrime.securesms.util.SignalE164Util

/**
 * Works out the summary line for a chat from its newest message. Names are resolved as part of this, so it has to run
 * off the main thread.
 *
 * @param resolveRecipient Looks up the people that updates and group messages name.
 */
class ChatListSnippetMapper(
  private val context: Context,
  private val resolveRecipient: (RecipientId) -> Recipient = { Recipient.resolved(it) }
) {

  @WorkerThread
  fun map(thread: ThreadWithRecipient): ChatListSnippet {
    val type = thread.type
    val recipient = thread.recipient
    val body = thread.body

    return when {
      !thread.isMessageRequestAccepted -> {
        updateSnippet(if (thread.isRecipientHidden) R.string.ThreadRecord_hidden_recipient else R.string.ThreadRecord_message_request)
      }
      recipient.isBlocked -> {
        updateSnippet(if (recipient.isGroup) R.string.ThreadRecord_blocked_group else R.string.ThreadRecord_blocked, Glyph.BLOCK)
      }
      MessageTypes.isGroupUpdate(type) -> {
        if (recipient.isPushV2Group) {
          val extras = thread.messageExtras
          val description = if (extras != null) {
            MessageRecord.getGv2ChangeDescription(context, extras, recipient::isSelfGroupAdmin, null)
          } else {
            MessageRecord.getGv2ChangeDescription(context, body, recipient::isSelfGroupAdmin, null)
          }

          updateSnippet(description)
        } else {
          updateSnippet(R.string.ThreadRecord_group_updated, Glyph.GROUP)
        }
      }
      MessageTypes.isGroupQuit(type) -> updateSnippet(R.string.ThreadRecord_left_the_group, Glyph.LEAVE)
      MessageTypes.isKeyExchangeType(type) -> updateSnippet(R.string.ConversationListItem_key_exchange_message)
      MessageTypes.isChatSessionRefresh(type) -> updateSnippet(R.string.ThreadRecord_chat_session_refreshed, Glyph.REFRESH)
      MessageTypes.isEndSessionType(type) -> updateSnippet(R.string.ThreadRecord_secure_session_reset)
      thread.isScheduledMessage -> updateSnippet(R.string.ThreadRecord_scheduled_message, Glyph.CALENDAR)
      MessageTypes.isDraftMessageType(type) -> updateSnippet(context.getString(R.string.ThreadRecord_draft) + " " + body)
      MessageTypes.isOutgoingAudioCall(type) -> call(body, R.string.MessageRecord_outgoing_voice_call, Glyph.PHONE)
      MessageTypes.isOutgoingVideoCall(type) -> call(body, R.string.MessageRecord_outgoing_video_call, Glyph.VIDEO_CAMERA)
      MessageTypes.isIncomingAudioCall(type) -> call(body, R.string.MessageRecord_incoming_voice_call, Glyph.PHONE)
      MessageTypes.isIncomingVideoCall(type) -> call(body, R.string.MessageRecord_incoming_video_call, Glyph.VIDEO_CAMERA)
      MessageTypes.isMissedAudioCall(type) -> call(body, R.string.MessageRecord_missed_voice_call, Glyph.PHONE)
      MessageTypes.isMissedVideoCall(type) -> call(body, R.string.MessageRecord_missed_video_call, Glyph.VIDEO_CAMERA)
      MessageTypes.isGroupCall(type) -> updateSnippet(MessageRecord.getGroupCallUpdateDescription(context, body, false))
      MessageTypes.isJoinedType(type) -> updateSnippet(context.getString(R.string.ThreadRecord_s_is_on_signal, nameOf(recipient.id))).naming(recipient.id)
      MessageTypes.isExpirationTimerUpdate(type) -> {
        val seconds = (thread.expiresIn / 1000).toInt()
        if (seconds <= 0) {
          updateSnippet(R.string.ThreadRecord_disappearing_messages_disabled, Glyph.TIMER_SLASH)
        } else {
          updateSnippet(context.getString(R.string.ThreadRecord_disappearing_message_time_updated_to_s, ExpirationUtil.getExpirationDisplayValue(context, seconds)), Glyph.TIMER)
        }
      }
      MessageTypes.isIdentityUpdate(type) -> {
        val individual = thread.individualRecipientId
        if (individual.isUnknown || !recipient.isGroup) {
          updateSnippet(R.string.ThreadRecord_safety_number_changed)
        } else {
          updateSnippet(context.getString(R.string.ThreadRecord_your_safety_number_with_s_has_changed, nameOf(individual))).naming(individual)
        }
      }
      MessageTypes.isIdentityVerified(type) -> updateSnippet(R.string.ThreadRecord_you_marked_verified)
      MessageTypes.isIdentityDefault(type) -> updateSnippet(R.string.ThreadRecord_you_marked_unverified)
      MessageTypes.isUnsupportedMessageType(type) -> updateSnippet(R.string.ThreadRecord_message_could_not_be_processed)
      MessageTypes.isProfileChange(type) || MessageTypes.isChangeNumber(type) || MessageTypes.isReleaseChannelDonationRequest(type) -> updateSnippet("")
      MessageTypes.isBadDecryptType(type) -> updateSnippet(R.string.ThreadRecord_delivery_issue)
      MessageTypes.isThreadMergeType(type) -> updateSnippet(R.string.ThreadRecord_message_history_has_been_merged)
      MessageTypes.isSessionSwitchoverType(type) -> {
        if (recipient.e164.isPresent) {
          updateSnippet(context.getString(R.string.ThreadRecord_s_belongs_to_s, SignalE164Util.prettyPrint(recipient.requireE164()), recipient.getDisplayName(context)))
        } else {
          updateSnippet(R.string.ThreadRecord_safety_number_changed)
        }
      }
      MessageTypes.isPollTerminate(type) -> updateSnippet(body, Glyph.POLL)
      MessageTypes.isPinnedMessageUpdate(type) -> updateSnippet(body, Glyph.PIN)
      else -> mapMessage(thread)
    }
  }

  private fun mapMessage(thread: ThreadWithRecipient): ChatListSnippet {
    val extra = thread.extra

    return when {
      extra != null && extra.isViewOnce -> updateSnippet(viewOnceDescription(thread.contentType))
      extra != null && extra.deletedBy != null -> {
        val individual = thread.individualRecipientId
        val deletedBy = thread.deletedByRecipientId
        when {
          individual == deletedBy && thread.isOutgoing -> updateSnippet(R.string.ThreadRecord_you_deleted_this_message)
          individual == deletedBy -> updateSnippet(context.getString(R.string.ThreadRecord_s_deleted_this_message, nameOf(deletedBy))).naming(deletedBy)
          else -> updateSnippet(context.getString(R.string.ThreadRecord_admin_deleted_this_message, nameOf(deletedBy))).naming(deletedBy)
        }
      }
      extra != null && extra.isPoll -> updateSnippet(thread.body, Glyph.POLL)
      else -> mapBody(thread)
    }
  }

  private fun mapBody(thread: ThreadWithRecipient): ChatListSnippet {
    val body = SpannableStringBuilder(thread.body)
    MessageStyler.style(thread.date, thread.bodyRanges, body)

    for (index in body.indices) {
      if (body[index] == '\n') {
        body.replace(index, index + 1, " ")
      }
    }

    val text = body.toStyledString()
    val hasMediaEmoji = thread.snippetUri != null && stripMediaPrefix(body, thread.extra?.stickerEmoji)
    val senderId = groupSenderId(thread)

    return ChatListSnippet(
      text = text,
      sender = senderId?.let { senderName(it) },
      thumbnailUri = if (hasMediaEmoji) thread.snippetUri else null,
      thumbnailText = if (hasMediaEmoji) body.toStyledString() else null,
      referencedRecipientIds = setOfNotNull(senderId)
    )
  }

  /**
   * Media messages are summarized with an emoji standing in for the media. Drops it when there is a thumbnail to show
   * in its place.
   *
   * @return Whether there was an emoji to drop.
   */
  private fun stripMediaPrefix(body: SpannableStringBuilder, stickerEmoji: String?): Boolean {
    val prefix = listOfNotNull(EmojiStrings.GIF, EmojiStrings.VIDEO, EmojiStrings.PHOTO, stickerEmoji).firstOrNull { body.startsWith(it) } ?: return false
    body.replace(0, prefix.length, "")
    return true
  }

  private fun groupSenderId(thread: ThreadWithRecipient): RecipientId? {
    return thread.groupMessageSender.takeIf { thread.recipient.isGroup && !it.isUnknown }
  }

  private fun senderName(senderId: RecipientId): String {
    val sender = resolveRecipient(senderId)
    return if (sender.isSelf) context.getString(R.string.MessageRecord_you) else sender.getShortDisplayName(context)
  }

  private fun ChatListSnippet.naming(recipientId: RecipientId): ChatListSnippet {
    return copy(referencedRecipientIds = referencedRecipientIds + recipientId)
  }

  private fun call(body: String, @StringRes fallback: Int, glyph: Glyph): ChatListSnippet {
    return updateSnippet(body.ifEmpty { context.getString(fallback) }, glyph)
  }

  private fun updateSnippet(@StringRes text: Int, glyph: Glyph? = null): ChatListSnippet = updateSnippet(context.getString(text), glyph)

  /**
   * An update only gets its own colour when it also has a symbol to lead it.
   */
  private fun updateSnippet(description: UpdateDescription): ChatListSnippet {
    val snippet = updateSnippet(description.spannable.toString(), description.glyph).copy(referencedRecipientIds = description.mentioned.mapTo(HashSet()) { RecipientIds.from(it) })
    return if (description.glyph != null) snippet.copy(lightTint = description.lightTint, darkTint = description.darkTint) else snippet
  }

  private fun updateSnippet(text: String, glyph: Glyph? = null): ChatListSnippet {
    return ChatListSnippet(
      text = StyledString(text = text, styles = if (text.isEmpty()) emptyList() else listOf(StyleRange(0, text.length, StyleRange.Style.ITALIC))),
      glyph = glyph
    )
  }

  private fun nameOf(recipientId: RecipientId): String = resolveRecipient(recipientId).getDisplayName(context)

  private fun viewOnceDescription(contentType: String?): String {
    return context.getString(
      when {
        MediaUtil.isViewOnceType(contentType) -> R.string.ThreadRecord_view_once_media
        MediaUtil.isVideoType(contentType) -> R.string.ThreadRecord_view_once_video
        else -> R.string.ThreadRecord_view_once_photo
      }
    )
  }
}
