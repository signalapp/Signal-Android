/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isTrue
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.thoughtcrime.securesms.util.MediaUtil
import org.whispersystems.signalservice.api.crypto.EnvelopeMetadata
import org.whispersystems.signalservice.internal.push.Content
import org.whispersystems.signalservice.internal.push.DataMessage
import org.whispersystems.signalservice.internal.push.Envelope
import org.whispersystems.signalservice.internal.push.GroupContextV2
import org.whispersystems.signalservice.internal.push.SyncMessage

/**
 * Sending devices strip the attachments from view-once sent transcripts, so the transcript only carries the view-once flag.
 */
@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class SyncMessageProcessorTest_viewOnce {

  @get:Rule
  val recipients = RecipientTestRule()

  private lateinit var destinationId: RecipientId

  @Before
  fun setUp() {
    every { SignalStore.rateLimit } returns mockk(relaxed = true)

    destinationId = recipients.createRecipient("Destination Name")
  }

  @After
  fun tearDown() {
    unmockkObject(MessageContentProcessor.Companion)
  }

  @Test
  fun `view-once sent transcript without attachments inserts a view-once tombstone`() {
    processSentTranscript(
      threadRecipient = Recipient.resolved(destinationId),
      sent = SyncMessage.Sent(
        destinationServiceId = Recipient.resolved(destinationId).requireAci().toString(),
        timestamp = 1000,
        message = DataMessage(
          timestamp = 1000,
          isViewOnce = true
        )
      )
    )

    assertViewOnceTombstone(SignalDatabase.messages.getMessageFor(1000, recipients.self))
  }

  @Test
  fun `group view-once sent transcript without attachments inserts a view-once tombstone`() {
    mockkObject(MessageContentProcessor.Companion)
    every { MessageContentProcessor.handleGv2PreProcessing(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns MessageContentProcessor.Gv2PreProcessResult.GROUP_UP_TO_DATE

    val group = recipients.createGroup(destinationId)

    processSentTranscript(
      threadRecipient = Recipient.resolved(group.recipientId),
      sent = SyncMessage.Sent(
        timestamp = 1000,
        message = DataMessage(
          timestamp = 1000,
          isViewOnce = true,
          groupV2 = GroupContextV2(masterKey = group.masterKey.serialize().toByteString(), revision = 0)
        )
      )
    )

    val record = SignalDatabase.messages.getMessageFor(1000, recipients.self)
    assertViewOnceTombstone(record)
    assertThat(record!!.threadId).isEqualTo(SignalDatabase.threads.getThreadIdFor(group.recipientId))
  }

  private fun processSentTranscript(threadRecipient: Recipient, sent: SyncMessage.Sent) {
    SyncMessageProcessor.process(
      context = ApplicationProvider.getApplicationContext(),
      senderRecipient = Recipient.resolved(recipients.self),
      threadRecipient = threadRecipient,
      envelope = Envelope(clientTimestamp = sent.timestamp, serverTimestamp = sent.timestamp),
      content = Content(syncMessage = SyncMessage(sent = sent)),
      metadata = EnvelopeMetadata(
        sourceServiceId = recipients.selfAci,
        sourceE164 = null,
        sourceDeviceId = 2,
        sealedSender = false,
        groupId = null,
        destinationServiceId = recipients.selfAci,
        ciphertextMessageType = 0
      ),
      earlyMessageCacheEntry = null,
      batchCache = OneTimeBatchCache()
    )
  }

  private fun assertViewOnceTombstone(record: MessageRecord?) {
    assertThat(record).isNotNull()
    assertThat(record!!.isViewOnce).isTrue()
    assertThat(record.isOutgoing).isTrue()

    val attachments = SignalDatabase.attachments.getAttachmentsForMessage(record.id)
    assertThat(attachments.size).isEqualTo(1)
    assertThat(attachments[0].contentType).isEqualTo(MediaUtil.VIEW_ONCE)
  }
}
