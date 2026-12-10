/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.mms.QuoteModel
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.whispersystems.signalservice.internal.push.DataMessage

@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class DataMessageProcessorTest_quotes {

  companion object {
    private const val TARGET_TIMESTAMP = 1000L
    private const val TARGET_BODY = "message in the database"
    private const val PROTO_TEXT = "text from the proto"
  }

  @get:Rule
  val recipients = RecipientTestRule()

  private lateinit var alice: RecipientId
  private lateinit var bob: RecipientId
  private lateinit var group: RecipientTestRule.TestGroupInfo
  private lateinit var otherGroup: RecipientTestRule.TestGroupInfo

  @Before
  fun setUp() {
    alice = recipients.createRecipient("Alice Android")
    bob = recipients.createRecipient("Bob Android")
    group = recipients.createGroup(alice, bob)
    otherGroup = recipients.createGroup(alice, bob)

    SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(alice))
  }

  @Test
  fun `quote without a group that targets the same chat is found`() {
    insertIncoming(from = alice, threadRecipientId = alice)

    val quote = incomingQuote(author = alice, groupId = null)

    assertFound(quote, groupRecipientId = null)
  }

  @Test
  fun `quote without a group that targets another chat is original missing`() {
    insertOutgoing(threadRecipientId = group.recipientId)

    val quote = incomingQuote(author = recipients.self, groupId = null)

    assertOriginalMissing(quote, groupRecipientId = null)
  }

  @Test
  fun `quote of my group message is found and keeps the group`() {
    insertOutgoing(threadRecipientId = group.recipientId)

    val quote = incomingQuote(author = recipients.self, groupId = group.groupId.toProto())

    assertFound(quote, groupRecipientId = group.recipientId)
  }

  @Test
  fun `quote from a group I am no longer in is found`() {
    insertOutgoing(threadRecipientId = group.recipientId)
    leaveGroup(group)

    val quote = incomingQuote(author = recipients.self, groupId = group.groupId.toProto())

    assertFound(quote, groupRecipientId = group.recipientId)
  }

  @Test
  fun `quote from a sender who is not in the group is found`() {
    val groupWithoutAlice = recipients.createGroup(bob)
    insertOutgoing(threadRecipientId = groupWithoutAlice.recipientId)

    val quote = incomingQuote(author = recipients.self, groupId = groupWithoutAlice.groupId.toProto())

    assertFound(quote, groupRecipientId = groupWithoutAlice.recipientId)
  }

  @Test
  fun `quote with an unknown group is group missing`() {
    insertOutgoing(threadRecipientId = group.recipientId)

    val quote = incomingQuote(author = recipients.self, groupId = ByteArray(32) { 7 }.toByteString())

    assertGroupMissing(quote)
  }

  @Test
  fun `quote with malformed group bytes is group missing`() {
    insertOutgoing(threadRecipientId = group.recipientId)

    val quote = incomingQuote(author = recipients.self, groupId = ByteArray(5) { 7 }.toByteString())

    assertGroupMissing(quote)
  }

  @Test
  fun `quote with a known group and no matching message is original missing and keeps the group`() {
    val quote = incomingQuote(author = recipients.self, groupId = group.groupId.toProto())

    assertOriginalMissing(quote, groupRecipientId = group.recipientId)
  }

  @Test
  fun `quote whose target is in a different chat than the named group is original missing`() {
    insertOutgoing(threadRecipientId = otherGroup.recipientId)

    val quote = incomingQuote(author = recipients.self, groupId = group.groupId.toProto())

    assertOriginalMissing(quote, groupRecipientId = group.recipientId)
  }

  @Test
  fun `quote whose target is in this chat is original missing when a group is named`() {
    insertOutgoing(threadRecipientId = alice)

    val quote = incomingQuote(author = recipients.self, groupId = group.groupId.toProto())

    assertOriginalMissing(quote, groupRecipientId = group.recipientId)
  }

  @Test
  fun `incoming quote of someone else's group message is dropped`() {
    insertIncoming(from = bob, threadRecipientId = group.recipientId, groupId = group.groupId)

    val quote = incomingQuote(author = bob, groupId = group.groupId.toProto())

    assertThat(quote).isNull()
  }

  @Test
  fun `incoming quote of the sender's own group message is dropped`() {
    insertIncoming(from = alice, threadRecipientId = group.recipientId, groupId = group.groupId)

    val quote = incomingQuote(author = alice, groupId = group.groupId.toProto())

    assertThat(quote).isNull()
  }

  @Test
  fun `incoming quote of someone else with no matching message is dropped`() {
    val quote = incomingQuote(author = bob, groupId = group.groupId.toProto())

    assertThat(quote).isNull()
  }

  @Test
  fun `incoming quote of someone else with an unknown group is dropped`() {
    val quote = incomingQuote(author = bob, groupId = ByteArray(32) { 7 }.toByteString())

    assertThat(quote).isNull()
  }

  @Test
  fun `quote with a group sent to a group chat is dropped`() {
    insertOutgoing(threadRecipientId = group.recipientId)

    val quote = getValidatedQuote(author = recipients.self, groupId = group.groupId.toProto(), sender = alice, threadRecipientId = otherGroup.recipientId)

    assertThat(quote).isNull()
  }

  @Test
  fun `quote with an unknown group sent to a group chat is dropped`() {
    val quote = getValidatedQuote(author = recipients.self, groupId = ByteArray(32) { 7 }.toByteString(), sender = alice, threadRecipientId = otherGroup.recipientId)

    assertThat(quote).isNull()
  }

  @Test
  fun `sent transcript quoting the other person's group message is found`() {
    insertIncoming(from = alice, threadRecipientId = group.recipientId, groupId = group.groupId)

    val quote = getValidatedQuote(author = alice, groupId = group.groupId.toProto(), sender = recipients.self, threadRecipientId = alice)

    assertFound(quote, groupRecipientId = group.recipientId)
  }

  @Test
  fun `sent transcript quoting my own group message is dropped`() {
    insertOutgoing(threadRecipientId = group.recipientId)

    val quote = getValidatedQuote(author = recipients.self, groupId = group.groupId.toProto(), sender = recipients.self, threadRecipientId = alice)

    assertThat(quote).isNull()
  }

  @Test
  fun `sent transcript quoting a third person's group message is dropped`() {
    insertIncoming(from = bob, threadRecipientId = group.recipientId, groupId = group.groupId)

    val quote = getValidatedQuote(author = bob, groupId = group.groupId.toProto(), sender = recipients.self, threadRecipientId = alice)

    assertThat(quote).isNull()
  }

  @Test
  fun `sent transcript to Note to Self quoting my own group message is dropped`() {
    insertOutgoing(threadRecipientId = group.recipientId)

    val quote = getValidatedQuote(author = recipients.self, groupId = group.groupId.toProto(), sender = recipients.self, threadRecipientId = recipients.self)

    assertThat(quote).isNull()
  }

  @Test
  fun `quote with no matching message and an attachment without a content type is original missing`() {
    val quote = getValidatedQuote(
      author = alice,
      groupId = null,
      sender = alice,
      threadRecipientId = alice,
      attachments = listOf(DataMessage.Quote.QuotedAttachment(fileName = "file"))
    )

    assertOriginalMissing(quote, groupRecipientId = null)
    assertThat(quote!!.attachment).isNotNull()
    assertThat(quote.attachment!!.quote).isTrue()
    assertThat(quote.attachment!!.quoteTargetContentType).isNull()
  }

  private fun assertFound(quote: QuoteModel?, groupRecipientId: RecipientId?) {
    assertThat(quote).isNotNull()
    assertThat(quote!!.text).isEqualTo(TARGET_BODY)
    assertThat(quote.isOriginalMissing).isFalse()
    assertThat(quote.isGroupMissing).isFalse()
    assertThat(quote.groupRecipientId).isEqualTo(groupRecipientId)
  }

  private fun assertOriginalMissing(quote: QuoteModel?, groupRecipientId: RecipientId?) {
    assertThat(quote).isNotNull()
    assertThat(quote!!.text).isEqualTo(PROTO_TEXT)
    assertThat(quote.isOriginalMissing).isTrue()
    assertThat(quote.isGroupMissing).isFalse()
    assertThat(quote.groupRecipientId).isEqualTo(groupRecipientId)
  }

  private fun assertGroupMissing(quote: QuoteModel?) {
    assertThat(quote).isNotNull()
    assertThat(quote!!.text).isEqualTo(PROTO_TEXT)
    assertThat(quote.isOriginalMissing).isTrue()
    assertThat(quote.isGroupMissing).isTrue()
    assertThat(quote.groupRecipientId).isNull()
  }

  private fun incomingQuote(author: RecipientId, groupId: ByteString?): QuoteModel? {
    return getValidatedQuote(author = author, groupId = groupId, sender = alice, threadRecipientId = alice)
  }

  private fun getValidatedQuote(
    author: RecipientId,
    groupId: ByteString?,
    sender: RecipientId,
    threadRecipientId: RecipientId,
    attachments: List<DataMessage.Quote.QuotedAttachment> = emptyList()
  ): QuoteModel? {
    val message = DataMessage(
      quote = DataMessage.Quote(
        id = TARGET_TIMESTAMP,
        authorAci = Recipient.resolved(author).requireAci().toString(),
        text = PROTO_TEXT,
        groupId = groupId,
        attachments = attachments
      )
    )

    return DataMessageProcessor.getValidatedQuote(
      context = ApplicationProvider.getApplicationContext(),
      timestamp = 5000,
      message = message,
      senderRecipient = Recipient.resolved(sender),
      threadRecipient = Recipient.resolved(threadRecipientId)
    )
  }

  private fun insertIncoming(from: RecipientId, threadRecipientId: RecipientId, groupId: GroupId.V2? = null) {
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(threadRecipientId))
    val message = IncomingMessage(
      type = MessageType.NORMAL,
      from = from,
      sentTimeMillis = TARGET_TIMESTAMP,
      serverTimeMillis = TARGET_TIMESTAMP,
      receivedTimeMillis = TARGET_TIMESTAMP,
      groupId = groupId,
      body = TARGET_BODY
    )
    SignalDatabase.messages.insertMessageInbox(message, threadId).get()
  }

  private fun insertOutgoing(threadRecipientId: RecipientId) {
    val threadRecipient = Recipient.resolved(threadRecipientId)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(threadRecipient)
    val message = OutgoingMessage(
      recipient = threadRecipient,
      body = TARGET_BODY,
      timestamp = TARGET_TIMESTAMP,
      isSecure = true
    )
    recipients.insertOutgoingMessage(message, threadId)
  }

  private fun leaveGroup(group: RecipientTestRule.TestGroupInfo) {
    SignalDatabase.groups.setMember(group.groupId, false)
    Recipient.live(group.recipientId).refresh()
    assertThat(SignalDatabase.groups.isMember(group.groupId)).isFalse()
  }

  private fun GroupId.V2.toProto(): ByteString {
    return decodedId.toByteString()
  }
}
