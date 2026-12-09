/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import android.content.Context
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import io.mockk.every
import io.mockk.mockk
import org.junit.Test
import org.signal.core.models.badges.Badge
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.chatlist.ChatListRow.DeliveryStatus
import org.thoughtcrime.securesms.chatlist.ChatListTestData.snippet
import org.thoughtcrime.securesms.conversationlist.model.Conversation
import org.thoughtcrime.securesms.conversationlist.model.ConversationReader
import org.thoughtcrime.securesms.database.MessageTypes
import org.thoughtcrime.securesms.database.ThreadTable
import org.thoughtcrime.securesms.database.model.ThreadWithRecipient
import org.thoughtcrime.securesms.recipients.Recipient

class ChatListRowMapperTest {

  companion object {
    private const val INCOMING = MessageTypes.BASE_INBOX_TYPE or MessageTypes.SECURE_MESSAGE_BIT or MessageTypes.PUSH_MESSAGE_BIT
    private const val OUTGOING = MessageTypes.BASE_SENT_TYPE or MessageTypes.SECURE_MESSAGE_BIT or MessageTypes.PUSH_MESSAGE_BIT
  }

  private val context = mockk<Context>()
  private val badge = mockk<Badge>()
  private val snippetMapper = mockk<ChatListSnippetMapper> {
    every { map(any()) } returns snippet("On my way.")
  }

  private val recipient = mockk<Recipient> {
    every { id } returns RecipientId.from(12)
    every { getDisplayName(context) } returns "Miles Morales"
    every { isSelf } returns false
    every { isPushGroup } returns false
    every { isPushV2Group } returns false
    every { isIndividual } returns true
    every { isActiveGroup } returns false
    every { isMuted } returns false
    every { showVerified } returns false
    every { isBlocked } returns false
    every { featuredBadge } returns null
  }

  private val mapper = ChatListRowMapper(context = context, showPins = true, snippetMapper = snippetMapper)

  @Test
  fun `a thread carries what the row displays and what opening it needs`() {
    val record = record {
      every { isRead } returns false
      every { unreadCount } returns 2
    }

    assertThat(mapper.map(Conversation(record))).isEqualTo(
      ChatListRow.Thread(
        threadId = 4,
        recipientId = RecipientId.from(12),
        title = "Miles Morales",
        isSelf = false,
        isPushGroup = false,
        isIndividual = true,
        snippet = snippet("On my way."),
        date = 1234L,
        isRead = false,
        unreadCount = 2,
        distributionType = 2,
        showUnreadCount = true
      )
    )
  }

  @Test
  fun `a read thread shows nothing unread, whatever its counts say`() {
    val row = thread {
      every { isRead } returns true
      every { unreadCount } returns 3
      every { unreadSelfMentionsCount } returns 1
    }

    assertThat(row.showUnreadCount).isFalse()
    assertThat(row.showUnreadMention).isFalse()
  }

  @Test
  fun `a thread marked unread by hand shows the unread marker without a count`() {
    val row = thread {
      every { isRead } returns false
      every { unreadCount } returns 0
    }

    assertThat(row.showUnreadCount).isTrue()
    assertThat(row.unreadCount).isEqualTo(0)
  }

  @Test
  fun `a single unread message that mentions the user shows only the mention`() {
    val row = thread {
      every { isRead } returns false
      every { unreadCount } returns 1
      every { unreadSelfMentionsCount } returns 1
    }

    assertThat(row.showUnreadMention).isTrue()
    assertThat(row.showUnreadCount).isFalse()
  }

  @Test
  fun `an unread mention among other unread messages shows both`() {
    val row = thread {
      every { isRead } returns false
      every { unreadCount } returns 5
      every { unreadSelfMentionsCount } returns 1
    }

    assertThat(row.showUnreadMention).isTrue()
    assertThat(row.showUnreadCount).isTrue()
  }

  @Test
  fun `an incoming message has no delivery status`() {
    assertThat(thread { every { isOutgoing } returns false }.deliveryStatus).isEqualTo(DeliveryStatus.NONE)
  }

