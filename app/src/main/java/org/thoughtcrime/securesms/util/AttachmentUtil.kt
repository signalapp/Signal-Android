package org.thoughtcrime.securesms.util

import android.content.Context
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import org.signal.core.util.ByteSize
import org.signal.core.util.bytes
import org.signal.core.util.kibiBytes
import org.signal.core.util.logging.Log
import org.signal.core.util.mebiBytes
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.attachments.Attachment
import org.thoughtcrime.securesms.attachments.Cdn
import org.thoughtcrime.securesms.attachments.DatabaseAttachment
import org.thoughtcrime.securesms.database.MediaTable
import org.thoughtcrime.securesms.database.NoSuchMessageException
import org.thoughtcrime.securesms.database.SignalDatabase.Companion.attachments
import org.thoughtcrime.securesms.database.SignalDatabase.Companion.messages
import org.thoughtcrime.securesms.database.SignalDatabase.Companion.threads
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.jobmanager.impl.NotInCallConstraint
import org.thoughtcrime.securesms.jobs.MultiDeviceDeleteSyncJob.Companion.enqueueAttachmentDelete
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.util.AttachmentUtil.deleteAttachment
import org.whispersystems.signalservice.api.crypto.AttachmentCipherStreamUtil
import org.whispersystems.signalservice.internal.crypto.PaddingInputStream

object AttachmentUtil {
  private val TAG = Log.tag(AttachmentUtil::class.java)

  val MAX_AUTO_DOWNLOAD_SIZE: ByteSize = 200.mebiBytes
  val SMALL_ATTACHMENT_SIZE: ByteSize = 100.kibiBytes

  @JvmStatic
  @MainThread
  fun isRestoreOnOpenPermitted(context: Context, attachment: Attachment?): Boolean {
    if (attachment == null) {
      return true
    }

    val contentType = attachment.contentType ?: return false
    if (!MediaUtil.isImageType(contentType)) {
      return false
    }

    val allowedTypes = getAllowedAutoDownloadTypes(context)
    return NotInCallConstraint.isNotInConnectedCall() && allowedTypes.contains(MediaUtil.getDiscreteMimeType(contentType))
  }

  @JvmStatic
  @WorkerThread
  fun isAutoDownloadPermitted(context: Context, attachment: DatabaseAttachment?): Boolean {
    if (attachment == null) {
      return true
    }

    if (!isFromTrustedConversation(context, attachment)) {
      Log.w(TAG, "Not allowing download due to untrusted conversation")
      return false
    }

    if (attachment.size <= 0 && attachment.cdn != Cdn.S3) {
      Log.w(TAG, "Not auto downloading. Attachment has no declared size.")
      return false
    }

    val ciphertextSize: ByteSize = AttachmentCipherStreamUtil.getCiphertextLength(PaddingInputStream.getPaddedSize(attachment.size)).bytes

    if (ciphertextSize > MAX_AUTO_DOWNLOAD_SIZE && !(isAutoDownloadLargeFilesEnabled() && isDocument(attachment))) {
      Log.w(TAG, "Not auto downloading. Attachment ciphertext size $ciphertextSize exceeds max auto download size $MAX_AUTO_DOWNLOAD_SIZE and it is not a document allowed by the autodownload large file setting.")
      return false
    }

    return isAllowedByMediaSettings(context, attachment, ciphertextSize)
  }

  /**
   * Returns true if this document was blocked from being downloaded only because of its size
   */
  @JvmStatic
  @MainThread
  fun isDocumentAutoDownloadBlockedBySize(context: Context, attachment: DatabaseAttachment, message: MessageRecord, threadRecipient: Recipient): Boolean {
    if (!RemoteConfig.internalUser || SignalStore.settings.autoDownloadLargeFiles || !isDocument(attachment)) {
      return false
    }

    if (!isTrustedConversation(message.fromRecipient, threadRecipient, message)) {
      return false
    }

    val ciphertextSize: ByteSize = AttachmentCipherStreamUtil.getCiphertextLength(PaddingInputStream.getPaddedSize(attachment.size)).bytes
    return ciphertextSize > MAX_AUTO_DOWNLOAD_SIZE && isAllowedByMediaSettings(context, attachment, ciphertextSize)
  }

  private fun isAutoDownloadLargeFilesEnabled(): Boolean {
    return RemoteConfig.internalUser && SignalStore.settings.autoDownloadLargeFiles
  }

  private fun isAllowedByMediaSettings(context: Context, attachment: Attachment, ciphertextSize: ByteSize): Boolean {
    val allowedTypes = getAllowedAutoDownloadTypes(context)
    val contentType = attachment.contentType

    return when {
      MediaUtil.isLongTextType(contentType) -> attachment.size <= MessageUtil.MAX_TOTAL_BODY_SIZE_BYTES
      attachment.isSticker -> ciphertextSize <= SMALL_ATTACHMENT_SIZE || allowedForType(allowedTypes, "image", "sticker")
      attachment.voiceNote -> ciphertextSize <= SMALL_ATTACHMENT_SIZE || allowedForType(allowedTypes, "audio", "voice message")
      attachment.videoGif -> allowedForType(allowedTypes, "image", "video gif")
      contentType != null && isNonDocumentType(contentType) -> allowedForType(allowedTypes, MediaUtil.getDiscreteMimeType(contentType), contentType)
      else -> allowedForType(allowedTypes, "documents", "document")
    }
  }

