/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import android.app.Application
import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import io.mockk.every
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.Base64
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.attachments.Attachment
import org.thoughtcrime.securesms.attachments.Cdn
import org.thoughtcrime.securesms.attachments.PointerAttachment
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.thoughtcrime.securesms.util.MediaUtil
import org.whispersystems.signalservice.internal.util.Util
import java.util.UUID
import kotlin.time.Duration.Companion.days

@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class MessageTableTest_outgoingEditAttachments {

  @get:Rule
  val recipients = RecipientTestRule()

  private lateinit var contactId: RecipientId
  private var threadId: Long = 0

  @Before
  fun setUp() {
    every { RemoteConfig.regularDeleteThreshold } returns 1.days.inWholeSeconds
    every { RemoteConfig.adminDeleteThreshold } returns 1.days.inWholeSeconds

    contactId = recipients.createRecipient("Contact Name")
    threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(contactId))
  }

  @Test
  fun editWithoutAttachmentsKeepsOriginalImage() {
    val originalId = insertOutgoing(sentTimeMillis = 2000, attachments = listOf(pointer(MediaUtil.IMAGE_JPEG)))

    val editId = insertOutgoing(sentTimeMillis = 2001, attachments = emptyList(), messageToEdit = originalId)

    assertThat(contentTypes(editId)).containsExactlyInAnyOrder(MediaUtil.IMAGE_JPEG)
  }

  @Test
  fun editWithLongTextReplacesOriginalLongText() {
    val originalId = insertOutgoing(sentTimeMillis = 2000, attachments = listOf(pointer(MediaUtil.IMAGE_JPEG), pointer(MediaUtil.LONG_TEXT)))

    val editId = insertOutgoing(sentTimeMillis = 2001, attachments = listOf(pointer(MediaUtil.LONG_TEXT)), messageToEdit = originalId)

    assertThat(contentTypes(editId)).containsExactlyInAnyOrder(MediaUtil.IMAGE_JPEG, MediaUtil.LONG_TEXT)
  }

  @Test
  fun editWithoutLongTextDropsOriginalLongText() {
    val originalId = insertOutgoing(sentTimeMillis = 2000, attachments = listOf(pointer(MediaUtil.IMAGE_JPEG), pointer(MediaUtil.LONG_TEXT)))

    val editId = insertOutgoing(sentTimeMillis = 2001, attachments = emptyList(), messageToEdit = originalId)

    assertThat(contentTypes(editId)).containsExactlyInAnyOrder(MediaUtil.IMAGE_JPEG)
  }

  @Test
  fun editOfCaptionedAudioFileKeepsAudio() {
    val originalId = insertOutgoing(sentTimeMillis = 2000, attachments = listOf(pointer("audio/mpeg")))

    val editId = insertOutgoing(sentTimeMillis = 2001, attachments = emptyList(), messageToEdit = originalId)

    assertThat(contentTypes(editId)).containsExactlyInAnyOrder("audio/mpeg")
  }

  @Test
  fun editOfViewedAudioFileKeepsViewed() {
    every { recipients.signalStore.settings.isReadReceiptsEnabled } returns true
    val originalId = insertOutgoing(sentTimeMillis = 2000, attachments = listOf(pointer("audio/mpeg")))
    SignalDatabase.messages.incrementViewedReceiptCount(2000, contactId, 3000)

    val editId = insertOutgoing(sentTimeMillis = 2001, attachments = emptyList(), messageToEdit = originalId)

    assertThat(SignalDatabase.messages.getMessageRecord(editId).isViewed).isTrue()
  }

  @Test
  fun editOfUnviewedAudioFileKeepsUnviewed() {
    val originalId = insertOutgoing(sentTimeMillis = 2000, attachments = listOf(pointer("audio/mpeg")))

    val editId = insertOutgoing(sentTimeMillis = 2001, attachments = emptyList(), messageToEdit = originalId)

    assertThat(SignalDatabase.messages.getMessageRecord(editId).isViewed).isFalse()
  }

  private fun insertOutgoing(sentTimeMillis: Long, attachments: List<Attachment>, messageToEdit: Long = 0): Long {
    val message = OutgoingMessage(
      recipient = Recipient.resolved(contactId),
      body = "body at $sentTimeMillis",
      attachments = attachments,
      timestamp = sentTimeMillis,
      isSecure = true,
      messageToEdit = messageToEdit
    )
    return recipients.insertOutgoingMessage(message, threadId)
  }

  private fun contentTypes(messageId: Long): List<String?> {
    return SignalDatabase.attachments.getAttachmentsForMessage(messageId).map { it.contentType }
  }

  private fun pointer(contentType: String): PointerAttachment {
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
      voiceNote = false,
      borderless = false,
      videoGif = false,
      width = 100,
      height = 100,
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
