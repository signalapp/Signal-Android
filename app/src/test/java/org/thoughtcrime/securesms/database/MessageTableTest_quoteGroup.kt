/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import android.app.Application
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.database.model.Quote
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.mms.QuoteMissingState
import org.thoughtcrime.securesms.mms.QuoteModel
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.RecipientTestRule

@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class MessageTableTest_quoteGroup {

  @get:Rule
  val recipients = RecipientTestRule()

  private lateinit var senderId: RecipientId
  private lateinit var groupRecipientId: RecipientId
  private var threadId: Long = 0

  @Before
  fun setUp() {
    senderId = recipients.createRecipient("Sender Name")
    groupRecipientId = recipients.createGroup(senderId).recipientId
    threadId = SignalDatabase.threads.getOrCreateThreadIdFor(senderId, false, ThreadTable.DistributionTypes.DEFAULT)
  }

  @Test
  fun incomingQuoteWithoutGroupHasNoGroup() {
    val quote = readQuote(insertIncoming(quote()))

    assertThat(quote.groupRecipientId).isNull()
    assertThat(quote.isOriginalMissing).isFalse()
    assertThat(quote.isGroupMissing).isFalse()
  }

  @Test
  fun incomingQuoteKeepsGroup() {
    val quote = readQuote(insertIncoming(quote(groupRecipientId = groupRecipientId)))

    assertThat(quote.groupRecipientId).isEqualTo(groupRecipientId)
    assertThat(quote.isOriginalMissing).isFalse()
    assertThat(quote.isGroupMissing).isFalse()
  }

  @Test
  fun incomingQuoteKeepsGroupWhenOriginalIsMissing() {
    val quote = readQuote(insertIncoming(quote(missingState = QuoteMissingState.Original, groupRecipientId = groupRecipientId)))

    assertThat(quote.groupRecipientId).isEqualTo(groupRecipientId)
    assertThat(quote.isOriginalMissing).isTrue()
    assertThat(quote.isGroupMissing).isFalse()
  }

  @Test
  fun incomingQuoteWithMissingGroupIsAlsoMissingOriginal() {
    val quote = readQuote(insertIncoming(quote(missingState = QuoteMissingState.OriginalAndGroup)))

    assertThat(quote.groupRecipientId).isNull()
    assertThat(quote.isOriginalMissing).isTrue()
    assertThat(quote.isGroupMissing).isTrue()
  }

  @Test
  fun outgoingQuoteKeepsGroup() {
    val messageId = insertOutgoing(quote(groupRecipientId = groupRecipientId))

    assertThat(readQuote(messageId).groupRecipientId).isEqualTo(groupRecipientId)
  }

  @Test
  fun outgoingMessageIsReadBackWithGroup() {
    val messageId = insertOutgoing(quote(groupRecipientId = groupRecipientId))

    val quote = SignalDatabase.messages.getOutgoingMessage(messageId).outgoingQuote

    assertThat(quote).isNotNull()
    assertThat(quote!!.groupRecipientId).isEqualTo(groupRecipientId)
    assertThat(quote.isGroupMissing).isFalse()
  }

  @Test
  fun outgoingMessageIsReadBackWithMissingGroup() {
    val messageId = insertOutgoing(quote(missingState = QuoteMissingState.OriginalAndGroup))

    val quote = SignalDatabase.messages.getOutgoingMessage(messageId).outgoingQuote

    assertThat(quote).isNotNull()
    assertThat(quote!!.groupRecipientId).isNull()
    assertThat(quote.isOriginalMissing).isTrue()
    assertThat(quote.isGroupMissing).isTrue()
  }

  @Test
  fun incomingEditKeepsGroup() {
    insertIncoming(quote(groupRecipientId = groupRecipientId), sentTimeMillis = 2000)

    val quote = readQuote(insertIncomingEdit(originalSentTimestamp = 2000, editSentTimeMillis = 2001, quote = quote()))

    assertThat(quote.groupRecipientId).isEqualTo(groupRecipientId)
  }

  @Test
  fun incomingEditKeepsMissingGroup() {
    insertIncoming(quote(missingState = QuoteMissingState.OriginalAndGroup), sentTimeMillis = 2000)

    val quote = readQuote(insertIncomingEdit(originalSentTimestamp = 2000, editSentTimeMillis = 2001, quote = quote(missingState = QuoteMissingState.Original)))

    assertThat(quote.isOriginalMissing).isTrue()
    assertThat(quote.isGroupMissing).isTrue()
  }

  private fun quote(missingState: QuoteMissingState = QuoteMissingState.None, groupRecipientId: RecipientId? = null): QuoteModel {
    return QuoteModel(
      id = 1000,
      author = recipients.self,
      text = "quoted text",
      missingState = missingState,
      attachment = null,
      mentions = null,
      type = QuoteModel.Type.NORMAL,
      bodyRanges = null,
      groupRecipientId = groupRecipientId
    )
  }

  private fun insertIncoming(quote: QuoteModel, sentTimeMillis: Long = 2000): Long {
    return SignalDatabase.messages.insertMessageInbox(incomingMessage(sentTimeMillis, quote), threadId).get().messageId
  }

  private fun insertIncomingEdit(originalSentTimestamp: Long, editSentTimeMillis: Long, quote: QuoteModel): Long {
    val targetMessage = SignalDatabase.messages.getMessageFor(originalSentTimestamp, senderId) as MmsMessageRecord
    return SignalDatabase.messages.insertEditMessageInbox(incomingMessage(editSentTimeMillis, quote), targetMessage).get().messageId
  }

  private fun incomingMessage(sentTimeMillis: Long, quote: QuoteModel): IncomingMessage {
    return IncomingMessage(
      type = MessageType.NORMAL,
      from = senderId,
      sentTimeMillis = sentTimeMillis,
      serverTimeMillis = sentTimeMillis,
      receivedTimeMillis = System.currentTimeMillis(),
      body = "reply",
      quote = quote
    )
  }

  private fun insertOutgoing(quote: QuoteModel): Long {
    val message = OutgoingMessage(
      recipient = Recipient.resolved(senderId),
      body = "reply",
      timestamp = 3000,
      quote = quote,
      isSecure = true
    )
    return recipients.insertOutgoingMessage(message, threadId)
  }

  private fun readQuote(messageId: Long): Quote {
    return (SignalDatabase.messages.getMessageRecord(messageId) as MmsMessageRecord).quote!!
  }
}
