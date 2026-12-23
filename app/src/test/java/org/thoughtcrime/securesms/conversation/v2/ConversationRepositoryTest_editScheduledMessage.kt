/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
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
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.dependencies.AppDependencies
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
    val scheduledMessageManager = AppDependencies.scheduledMessageManager
    val originalId = insertMessage(body = "original", sentTimeMillis = 1000)

    edit(originalId).assertComplete()

    val replacement = SignalDatabase.messages.getScheduledMessagesInThread(threadId).single() as MmsMessageRecord
    assertThat(replacement.body).isEqualTo("edited")
    assertThat(replacement.scheduledDate).isEqualTo(SCHEDULED_DATE)
    assertThat(SignalDatabase.messages.getMessageRecordOrNull(originalId)).isNull()
    verify { scheduledMessageManager.scheduleIfNecessary() }
  }

  @Test
  fun replacementKeepsItsPlaceAmongMessagesScheduledForTheSameTime() {
    val firstId = insertMessage(body = "first", sentTimeMillis = 1000)
    Thread.sleep(5)
    insertMessage(body = "second", sentTimeMillis = 1001)

    edit(firstId).assertComplete()

    assertThat(SignalDatabase.messages.getScheduledMessagesBefore(SCHEDULED_DATE).map { it.body }).isEqualTo(listOf("edited", "second"))
    assertThat(SignalDatabase.messages.getScheduledMessagesInThread(threadId).map { it.body }).isEqualTo(listOf("second", "edited"))
  }

  @Test
  fun scheduledMessageThatWasSentWhileEditingBecomesARegularEdit() {
    val sentMessage = slot<OutgoingMessage>()
    every { MessageSender.send(any(), capture(sentMessage), any(), any(), any(), any()) } answers {
      arg<MessageTable.InsertListener>(5).onComplete()
      threadId
    }
    val originalId = insertMessage(body = "original", sentTimeMillis = 1000)
    SignalDatabase.messages.clearScheduledStatus(threadId, originalId, expiresIn = 0)

    edit(originalId).assertComplete()

    assertThat(sentMessage.captured.scheduledDate).isEqualTo(-1L)
    assertThat(sentMessage.captured.messageToEdit).isEqualTo(originalId)
    assertThat(SignalDatabase.messages.getMessageRecordOrNull(originalId)).isNotNull()
    assertThat(SignalDatabase.messages.getScheduledMessagesInThread(threadId)).isEmpty()
  }

  @Test
  fun originalStaysScheduledWhenTheReplacementFails() {
    val originalId = insertMessage(body = "original", sentTimeMillis = 1000)
    val messages = SignalDatabase.messages
    mockkObject(messages)
    try {
      every { messages.deleteMessage(originalId, any(), any(), any(), any()) } throws IllegalStateException("failed")
      edit(originalId).assertError(IllegalStateException::class.java)
    } finally {
      unmockkObject(messages)
    }

    assertThat(SignalDatabase.messages.getScheduledMessagesInThread(threadId).map { it.body }).isEqualTo(listOf("original"))
  }

  private fun insertMessage(body: String, sentTimeMillis: Long): Long {
    val message = OutgoingMessage(
      threadRecipient = Recipient.resolved(recipientId),
      sentTimeMillis = sentTimeMillis,
      body = body,
      isSecure = true,
      scheduledDate = SCHEDULED_DATE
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