  @Test
  fun `an outgoing message reports how far it has got`() {
    assertThat(outgoing { every { isPending } returns true }.deliveryStatus).isEqualTo(DeliveryStatus.PENDING)
    assertThat(outgoing { }.deliveryStatus).isEqualTo(DeliveryStatus.SENT)
    assertThat(outgoing { every { isDelivered } returns true }.deliveryStatus).isEqualTo(DeliveryStatus.DELIVERED)
    assertThat(
      outgoing {
        every { isDelivered } returns true
        every { hasReadReceipt() } returns true
      }.deliveryStatus
    ).isEqualTo(DeliveryStatus.READ)
  }

  @Test
  fun `a failed outgoing message shows the alert instead of a status`() {
    val row = outgoing { every { isFailed } returns true }

    assertThat(row.hasFailedAlert).isTrue()
    assertThat(row.deliveryStatus).isEqualTo(DeliveryStatus.NONE)
  }

  @Test
  fun `a message that could not be decrypted shows the alert`() {
    val row = thread { every { type } returns MessageTypes.BAD_DECRYPT_TYPE }

    assertThat(row.hasFailedAlert).isTrue()
    assertThat(row.deliveryStatus).isEqualTo(DeliveryStatus.NONE)
  }

  @Test
  fun `outgoing calls, scheduled messages, verification changes and blocked chats have no status or alert`() {
    val rows = listOf(
      outgoing { every { isOutgoingAudioCall } returns true },
      outgoing { every { isOutgoingVideoCall } returns true },
      outgoing { every { isScheduledMessage } returns true },
      outgoing { every { isVerificationStatusChange } returns true },
      outgoing {
        every { isFailed } returns true
        every { this@ChatListRowMapperTest.recipient.isBlocked } returns true
      }
    )

    rows.forEach { row ->
      assertThat(row.deliveryStatus).isEqualTo(DeliveryStatus.NONE)
      assertThat(row.hasFailedAlert).isFalse()
    }
  }

  @Test
  fun `a deleted outgoing message only has a status while it is still sending`() {
    val deleted = mockk<ThreadTable.Extra> { every { deletedBy } returns "12" }

    assertThat(outgoing { every { extra } returns deleted }.deliveryStatus).isEqualTo(DeliveryStatus.NONE)
    assertThat(
      outgoing {
        every { extra } returns deleted
        every { isPending } returns true
      }.deliveryStatus
    ).isEqualTo(DeliveryStatus.PENDING)
  }

  @Test
  fun `muted, verified and archived come from the recipient and the thread`() {
    every { recipient.isMuted } returns true
    every { recipient.showVerified } returns true

    val row = thread { every { isArchived } returns true }

    assertThat(row.isMuted).isTrue()
    assertThat(row.isVerified).isTrue()
    assertThat(row.isArchived).isTrue()
  }

  @Test
  fun `a pinned thread is marked only when pins are shown on rows`() {
    val pinned = record { every { isPinned } returns true }

    assertThat((mapper.map(Conversation(pinned)) as ChatListRow.Thread).showPin).isTrue()
    assertThat((ChatListRowMapper(context, showPins = false, snippetMapper = snippetMapper).map(Conversation(pinned)) as ChatListRow.Thread).showPin).isFalse()
  }

  @Test
  fun `a group chat is marked as one`() {
    every { recipient.isPushGroup } returns true
    every { recipient.isPushV2Group } returns true
    every { recipient.isIndividual } returns false
    every { recipient.isActiveGroup } returns true

    val row = thread { }

    assertThat(row.isPushGroup).isTrue()
    assertThat(row.isPushV2Group).isTrue()
    assertThat(row.isIndividual).isFalse()
    assertThat(row.isActiveGroup).isTrue()
  }

