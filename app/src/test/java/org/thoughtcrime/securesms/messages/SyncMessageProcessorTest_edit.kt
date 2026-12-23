/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import io.mockk.every
import io.mockk.mockk
import okio.ByteString.Companion.toByteString
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.Base64
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.attachments.Cdn
import org.thoughtcrime.securesms.attachments.PointerAttachment
import org.thoughtcrime.securesms.database.AttachmentTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.whispersystems.signalservice.api.crypto.EnvelopeMetadata
import org.whispersystems.signalservice.internal.push.AttachmentPointer
import org.whispersystems.signalservice.internal.push.Content
import org.whispersystems.signalservice.internal.push.DataMessage
import org.whispersystems.signalservice.internal.push.EditMessage
import org.whispersystems.signalservice.internal.push.Envelope
import org.whispersystems.signalservice.internal.push.SyncMessage
import org.whispersystems.signalservice.internal.util.Util
import java.util.UUID
import kotlin.time.Duration.Companion.days

/**
 * Edits made on a linked device, synced to this device as sent transcripts.
 */
@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class SyncMessageProcessorTest_edit {

  companion object {
    private const val AUDIO_MPEG = "audio/mpeg"
  }

  @get:Rule
  val recipients = RecipientTestRule()

  private lateinit var destinationId: RecipientId

  @Before
  fun setUp() {
    every { SignalStore.rateLimit } returns mockk(relaxed = true)
    every { RemoteConfig.regularDeleteThreshold } returns 1.days.inWholeSeconds
    every { RemoteConfig.adminDeleteThreshold } returns 1.days.inWholeSeconds

    destinationId = recipients.createRecipient("Destination Name")
  }

  @Test
  fun `edit of a captioned audio file sent from a linked device is stored as a new revision`() {
    val originalId = insertOutgoing(sentTimeMillis = 1000, body = "caption", attachments = listOf(pointer(AUDIO_MPEG, voiceNote = false)))

    processSentTranscript(editTranscript(targetSentTimestamp = 1000, editTimestamp = 2000))

    val edit = SignalDatabase.messages.getMessageFor(2000, recipients.self)
    assertThat(edit).isNotNull()
    assertThat(edit!!.body).isEqualTo("edited caption")
    assertThat(edit.originalMessageId?.id).isEqualTo(originalId)
  }

  @Test
  fun `edit of a voice note sent from a linked device is rejected`() {
    insertOutgoing(sentTimeMillis = 1000, body = "caption", attachments = listOf(pointer(AUDIO_MPEG, voiceNote = true)))

    assertFailure { processSentTranscript(editTranscript(targetSentTimestamp = 1000, editTimestamp = 2000)) }
      .isInstanceOf<StorageFailedException>()

    assertThat(SignalDatabase.messages.getMessageFor(2000, recipients.self)).isNull()
  }

  private fun editTranscript(targetSentTimestamp: Long, editTimestamp: Long): SyncMessage.Sent {
    return SyncMessage.Sent(
      destinationServiceId = Recipient.resolved(destinationId).requireAci().toString(),
      timestamp = editTimestamp,
      editMessage = EditMessage(
        targetSentTimestamp = targetSentTimestamp,
        dataMessage = DataMessage(
          timestamp = editTimestamp,
          body = "edited caption",
          attachments = listOf(audioPointerProto())
        )
      )
    )
  }

  private fun insertOutgoing(sentTimeMillis: Long, body: String, attachments: List<PointerAttachment>): Long {
    val recipient = Recipient.resolved(destinationId)
    val message = OutgoingMessage(
      recipient = recipient,
      body = body,
      attachments = attachments,
      timestamp = sentTimeMillis,
      isSecure = true
    )
    return recipients.insertOutgoingMessage(message, SignalDatabase.threads.getOrCreateThreadIdFor(recipient))
  }

  private fun processSentTranscript(sent: SyncMessage.Sent) {
    SyncMessageProcessor.process(
      context = ApplicationProvider.getApplicationContext(),
      senderRecipient = Recipient.resolved(recipients.self),
      threadRecipient = Recipient.resolved(destinationId),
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

  private fun audioPointerProto(): AttachmentPointer {
    return AttachmentPointer(
      cdnKey = "cdn-key-${UUID.randomUUID()}",
      cdnNumber = 3,
      contentType = AUDIO_MPEG,
      key = Util.getSecretBytes(64).toByteString(),
      digest = Util.getSecretBytes(32).toByteString(),
      size = 100,
      fileName = "song.mp3"
    )
  }

  private fun pointer(contentType: String, voiceNote: Boolean): PointerAttachment {
    return PointerAttachment(
      contentType = contentType,
      transferState = AttachmentTable.TRANSFER_PROGRESS_PENDING,
      size = 100,
      fileName = null,
      cdn = Cdn.CDN_3,
      location = "location-${UUID.randomUUID()}",
      key = Base64.encodeWithPadding(Util.getSecretBytes(64)),
      iv = null,
      digest = Util.getSecretBytes(64),
      incrementalDigest = null,
      incrementalMacChunkSize = 0,
      fastPreflightId = null,
      voiceNote = voiceNote,
      borderless = false,
      videoGif = false,
      width = 0,
      height = 0,
      uploadTimestamp = System.currentTimeMillis(),
      caption = null,
      stickerLocator = null,
      blurHash = null,
      uuid = UUID.randomUUID(),
      quote = false,
      quoteTargetContentType = null
    )
  }
}
