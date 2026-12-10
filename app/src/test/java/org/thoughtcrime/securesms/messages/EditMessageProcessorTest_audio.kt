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
import io.mockk.every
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
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.whispersystems.signalservice.api.crypto.EnvelopeMetadata
import org.whispersystems.signalservice.internal.push.AttachmentPointer
import org.whispersystems.signalservice.internal.push.Content
import org.whispersystems.signalservice.internal.push.DataMessage
import org.whispersystems.signalservice.internal.push.EditMessage
import org.whispersystems.signalservice.internal.push.Envelope
import org.whispersystems.signalservice.internal.util.Util
import java.util.UUID

/**
 * Edits to audio files are allowed; edits to voice notes are not.
 */
@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class EditMessageProcessorTest_audio {

  companion object {
    private const val AUDIO_MPEG = "audio/mpeg"
  }

  @get:Rule
  val recipients = RecipientTestRule()

  private lateinit var senderId: RecipientId

  @Before
  fun setUp() {
    every { RemoteConfig.regularDeleteThreshold } returns 86_400L

    senderId = recipients.createRecipient("Sender Name")
  }

  @Test
  fun `incoming edit of a captioned audio file is applied`() {
    insertIncoming(sentTimeMillis = 1000, voiceNote = false)

    processEdit(targetSentTimestamp = 1000, editTimestamp = 2000)

    val revision = SignalDatabase.messages.getMessageFor(2000, senderId)
    assertThat(revision).isNotNull()
    assertThat(revision!!.body).isEqualTo("edited caption")
  }

  @Test
  fun `incoming edit of a played audio file keeps it played`() {
    val originalId = insertIncoming(sentTimeMillis = 1000, voiceNote = false)
    SignalDatabase.messages.setIncomingMessageViewed(originalId)

    processEdit(targetSentTimestamp = 1000, editTimestamp = 2000)

    assertThat(SignalDatabase.messages.getMessageFor(2000, senderId)!!.isViewed).isTrue()
  }

  @Test
  fun `incoming edit of an unplayed audio file keeps it unplayed`() {
    insertIncoming(sentTimeMillis = 1000, voiceNote = false)

    processEdit(targetSentTimestamp = 1000, editTimestamp = 2000)

    assertThat(SignalDatabase.messages.getMessageFor(2000, senderId)!!.isViewed).isFalse()
  }

  @Test
  fun `incoming edit of a voice note is ignored`() {
    insertIncoming(sentTimeMillis = 1000, voiceNote = true)

    processEdit(targetSentTimestamp = 1000, editTimestamp = 2000)

    assertThat(SignalDatabase.messages.getMessageFor(2000, senderId)).isNull()
  }

  private fun insertIncoming(sentTimeMillis: Long, voiceNote: Boolean): Long {
    val message = IncomingMessage(
      type = MessageType.NORMAL,
      from = senderId,
      sentTimeMillis = sentTimeMillis,
      serverTimeMillis = sentTimeMillis,
      receivedTimeMillis = System.currentTimeMillis(),
      body = "original caption",
      attachments = listOf(pointer(voiceNote))
    )
    return SignalDatabase.messages.insertMessageInbox(message).get().messageId
  }

  private fun processEdit(targetSentTimestamp: Long, editTimestamp: Long) {
    EditMessageProcessor.process(
      context = ApplicationProvider.getApplicationContext(),
      senderRecipient = Recipient.resolved(senderId),
      threadRecipient = Recipient.resolved(senderId),
      envelope = Envelope(clientTimestamp = editTimestamp, serverTimestamp = editTimestamp),
      content = Content(
        editMessage = EditMessage(
          targetSentTimestamp = targetSentTimestamp,
          dataMessage = DataMessage(
            body = "edited caption",
            timestamp = editTimestamp,
            attachments = listOf(
              AttachmentPointer(
                cdnKey = "cdn-key-${UUID.randomUUID()}",
                cdnNumber = 3,
                contentType = AUDIO_MPEG,
                key = Util.getSecretBytes(64).toByteString(),
                digest = Util.getSecretBytes(32).toByteString(),
                size = 100,
                fileName = "song.mp3"
              )
            )
          )
        )
      ),
      metadata = EnvelopeMetadata(
        sourceServiceId = Recipient.resolved(senderId).requireAci(),
        sourceE164 = null,
        sourceDeviceId = 1,
        sealedSender = true,
        groupId = null,
        destinationServiceId = recipients.selfAci,
        ciphertextMessageType = 0
      ),
      earlyMessageCacheEntry = null,
      batchCache = OneTimeBatchCache()
    )
  }

  private fun pointer(voiceNote: Boolean): PointerAttachment {
    return PointerAttachment(
      contentType = AUDIO_MPEG,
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
