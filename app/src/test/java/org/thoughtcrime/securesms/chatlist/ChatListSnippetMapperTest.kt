/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.PNI
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.fonts.SignalSymbols.Glyph
import org.signal.core.ui.util.ExpirationUtil
import org.signal.core.util.Base64
import org.signal.core.util.BidiUtil
import org.signal.emoji.EmojiStrings
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.signal.uicomponents.styledtext.StyleRange
import org.signal.uicomponents.styledtext.StyledString
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.database.MessageTypes
import org.thoughtcrime.securesms.database.ThreadTable
import org.thoughtcrime.securesms.database.model.ThreadWithRecipient
import org.thoughtcrime.securesms.database.model.databaseprotos.DecryptedGroupV2Context
import org.thoughtcrime.securesms.groups.v2.ChangeBuilder
import org.thoughtcrime.securesms.keyvalue.AccountValues
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.RecipientIds
import org.thoughtcrime.securesms.util.SignalE164Util
import org.whispersystems.signalservice.api.push.ServiceIds
import java.util.Optional
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ChatListSnippetMapperTest {

  companion object {
    private const val SECURE = MessageTypes.SECURE_MESSAGE_BIT or MessageTypes.PUSH_MESSAGE_BIT
    private const val INCOMING = MessageTypes.BASE_INBOX_TYPE or SECURE
    private const val OUTGOING = MessageTypes.BASE_SENT_TYPE or SECURE

    private val THREAD_RECIPIENT = RecipientId.from(10)
    private val MEMBER = RecipientId.from(11)
    private val ADMIN = RecipientId.from(12)
    private val SELF = RecipientId.from(13)
  }

  private val context: Context = ApplicationProvider.getApplicationContext()

  private val people = mapOf(
    THREAD_RECIPIENT to person(THREAD_RECIPIENT, name = "Miles Morales", shortName = "Miles"),
    MEMBER to person(MEMBER, name = "Gwen Stacy", shortName = "Gwen"),
    ADMIN to person(ADMIN, name = "May Parker", shortName = "May"),
    SELF to person(SELF, name = "Peter Parker", shortName = "Peter", self = true)
  )

  private val mapper = ChatListSnippetMapper(context = context, resolveRecipient = { people.getValue(it) })

  @Test
  fun `a message is summarized by its text, with line breaks flattened`() {
    assertThat(mapper.map(thread(body = "On my way.\nSee you soon"))).isEqualTo(ChatListSnippet(text = StyledString("On my way. See you soon")))
  }

  @Test
  fun `a message in a group names who sent it`() {
    assertThat(mapper.map(thread(group = true) { every { groupMessageSender } returns MEMBER }).sender).isEqualTo("Gwen")
  }

  @Test
  fun `the user's own message in a group is from You`() {
    assertThat(mapper.map(thread(group = true) { every { groupMessageSender } returns SELF }).sender).isEqualTo(string(R.string.MessageRecord_you))
  }

  @Test
  fun `a group message with no known sender names nobody`() {
    assertThat(mapper.map(thread(group = true)).sender).isNull()
  }

  @Test
  fun `a message outside of a group names nobody`() {
    assertThat(mapper.map(thread { every { groupMessageSender } returns MEMBER }).sender).isNull()
  }

  @Test
  fun `media with a thumbnail keeps its emoji for until the thumbnail has loaded`() {
    val uri = Uri.parse("content://media/1")

    listOf(EmojiStrings.PHOTO, EmojiStrings.VIDEO, EmojiStrings.GIF).forEach { emoji ->
      val snippet = mapper.map(thread(body = "$emoji Caption") { every { snippetUri } returns uri })

      assertThat(snippet.text).isEqualTo(StyledString("$emoji Caption"))
      assertThat(snippet.thumbnailText).isEqualTo(StyledString(" Caption"))
      assertThat(snippet.thumbnailUri).isEqualTo(uri)
    }
  }

  @Test
  fun `a sticker with a thumbnail drops its emoji`() {
    val uri = Uri.parse("content://media/1")
    val sticker = mockk<ThreadTable.Extra> {
      every { isViewOnce } returns false
      every { deletedBy } returns null
      every { isPoll } returns false
      every { stickerEmoji } returns "😀"
    }

    val snippet = mapper.map(
      thread(body = "😀 Sticker") {
        every { extra } returns sticker
        every { snippetUri } returns uri
      }
    )

    assertThat(snippet.text).isEqualTo(StyledString("😀 Sticker"))
    assertThat(snippet.thumbnailText).isEqualTo(StyledString(" Sticker"))
    assertThat(snippet.thumbnailUri).isEqualTo(uri)
  }

  @Test
  fun `a group message's sender is someone whose name the snippet depends on`() {
    val snippet = mapper.map(
      thread(group = true) { every { groupMessageSender } returns MEMBER }
    )

    assertThat(snippet.referencedRecipientIds).isEqualTo(setOf(MEMBER))
  }

  @Test
  fun `media without a thumbnail keeps its emoji`() {
    val snippet = mapper.map(thread(body = "${EmojiStrings.PHOTO} Caption"))

    assertThat(snippet.text).isEqualTo(StyledString("${EmojiStrings.PHOTO} Caption"))
    assertThat(snippet.thumbnailUri).isNull()
  }

  @Test
  fun `a thumbnail is not shown for text that does not start with a media emoji`() {
    val snippet = mapper.map(thread(body = "Just words") { every { snippetUri } returns Uri.parse("content://media/1") })

    assertThat(snippet.text).isEqualTo(StyledString("Just words"))
    assertThat(snippet.thumbnailUri).isNull()
  }

  @Test
  fun `message requests and hidden recipients are described instead of quoted`() {
    assertUpdate(thread { every { isMessageRequestAccepted } returns false }, string(R.string.ThreadRecord_message_request))
    assertUpdate(
      thread {
        every { isMessageRequestAccepted } returns false
        every { isRecipientHidden } returns true
      },
      string(R.string.ThreadRecord_hidden_recipient)
    )
  }

  @Test
  fun `blocked chats say so`() {
    assertUpdate(thread(blocked = true), string(R.string.ThreadRecord_blocked), Glyph.BLOCK)
    assertUpdate(thread(blocked = true, group = true), string(R.string.ThreadRecord_blocked_group), Glyph.BLOCK)
  }

  @Test
  fun `group and session updates are described`() {
    assertUpdate(thread(type = INCOMING or MessageTypes.GROUP_UPDATE_BIT, group = true), string(R.string.ThreadRecord_group_updated), Glyph.GROUP)
    assertUpdate(thread(type = INCOMING or MessageTypes.GROUP_LEAVE_BIT, group = true), string(R.string.ThreadRecord_left_the_group), Glyph.LEAVE)
    assertUpdate(thread(type = INCOMING or MessageTypes.KEY_EXCHANGE_BIT), string(R.string.ConversationListItem_key_exchange_message))
    assertUpdate(thread(type = INCOMING or MessageTypes.END_SESSION_BIT), string(R.string.ThreadRecord_secure_session_reset))
    assertUpdate(thread(type = INCOMING or MessageTypes.ENCRYPTION_REMOTE_FAILED_BIT), string(R.string.ThreadRecord_chat_session_refreshed), Glyph.REFRESH)
  }

  @Test
  fun `a change to a group is described by who did what to whom`() {
    val gwen = ACI.from(UUID.randomUUID())
    val may = ACI.from(UUID.randomUUID())
    val change = ChangeBuilder.changeBy(gwen).addMember(may).build()
    val body = Base64.encodeWithPadding(DecryptedGroupV2Context(change = change, groupState = DecryptedGroup(revision = 1)).encode())

    mockkObject(SignalStore)
    mockkObject(Recipient.Companion)
    mockkStatic(RecipientIds::class)

    try {
      every { SignalStore.account } returns mockk<AccountValues> { every { getServiceIds() } returns ServiceIds(ACI.from(UUID.randomUUID()), PNI.from(UUID.randomUUID())) }
      every { RecipientIds.from(gwen) } returns MEMBER
      every { RecipientIds.from(may) } returns ADMIN
      every { Recipient.resolved(MEMBER) } returns people.getValue(MEMBER)
      every { Recipient.resolved(ADMIN) } returns people.getValue(ADMIN)

      val snippet = mapper.map(thread(type = INCOMING or MessageTypes.GROUP_UPDATE_BIT, body = body, group = true, v2Group = true))
      val text = snippet.text.text

      assertThat(BidiUtil.stripBidiProtection(text)).isEqualTo("Gwen Stacy added May Parker.")
      assertThat(snippet.text.styles).isEqualTo(listOf(StyleRange(0, text.length, StyleRange.Style.ITALIC)))
      assertThat(snippet.glyph).isEqualTo(Glyph.PERSON_PLUS)
      assertThat(snippet.referencedRecipientIds).isEqualTo(setOf(MEMBER, ADMIN))
    } finally {
      unmockkStatic(RecipientIds::class)
      unmockkObject(Recipient.Companion)
      unmockkObject(SignalStore)
    }
  }

  @Test
  fun `a group update that cannot be read falls back to saying the group was updated`() {
    assertUpdate(
      thread(type = INCOMING or MessageTypes.GROUP_UPDATE_BIT, body = "not a group change", group = true, v2Group = true),
      string(R.string.MessageRecord_group_updated),
      Glyph.GROUP
    )
  }

  @Test
  fun `a scheduled message and a draft are described`() {
    assertUpdate(thread { every { isScheduledMessage } returns true }, string(R.string.ThreadRecord_scheduled_message), Glyph.CALENDAR)
    assertUpdate(thread(type = MessageTypes.BASE_DRAFT_TYPE, body = "half a thought"), string(R.string.ThreadRecord_draft) + " half a thought")
  }

  @Test
  fun `calls are described by kind`() {
    val calls = listOf(
      Triple(MessageTypes.OUTGOING_AUDIO_CALL_TYPE, R.string.MessageRecord_outgoing_voice_call, Glyph.PHONE),
      Triple(MessageTypes.OUTGOING_VIDEO_CALL_TYPE, R.string.MessageRecord_outgoing_video_call, Glyph.VIDEO_CAMERA),
      Triple(MessageTypes.INCOMING_AUDIO_CALL_TYPE, R.string.MessageRecord_incoming_voice_call, Glyph.PHONE),
      Triple(MessageTypes.INCOMING_VIDEO_CALL_TYPE, R.string.MessageRecord_incoming_video_call, Glyph.VIDEO_CAMERA),
      Triple(MessageTypes.MISSED_AUDIO_CALL_TYPE, R.string.MessageRecord_missed_voice_call, Glyph.PHONE),
      Triple(MessageTypes.MISSED_VIDEO_CALL_TYPE, R.string.MessageRecord_missed_video_call, Glyph.VIDEO_CAMERA)
    )

    calls.forEach { (type, description, glyph) ->
      assertUpdate(thread(type = type, body = ""), string(description), glyph)
      assertUpdate(thread(type = type, body = "Stored description"), "Stored description", glyph)
    }
  }

  @Test
  fun `someone joining Signal is named`() {
    assertUpdate(thread(type = MessageTypes.JOINED_TYPE), context.getString(R.string.ThreadRecord_s_is_on_signal, "Miles Morales"), names = setOf(THREAD_RECIPIENT))
  }

  @Test
  fun `disappearing message timer changes are described`() {
    assertUpdate(
      thread(type = INCOMING or MessageTypes.EXPIRATION_TIMER_UPDATE_BIT) { every { expiresIn } returns 0 },
      string(R.string.ThreadRecord_disappearing_messages_disabled),
      Glyph.TIMER_SLASH
    )
    assertUpdate(
      thread(type = INCOMING or MessageTypes.EXPIRATION_TIMER_UPDATE_BIT) { every { expiresIn } returns 3_600_000 },
      context.getString(R.string.ThreadRecord_disappearing_message_time_updated_to_s, ExpirationUtil.getExpirationDisplayValue(context, 3600)),
      Glyph.TIMER
    )
  }

  @Test
  fun `a safety number change names the member in a group, and nobody otherwise`() {
    val type = INCOMING or MessageTypes.KEY_EXCHANGE_IDENTITY_UPDATE_BIT

    assertUpdate(thread(type = type), string(R.string.ThreadRecord_safety_number_changed))
    assertUpdate(thread(type = type, group = true), string(R.string.ThreadRecord_safety_number_changed))
    assertUpdate(
      thread(type = type, group = true) { every { individualRecipientId } returns MEMBER },
      context.getString(R.string.ThreadRecord_your_safety_number_with_s_has_changed, "Gwen Stacy"),
      names = setOf(MEMBER)
    )
  }

  @Test
  fun `verification changes and problems are described`() {
    assertUpdate(thread(type = INCOMING or MessageTypes.KEY_EXCHANGE_IDENTITY_VERIFIED_BIT), string(R.string.ThreadRecord_you_marked_verified))
    assertUpdate(thread(type = INCOMING or MessageTypes.KEY_EXCHANGE_IDENTITY_DEFAULT_BIT), string(R.string.ThreadRecord_you_marked_unverified))
    assertUpdate(thread(type = MessageTypes.UNSUPPORTED_MESSAGE_TYPE), string(R.string.ThreadRecord_message_could_not_be_processed))
    assertUpdate(thread(type = MessageTypes.BAD_DECRYPT_TYPE), string(R.string.ThreadRecord_delivery_issue))
    assertUpdate(thread(type = MessageTypes.THREAD_MERGE_TYPE), string(R.string.ThreadRecord_message_history_has_been_merged))
  }

  @Test
  fun `profile and number changes have nothing to say`() {
    assertThat(mapper.map(thread(type = MessageTypes.PROFILE_CHANGE_TYPE))).isEqualTo(ChatListSnippet())
    assertThat(mapper.map(thread(type = MessageTypes.CHANGE_NUMBER_TYPE))).isEqualTo(ChatListSnippet())
  }

  @Test
  fun `a session switchover names the number when there is one`() {
    val number = "+15555550123"

    mockkStatic(SignalE164Util::class)

    try {
      every { SignalE164Util.prettyPrint(number) } returns "(555) 555-0123"

      assertUpdate(
        thread(type = MessageTypes.SESSION_SWITCHOVER_TYPE, e164 = number),
        context.getString(R.string.ThreadRecord_s_belongs_to_s, "(555) 555-0123", "Miles Morales")
      )
    } finally {
      unmockkStatic(SignalE164Util::class)
    }
  }

  @Test
  fun `a session switchover without a number says the safety number changed`() {
    assertUpdate(thread(type = MessageTypes.SESSION_SWITCHOVER_TYPE), string(R.string.ThreadRecord_safety_number_changed))
  }

  @Test
  fun `poll and pinned message updates keep their stored text`() {
    assertUpdate(thread(type = INCOMING or MessageTypes.SPECIAL_TYPE_POLL_TERMINATE, body = "Poll ended"), "Poll ended", Glyph.POLL)
    assertUpdate(thread(type = INCOMING or MessageTypes.SPECIAL_TYPE_PINNED_MESSAGE, body = "Gwen pinned a message"), "Gwen pinned a message", Glyph.PIN)
    assertUpdate(thread(body = "Lunch?") { every { extra } returns extra(poll = true) }, "Lunch?", Glyph.POLL)
  }

  @Test
  fun `view once media is described by kind`() {
    assertUpdate(thread { every { extra } returns extra(viewOnce = true) }, string(R.string.ThreadRecord_view_once_photo))
    assertUpdate(
      thread {
        every { extra } returns extra(viewOnce = true)
        every { contentType } returns "video/mp4"
      },
      string(R.string.ThreadRecord_view_once_video)
    )
  }

  @Test
  fun `a deleted message says who deleted it`() {
    assertUpdate(
      thread(type = OUTGOING) {
        every { isOutgoing } returns true
        every { extra } returns extra(deletedBy = SELF)
        every { individualRecipientId } returns SELF
        every { deletedByRecipientId } returns SELF
      },
      string(R.string.ThreadRecord_you_deleted_this_message)
    )
    assertUpdate(
      thread(group = true) {
        every { extra } returns extra(deletedBy = MEMBER)
        every { individualRecipientId } returns MEMBER
        every { deletedByRecipientId } returns MEMBER
      },
      context.getString(R.string.ThreadRecord_s_deleted_this_message, "Gwen Stacy"),
      names = setOf(MEMBER)
    )
    assertUpdate(
      thread(group = true) {
        every { extra } returns extra(deletedBy = ADMIN)
        every { individualRecipientId } returns MEMBER
        every { deletedByRecipientId } returns ADMIN
      },
      context.getString(R.string.ThreadRecord_admin_deleted_this_message, "May Parker"),
      names = setOf(ADMIN)
    )
  }

  private fun assertUpdate(thread: ThreadWithRecipient, text: String, glyph: Glyph? = null, names: Set<RecipientId> = emptySet()) {
    assertThat(mapper.map(thread)).isEqualTo(
      ChatListSnippet(
        text = StyledString(text, styles = listOf(StyleRange(0, text.length, StyleRange.Style.ITALIC))),
        glyph = glyph,
        referencedRecipientIds = names
      )
    )
  }

  private fun string(id: Int): String = context.getString(id)

  private fun extra(viewOnce: Boolean = false, poll: Boolean = false, deletedBy: RecipientId? = null): ThreadTable.Extra {
    return mockk {
      every { isViewOnce } returns viewOnce
      every { isPoll } returns poll
      every { this@mockk.deletedBy } returns deletedBy?.serialize()
      every { stickerEmoji } returns null
    }
  }

  private fun thread(
    type: Long = INCOMING,
    body: String = "On my way.",
    group: Boolean = false,
    v2Group: Boolean = false,
    blocked: Boolean = false,
    e164: String? = null,
    stub: ThreadWithRecipient.() -> Unit = {}
  ): ThreadWithRecipient {
    val threadRecipient = person(THREAD_RECIPIENT, name = "Miles Morales", shortName = "Miles", group = group, v2Group = v2Group, blocked = blocked, e164 = e164)

    return mockk {
      every { recipient } returns threadRecipient
      every { this@mockk.type } returns type
      every { this@mockk.body } returns body
      every { date } returns 1234L
      every { bodyRanges } returns null
      every { messageExtras } returns null
      every { extra } returns null
      every { snippetUri } returns null
      every { contentType } returns null
      every { expiresIn } returns 0
      every { isMessageRequestAccepted } returns true
      every { isRecipientHidden } returns false
      every { isScheduledMessage } returns false
      every { isOutgoing } returns false
      every { individualRecipientId } returns RecipientId.UNKNOWN
      every { deletedByRecipientId } returns RecipientId.UNKNOWN
      every { groupMessageSender } returns RecipientId.UNKNOWN
      stub()
    }
  }

  private fun person(
    id: RecipientId,
    name: String,
    shortName: String,
    self: Boolean = false,
    group: Boolean = false,
    v2Group: Boolean = false,
    blocked: Boolean = false,
    e164: String? = null
  ): Recipient {
    return mockk {
      every { this@mockk.id } returns id
      every { getDisplayName(any()) } returns name
      every { getShortDisplayName(any()) } returns shortName
      every { isSelf } returns self
      every { isGroup } returns group
      every { isPushV2Group } returns v2Group
      every { isBlocked } returns blocked
      every { this@mockk.e164 } returns Optional.ofNullable(e164)
      every { requireE164() } returns e164.orEmpty()
    }
  }
}