  @Test
  fun `a pinned thread is known to be pinned even when pins are not shown on rows`() {
    val pinned = record { every { isPinned } returns true }

    assertThat((ChatListRowMapper(context, showPins = false, snippetMapper = snippetMapper).map(Conversation(pinned)) as ChatListRow.Thread).isPinned).isTrue()
  }

  @Test
  fun `the recipient's featured badge is shown, except on the chat with yourself`() {
    every { recipient.featuredBadge } returns badge
    assertThat(thread { }.badge).isEqualTo(badge)

    every { recipient.isSelf } returns true
    assertThat(thread { }.badge).isNull()
  }

  @Test
  fun `headers, footers and empty states map to their own rows`() {
    val expected = mapOf(
      synthetic(Conversation.Type.PINNED_HEADER) to ChatListRow.PinnedHeader,
      synthetic(Conversation.Type.UNPINNED_HEADER) to ChatListRow.ChatsHeader,
      synthetic(Conversation.Type.ARCHIVED_FOOTER, count = 6) to ChatListRow.ArchivedFooter(archivedCount = 6),
      synthetic(Conversation.Type.CONVERSATION_FILTER_FOOTER, showTip = true) to ChatListRow.ClearFilterFooter(showTip = true),
      synthetic(Conversation.Type.CONVERSATION_FILTER_FOOTER) to ChatListRow.ClearFilterFooter(showTip = false),
      synthetic(Conversation.Type.CONVERSATION_FILTER_EMPTY, showTip = true) to ChatListRow.FilterEmpty(showTip = true),
      synthetic(Conversation.Type.CHAT_FOLDER_EMPTY) to ChatListRow.FolderEmpty,
      synthetic(Conversation.Type.ARCHIVED_EMPTY) to ChatListRow.ArchivedEmpty,
      synthetic(Conversation.Type.EMPTY) to ChatListRow.Empty
    )

    expected.forEach { (conversation, row) ->
      assertThat(mapper.map(conversation)).isEqualTo(row)
    }
  }

  @Test
  fun `rows that are not threads keep the key the data source gave them`() {
    Conversation.Type.entries.filter { it != Conversation.Type.THREAD }.forEach { type ->
      val conversation = synthetic(type)

      assertThat(mapper.map(conversation).key).isEqualTo(conversation.threadRecord.threadId)
    }
  }

  private fun thread(stub: ThreadWithRecipient.() -> Unit): ChatListRow.Thread {
    return mapper.map(Conversation(record(stub))) as ChatListRow.Thread
  }

  private fun outgoing(stub: ThreadWithRecipient.() -> Unit): ChatListRow.Thread {
    return thread {
      every { isOutgoing } returns true
      every { type } returns OUTGOING
      stub()
    }
  }

  private fun record(stub: ThreadWithRecipient.() -> Unit): ThreadWithRecipient {
    return mockk {
      every { threadId } returns 4
      every { recipient } returns this@ChatListRowMapperTest.recipient
      every { body } returns "On my way."
      every { date } returns 1234L
      every { type } returns INCOMING
      every { isRead } returns true
      every { unreadCount } returns 0
      every { unreadSelfMentionsCount } returns 0
      every { distributionType } returns 2
      every { isOutgoing } returns false
      every { isOutgoingAudioCall } returns false
      every { isOutgoingVideoCall } returns false
      every { isVerificationStatusChange } returns false
      every { isScheduledMessage } returns false
      every { isFailed } returns false
      every { isPending } returns false
      every { isDelivered } returns false
      every { hasReadReceipt() } returns false
      every { extra } returns null
      every { isPinned } returns false
      every { isArchived } returns false
      stub()
    }
  }

  private fun synthetic(type: Conversation.Type, count: Int = 0, showTip: Boolean = false): Conversation {
    val record = mockk<ThreadWithRecipient> {
      every { threadId } returns -(100L + type.ordinal)
      every { body } returns type.toString()
      every { unreadCount } returns count
      every { this@mockk.type } returns if (showTip) ConversationReader.TYPE_SHOW_TIP else ConversationReader.TYPE_NONE
    }

    return Conversation(record)
  }
}
