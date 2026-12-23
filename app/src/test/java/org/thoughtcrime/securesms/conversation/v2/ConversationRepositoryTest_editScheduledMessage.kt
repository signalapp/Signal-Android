/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.MessageId
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.sms.MessageSender
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import java.util.concurrent.TimeUnit

/**
 * Verifies that editing a scheduled message replaces it while it is unsent, and becomes a regular edit once it has been sent.
 */
@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class ConversationRepositoryTest_editScheduledMessage {

  @get:Rule
  val recipients = RecipientTestRule()

  private val sentMessage = slot<OutgoingMessage>()

  private lateinit var repository: ConversationRepository
  private lateinit var recipientId: RecipientId
  private var threadId: Long = 0

  @Before
  fun setUp() {
    mockkStatic(MessageSender::class)

    recipientId = recipients.createRecipient("Recipient Name")
    threadId = recipients.threadFor(recipientId)
    repository = ConversationRepository(ApplicationProvider.getApplicationContext(), isInBubble = false)
  }

  @After
  fun tearDown() {
    unmockkStatic(MessageSender::class)
  }

  @Test
  fun unsentScheduledMessageIsReplacedAtTheSameTime() {
    mockSend(insertSucceeds = true)
    val originalId = insertMessage(scheduledDate = SCHEDULED_DATE)

    edit(originalId).assertComplete()

    assertThat(sentMessage.captured.body).isEqualTo("edited")
    assertThat(sentMessage.captured.scheduledDate).isEqualTo(SCHEDULED_DATE)
    assertThat(sentMessage.captured.messageToEdit).isEqualTo(0L)
    assertThat(SignalDatabase.messages.getMessageRecordOrNull(originalId)).isNull()
  }

  @Test
  fun scheduledMessageThatWasSentWhileEditingBecomesARegularEdit() {
    mockSend(insertSucceeds = true)
    val originalId = insertMessage(scheduledDate = SCHEDULED_DATE)
    SignalDatabase.messages.clearScheduledStatus(threadId, originalId, expiresIn = 0)

    edit(originalId).assertComplete()

    assertThat(sentMessage.captured.scheduledDate).isEqualTo(-1L)
    assertThat(sentMessage.captured.messageToEdit).isEqualTo(originalId)
    assertThat(SignalDatabase.messages.getMessageRecordOrNull(originalId)).isNotNull()
  }

  @Test
  fun originalIsKeptWhenTheReplacementIsNotInserted() {
    mockSend(insertSucceeds = false)
    val originalId = insertMessage(scheduledDate = SCHEDULED_DATE)

    edit(originalId).assertNotComplete()

    assertThat(SignalDatabase.messages.getMessageRecordOrNull(originalId)).isNotNull()
  }

  private fun mockSend(insertSucceeds: Boolean) {
    every { MessageSender.send(any(), capture(sentMessage), any(), any(), any(), any()) } answers {
      if (insertSucceeds) {
        arg<MessageTable.InsertListener>(5).onComplete()
      }
      threadId
    }
  }

  private fun insertMessage(scheduledDate: Long): Long {
    val message = OutgoingMessage(
      threadRecipient = Recipient.resolved(recipientId),
      sentTimeMillis = 1000,
      body = "original",
      isSecure = true,
      scheduledDate = scheduledDate
    )
    return recipients.insertOutgoingMessage(message, threadId)
  }

  private fun edit(messageId: Long) = repository
    .sendMessage(
      threadId = threadId,
      threadRecipient = Recipient.resolved(recipientId),
      metricId = null,
      body = "edited",
      slideDeck = null,
      scheduledDate = -1,
      messageToEdit = MessageId(messageId),
      quote = null,
      mentions = emptyList(),
      bodyRanges = null,
      contacts = emptyList(),
      linkPreviews = emptyList(),
      preUploadResults = emptyList(),
      isViewOnce = false
    )
    .test()
    .also { it.await(5, TimeUnit.SECONDS) }

  companion object {
    private const val SCHEDULED_DATE = 4102444800000L
  }
}
