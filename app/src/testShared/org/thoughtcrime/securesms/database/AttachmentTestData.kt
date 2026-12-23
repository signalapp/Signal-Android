/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import org.signal.core.models.database.AttachmentId
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.attachments.ArchivedAttachment
import org.thoughtcrime.securesms.attachments.Attachment
import org.thoughtcrime.securesms.attachments.PointerAttachment
import org.thoughtcrime.securesms.util.MediaUtil
import org.whispersystems.signalservice.api.messages.SignalServiceAttachmentPointer
import org.whispersystems.signalservice.api.messages.SignalServiceAttachmentRemoteId
import java.util.Optional
import java.util.UUID
import kotlin.random.Random

/**
 * Builds [Attachment]s in common states and inserts them into the database attached to an incoming message.
 */
object AttachmentTestData {

  fun archived(
    contentType: String = MediaUtil.IMAGE_JPEG,
    size: Long = 1024,
    key: ByteArray = Random.nextBytes(32),
    archiveCdn: Int? = 3,
    plaintextHash: ByteArray = Random.nextBytes(32),
    incrementalMac: ByteArray? = Random.nextBytes(8),
    incrementalMacChunkSize: Int? = 8,
    width: Int = 100,
    height: Int = 100,
    localBackupKey: ByteArray? = null,
    uuid: UUID? = UUID.randomUUID()
  ): Attachment {
    return ArchivedAttachment(
      contentType = contentType,
      size = size,
      cdn = 3,
      uploadTimestamp = 0,
      key = key,
      cdnKey = "password",
      archiveCdn = archiveCdn,
      plaintextHash = plaintextHash,
      incrementalMac = incrementalMac,
      incrementalMacChunkSize = incrementalMacChunkSize,
      width = width,
      height = height,
      caption = null,
      blurHash = null,
      voiceNote = false,
      borderless = false,
      stickerLocator = null,
      gif = false,
      quote = false,
      quoteTargetContentType = null,
      uuid = uuid,
      fileName = null,
      localBackupKey = localBackupKey
    )
  }

  fun pointer(
    key: ByteArray = Random.nextBytes(64),
    size: Int = 1024,
    contentType: String = MediaUtil.IMAGE_JPEG,
    digest: ByteArray = byteArrayOf(),
    uuid: UUID? = null
  ): Attachment {
    return PointerAttachment.forPointer(
      pointer = Optional.of(
        SignalServiceAttachmentPointer(
          cdnNumber = 3,
          remoteId = SignalServiceAttachmentRemoteId.V4("asdf"),
          contentType = contentType,
          key = key,
          size = Optional.of(size),
          preview = Optional.empty(),
          width = 2,
          height = 2,
          digest = Optional.of(digest),
          incrementalDigest = Optional.empty(),
          incrementalMacChunkSize = 0,
          fileName = Optional.of("file.jpg"),
          voiceNote = false,
          isBorderless = false,
          isGif = false,
          caption = Optional.empty(),
          blurHash = Optional.empty(),
          uploadTimestamp = 0,
          uuid = uuid
        )
      )
    ).get()
  }

  fun insert(
    from: RecipientId,
    attachment: Attachment,
    sentTimeMillis: Long = 100L,
    receivedTimeMillis: Long = 200L
  ): InsertedAttachment {
    val messageId = MessageTestHelper.insertIncoming(
      from = from,
      body = null,
      sentTimeMillis = sentTimeMillis,
      receivedTimeMillis = receivedTimeMillis,
      attachments = listOf(attachment)
    )
    return InsertedAttachment(messageId, SignalDatabase.attachments.getAttachmentsForMessage(messageId).first().attachmentId)
  }

  data class InsertedAttachment(val messageId: Long, val attachmentId: AttachmentId)
}