  private fun isDocument(attachment: Attachment): Boolean {
    val contentType = attachment.contentType
    return !MediaUtil.isLongTextType(contentType) &&
      !attachment.isSticker &&
      !attachment.voiceNote &&
      !attachment.videoGif &&
      (contentType == null || !isNonDocumentType(contentType))
  }

  /**
   * Deletes the specified attachment. If its the only attachment for its linked message, the entire
   * message is deleted.
   *
   * @return message record of deleted message if a message is deleted
   */
  @JvmStatic
  @WorkerThread
  fun deleteAttachment(attachment: DatabaseAttachment): MessageRecord? {
    val attachmentId = attachment.attachmentId
    val mmsId = attachment.mmsId
    val attachmentCount = attachments.getAttachmentsForMessage(mmsId).size

    if (attachmentCount <= 1) {
      val deletedMessageRecord = messages.getMessageRecordOrNull(mmsId)
      messages.deleteMessage(mmsId)
      return deletedMessageRecord
    }

    attachments.deleteAttachment(attachmentId)
    enqueueAttachmentDelete(messages.getMessageRecordOrNull(mmsId), attachment)
    return null
  }

  /**
   * Version of [deleteAttachment] optimized for bulk-delete. Suppresses observer notifications and bulk notifies at the end.
   *
   * @param onProgress invoked with the running count (1-based) after each item.
   * @return the set of [MessageRecord]s that were fully deleted (i.e. items where the attachment
   *         was the last one on its message)
   */
  @JvmStatic
  @WorkerThread
  fun deleteAttachments(records: Collection<MediaTable.MediaRecord>, onProgress: (Int) -> Unit): Set<MessageRecord> {
    val deletedMessageRecords = mutableSetOf<MessageRecord>()
    val touchedThreadIds = mutableSetOf<Long>()

    records.forEachIndexed { index, record ->
      val attachment = record.attachment
      if (attachment != null) {
        val mmsId = attachment.mmsId
        val attachmentCount = attachments.getAttachmentsForMessage(mmsId).size

        // If it's the only attachment, just delete the message
        if (attachmentCount <= 1) {
          val deletedMessageRecord = messages.getMessageRecordOrNull(mmsId)
          if (deletedMessageRecord != null) {
            messages.deleteMessage(mmsId, deletedMessageRecord.threadId, notify = false, updateThread = false)
            touchedThreadIds += deletedMessageRecord.threadId
            deletedMessageRecords += deletedMessageRecord
          }
        } else {
          attachments.deleteAttachment(attachment.attachmentId)
          enqueueAttachmentDelete(messages.getMessageRecordOrNull(mmsId), attachment)
        }
      } else {
        Log.w(TAG, "No attachment found for message ${record.messageId}")
      }

      onProgress(index + 1)
    }

    messages.flushBulkDeleteNotifications(touchedThreadIds)

    return deletedMessageRecords
  }

  private fun allowedForType(allowedTypes: Set<String>, typeKey: String?, label: String): Boolean {
    val notInCall = NotInCallConstraint.isNotInConnectedCall()
    val typeAllowed = typeKey != null && allowedTypes.contains(typeKey)
    val allowed = notInCall && typeAllowed
    if (!allowed) {
      Log.w(TAG, "Not auto downloading $label. inCall: ${!notInCall} allowedType: $typeAllowed")
    }
    return allowed
  }

  private fun isNonDocumentType(contentType: String): Boolean {
    return MediaUtil.isImageType(contentType) ||
      MediaUtil.isVideoType(contentType) ||
      MediaUtil.isAudioType(contentType)
  }

  private fun getAllowedAutoDownloadTypes(context: Context): Set<String> {
    return when {
      NetworkUtil.isConnectedWifi(context) -> SignalStore.settings.wifiMediaDownloadAllowed
      NetworkUtil.isConnectedRoaming(context) -> SignalStore.settings.roamingMediaDownloadAllowed
      NetworkUtil.isConnectedMobile(context) -> SignalStore.settings.mobileMediaDownloadAllowed
      else -> emptySet()
    }
  }

  @WorkerThread
  private fun isFromTrustedConversation(context: Context, attachment: DatabaseAttachment): Boolean {
    return try {
      val message = messages.getMessageRecord(attachment.mmsId)
      val fromRecipient = message.fromRecipient
      val toRecipient = threads.getRecipientForThreadId(message.threadId)

      isTrustedConversation(fromRecipient, toRecipient, message)
    } catch (e: NoSuchMessageException) {
      Log.w(TAG, "Message could not be found! Assuming not a trusted contact.")
      false
    }
  }

  private fun isTrustedConversation(fromRecipient: Recipient, threadRecipient: Recipient?, message: MessageRecord): Boolean {
    return if (threadRecipient != null && threadRecipient.isGroup) {
      threadRecipient.isProfileSharing || isTrustedIndividual(fromRecipient, message)
    } else {
      isTrustedIndividual(fromRecipient, message)
    }
  }

  private fun isTrustedIndividual(recipient: Recipient, message: MessageRecord): Boolean {
    return recipient.isSystemContact ||
      recipient.isProfileSharing ||
      message.isOutgoing ||
      recipient.isSelf ||
      recipient.isReleaseNotes
  }
}
