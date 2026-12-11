/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import android.app.Application
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.database.model.MessageId
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.mms.QuoteMissingState
import org.thoughtcrime.securesms.mms.QuoteModel
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.GroupTestingUtils
import org.thoughtcrime.securesms.testutil.RecipientTestRule

@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class MessageTableTest_quotedByPrivateReply {

  companion object {
    private const val GROUP_MESSAGE_TIMESTAMP = 1000L
    private const val PRIVATE_REPLY_TIMESTAMP = 2000L
  }

  @get:Rule
  val recipients = RecipientTestRule()

  private lateinit var alice: RecipientId
  private lateinit var group: GroupTestingUtils.TestGroupInfo
  private lateinit var groupMessage: MessageRecord
  private var aliceThreadId: Long = 0
  private var groupThreadId: Long = 0

  @Before
  fun setUp() {
    alice = recipients.createRecipient("Alice Android")
    group = recipients.createGroup(alice)
    aliceThreadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(alice))
    groupThreadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(group.recipientId))

    val groupMessageId = recipients.insertOutgoingMessage(
      OutgoingMessage(recipient = Recipient.resolved(group.recipientId), body = "group message", timestamp = GROUP_MESSAGE_TIMESTAMP, isSecure = true),
      groupThreadId
    )
    groupMessage = SignalDatabase.messages.getMessageRecord(groupMessageId)
  }

  @Test
  fun privateReplyMarksTheGroupMessageAsQuoted() {
    insertPrivateReply()

    assertThat(SignalDatabase.messages.isQuoted(listOf(groupMessage))).isEqualTo(setOf(groupMessage.id))
    assertThat(SignalDatabase.messages.isQuoted(groupMessage)).isTrue()
  }

  @Test
  fun groupReplyMarksTheGroupMessageAsQuoted() {
    insertGroupReply()

    assertThat(SignalDatabase.messages.isQuoted(listOf(groupMessage))).isEqualTo(setOf(groupMessage.id))
    assertThat(SignalDatabase.messages.isQuoted(groupMessage)).isTrue()
  }

  @Test
  fun privateReplyIsListedAsAReplyToTheGroupMessage() {
    val privateReplyId = insertPrivateReply()

    assertThat(SignalDatabase.messages.getAllMessagesThatQuote(MessageId(groupMessage.id)).map { it.id }).containsExactly(privateReplyId)
  }

  @Test
  fun privateReplyNamingAnotherGroupDoesNotMarkTheGroupMessageAsQuoted() {
    val otherGroup = recipients.createGroup(alice)
    insertPrivateReply(groupRecipientId = otherGroup.recipientId)

    assertThat(SignalDatabase.messages.isQuoted(listOf(groupMessage))).isEmpty()
    assertThat(SignalDatabase.messages.isQuoted(groupMessage)).isFalse()
    assertThat(SignalDatabase.messages.getAllMessagesThatQuote(MessageId(groupMessage.id))).isEmpty()
  }

  @Test
  fun messagesQuotingAPrivateReplyAreNotListedAsRepliesToTheGroupMessage() {
    val privateReplyId = insertPrivateReply()
    insertReplyToPrivateReply()

    assertThat(SignalDatabase.messages.getAllMessagesThatQuote(MessageId(groupMessage.id)).map { it.id }).containsExactly(privateReplyId)
  }

  @Test
  fun privateReplyIsTheRootOfItsOwnQuoteChain() {
    val privateReplyId = insertPrivateReply()

    assertThat(SignalDatabase.messages.getRootOfQuoteChain(MessageId(privateReplyId))).isEqualTo(MessageId(privateReplyId))
  }

  @Test
  fun groupAndPrivateRepliesAreBothListedNewestFirst() {
    val privateReplyId = insertPrivateReply()
    val groupReplyId = insertGroupReply()

    assertThat(SignalDatabase.messages.getAllMessagesThatQuote(MessageId(groupMessage.id)).map { it.id }).containsExactly(groupReplyId, privateReplyId)
  }

  private fun insertPrivateReply(groupRecipientId: RecipientId = group.recipientId): Long {
    return MessageTestHelper.insertIncoming(
      from = alice,
      sentTimeMillis = PRIVATE_REPLY_TIMESTAMP,
      body = "private reply",
      quote = quote(groupRecipientId = groupRecipientId),
      threadId = aliceThreadId
    )
  }

  private fun insertReplyToPrivateReply(): Long {
    return MessageTestHelper.insertIncoming(
      from = alice,
      sentTimeMillis = 4000,
      body = "reply to the private reply",
      quote = QuoteModel(
        id = PRIVATE_REPLY_TIMESTAMP,
        author = alice,
        text = "private reply",
        missingState = QuoteMissingState.None,
        attachment = null,
        mentions = null,
        type = QuoteModel.Type.NORMAL,
        bodyRanges = null,
        groupRecipientId = null
      ),
      threadId = aliceThreadId
    )
  }

  private fun insertGroupReply(): Long {
    return MessageTestHelper.insertIncoming(
      from = alice,
      sentTimeMillis = 3000,
      body = "group reply",
      groupId = group.groupId,
      quote = quote(groupRecipientId = null),
      threadId = groupThreadId
    )
  }

  private fun quote(groupRecipientId: RecipientId?): QuoteModel {
    return QuoteModel(
      id = GROUP_MESSAGE_TIMESTAMP,
      author = recipients.self,
      text = "group message",
      missingState = QuoteMissingState.None,
      attachment = null,
      mentions = null,
      type = QuoteModel.Type.NORMAL,
      bodyRanges = null,
      groupRecipientId = groupRecipientId
    )
  }
}
