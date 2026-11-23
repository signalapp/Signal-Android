/*
 * Copyright 2024 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.backup.v2.exporters

import android.database.Cursor
import androidx.annotation.VisibleForTesting
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONException
import org.signal.archive.proto.AdminDeletedMessage
import org.signal.archive.proto.ChatItem
import org.signal.archive.proto.ChatUpdateMessage
import org.signal.archive.proto.ContactAttachment
import org.signal.archive.proto.ContactMessage
import org.signal.archive.proto.DirectStoryReplyMessage
import org.signal.archive.proto.ExpirationTimerChatUpdate
import org.signal.archive.proto.GenericGroupUpdate
import org.signal.archive.proto.GroupCall
import org.signal.archive.proto.GroupChangeChatUpdate
import org.signal.archive.proto.GroupExpirationTimerUpdate
import org.signal.archive.proto.GroupV2MigrationUpdate
import org.signal.archive.proto.IndividualCall
import org.signal.archive.proto.LearnedProfileChatUpdate
import org.signal.archive.proto.MessageAttachment
import org.signal.archive.proto.PaymentNotification
import org.signal.archive.proto.PinMessageUpdate
import org.signal.archive.proto.Poll
import org.signal.archive.proto.PollTerminateUpdate
import org.signal.archive.proto.ProfileChangeChatUpdate
import org.signal.archive.proto.Quote
import org.signal.archive.proto.Reaction
import org.signal.archive.proto.RemoteDeletedMessage
import org.signal.archive.proto.SendStatus
import org.signal.archive.proto.SessionSwitchoverChatUpdate
import org.signal.archive.proto.SimpleChatUpdate
import org.signal.archive.proto.StandardMessage
import org.signal.archive.proto.Sticker
import org.signal.archive.proto.StickerMessage
import org.signal.archive.proto.Text
import org.signal.archive.proto.ThreadMergeChatUpdate
import org.signal.archive.proto.ViewOnceMessage
import org.signal.core.models.ServiceId
import org.signal.core.models.database.AttachmentId
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.Base64
import org.signal.core.util.EventTimer
import org.signal.core.util.Hex
import org.signal.core.util.JsonUtils
import org.signal.core.util.ParallelEventTimer
import org.signal.core.util.StringUtil
import org.signal.core.util.UuidUtil
import org.signal.core.util.bytes
import org.signal.core.util.concurrent.SignalExecutors
import org.signal.core.util.emptyIfNull
import org.signal.core.util.isNotEmpty
import org.signal.core.util.isNotNullOrBlank
import org.signal.core.util.kibiBytes
import org.signal.core.util.logging.Log
import org.signal.core.util.logging.logW
import org.signal.core.util.nullIfBlank
import org.signal.core.util.nullIfEmpty
import org.signal.core.util.orNull
import org.signal.core.util.readFully
import org.signal.core.util.requireBlob
import org.signal.core.util.requireBoolean
import org.signal.core.util.requireInt
import org.signal.core.util.requireLong
import org.signal.core.util.requireLongOrNull
import org.signal.core.util.requireString
import org.signal.core.util.toByteArray
import org.signal.libsignal.zkgroup.InvalidInputException
import org.signal.libsignal.zkgroup.receipts.ReceiptCredentialPresentation
import org.thoughtcrime.securesms.attachments.DatabaseAttachment
import org.thoughtcrime.securesms.backup.v2.BackupMode
import org.thoughtcrime.securesms.backup.v2.ExportOddities
import org.thoughtcrime.securesms.backup.v2.ExportSkips
import org.thoughtcrime.securesms.backup.v2.ExportState
import org.thoughtcrime.securesms.backup.v2.util.clampToValidBackupRange
import org.thoughtcrime.securesms.backup.v2.util.toRemoteFilePointer
import org.thoughtcrime.securesms.contactshare.Contact
import org.thoughtcrime.securesms.database.AttachmentTable
import org.thoughtcrime.securesms.database.CallTable
import org.thoughtcrime.securesms.database.GroupReceiptTable
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.MessageTypes
import org.thoughtcrime.securesms.database.PaymentTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.documents.IdentityKeyMismatchSet
import org.thoughtcrime.securesms.database.documents.NetworkFailureSet
import org.thoughtcrime.securesms.database.model.GroupCallUpdateDetailsUtil
import org.thoughtcrime.securesms.database.model.GroupsV2UpdateMessageConverter
import org.thoughtcrime.securesms.database.model.Mention
import org.thoughtcrime.securesms.database.model.ReactionRecord
import org.thoughtcrime.securesms.database.model.databaseprotos.BodyRangeList
import org.thoughtcrime.securesms.database.model.databaseprotos.DecryptedGroupV2Context
import org.thoughtcrime.securesms.database.model.databaseprotos.GiftBadge
import org.thoughtcrime.securesms.database.model.databaseprotos.MessageExtras
import org.thoughtcrime.securesms.database.model.databaseprotos.ProfileChangeDetails
import org.thoughtcrime.securesms.database.model.databaseprotos.SessionSwitchoverEvent
import org.thoughtcrime.securesms.database.model.databaseprotos.ThreadMergeEvent
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.linkpreview.LinkPreview
import org.thoughtcrime.securesms.mms.PartAuthority
import org.thoughtcrime.securesms.mms.QuoteMissingState
import org.thoughtcrime.securesms.mms.QuoteModel
import org.thoughtcrime.securesms.payments.FailureReason
import org.thoughtcrime.securesms.payments.State
import org.thoughtcrime.securesms.polls.PollRecord
import org.thoughtcrime.securesms.util.MediaUtil
import org.thoughtcrime.securesms.util.mb
import java.io.Closeable
import java.io.IOException
import java.util.LinkedList
import java.util.Queue
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import kotlin.math.max
import kotlin.time.Duration.Companion.days
import org.signal.archive.proto.BodyRange as BackupBodyRange
import org.signal.archive.proto.GiftBadge as BackupGiftBadge

private val TAG = Log.tag(ChatItemArchiveExporter::class.java)
private val MAX_INLINED_BODY_SIZE = 128.kibiBytes.bytes.toInt()
private val MAX_INLINED_BODY_SIZE_WITH_LONG_ATTACHMENT_POINTER = 2.kibiBytes.bytes.toInt()
private val MAX_INLINED_QUOTE_BODY_SIZE = 2.kibiBytes.bytes.toInt()
private const val MAX_POLL_QUESTION_GRAPHEME_LENGTH = 200
private const val MAX_POLL_OPTION_GRAPHEME_LENGTH = 100
private const val MAX_POLL_OPTIONS = 10

/**
 * An iterator for chat items with a clever performance twist: rather than do the extra queries one at a time (for reactions,
 * attachments, etc), this will populate items in batches, doing bulk lookups to improve throughput. We keep these in a buffer
 * and only do more queries when the buffer is empty.
 *
 * All of this complexity is hidden from the user -- they just get a normal iterator interface.
 */
class ChatItemArchiveExporter(
  private val db: SignalDatabase,
  private val selfRecipientId: RecipientId,
  private val noteToSelfThreadId: Long,
  private val backupStartTime: Long,
  private val batchSize: Int,
  private val exportState: ExportState,
  private val cursorGenerator: (Long, Int) -> Cursor,
  private val maxBufferMemorySize: Int = MAX_BUFFER_MEMORY_SIZE
) : Iterator<ChatItem?>, Closeable {

  companion object {
    val EXPIRATION_CUTOFF = 1.days
    private val MAX_BUFFER_MEMORY_SIZE = 15.mb

    /** Never ask the database for fewer rows than this, no matter how large the individual records are. */
    private const val MIN_ROW_LIMIT = 100

    /** How many extra rows to ask for beyond what we expect to consume, to account for records getting smaller. */
    private const val ROW_LIMIT_HEADROOM = 1.5
  }

  /** Timer for more macro-level events, like fetching extra data vs transforming the data. */
  private val eventTimer = EventTimer()

  /** Timer for just the transformation process, to see what types of transformations are taking more time.  */
  private val transformTimer = EventTimer()

  /** Timer for fetching extra data. */
  private val extraDataTimer = ParallelEventTimer()

  /**
   * A queue of already-parsed ChatItems. Processing in batches means that we read ahead in the cursor and put
   * the pending items here.
   */
  private val buffer: Queue<ChatItem> = LinkedList()

  private val revisionMap: HashMap<Long, ArrayList<ChatItem>> = HashMap()

  private var lastSeenReceivedTime = 0L

  /**
   * The ids of every record we've already exported that shares [lastSeenReceivedTime].
   */
  private val lastSeenReceivedTimeIds: MutableSet<Long> = hashSetOf()

  /**
   * The number of rows we ask the database for when reading the next batch. Starts with max and then adjusts
   * up and down to account for changes in message sizes.
   */
  private var rowLimit = batchSize

  @VisibleForTesting
  internal var records: LinkedHashMap<Long, BackupMessageRecord> = readNextMessageRecordBatch()

  override fun hasNext(): Boolean {
    return buffer.isNotEmpty() || records.isNotEmpty()
  }

  override fun next(): ChatItem? {
    if (buffer.isNotEmpty()) {
      return buffer.remove()
    }

    val extraData = fetchExtraMessageData(db = db, messageIds = records.keys)
    eventTimer.emit("extra-data")
    transformTimer.emit("ignore")

    for ((id, record) in records) {
      val builder = record.toBasicChatItemBuilder(selfRecipientId, extraData.groupReceiptsById[id], exportState, backupStartTime)
      transformTimer.emit("basic")

      if (builder == null || builder.authorId == exportState.releaseNoteRecipientId) {
        continue
      }

      when {
        record.deletedBy != null -> {
          val deletedByAuthor = record.deletedBy == builder.authorId
          val isGroupChat = exportState.threadIdToRecipientId[record.threadId] in exportState.groupRecipientIds

          val adminExported = record.deletedBy in exportState.recipientIds

          if (!deletedByAuthor && isGroupChat && adminExported) {
            builder.adminDeletedMessage = AdminDeletedMessage(adminId = record.deletedBy)
            transformTimer.emit("admin-delete")
          } else {
            if (!deletedByAuthor && !isGroupChat) {
              Log.w(TAG, ExportOddities.adminDeleteInNonGroupChat(record.dateSent))
            } else if (!deletedByAuthor) {
              Log.w(TAG, ExportOddities.adminDeleteByUnexportedRecipient(record.dateSent))
            }
            builder.remoteDeletedMessage = RemoteDeletedMessage()
            transformTimer.emit("remote-delete")
          }
        }

        MessageTypes.isJoinedType(record.type) -> {
          builder.updateMessage = simpleUpdate(SimpleChatUpdate.Type.JOINED_SIGNAL)
          transformTimer.emit("simple-update")
        }

        MessageTypes.isIdentityUpdate(record.type) -> {
          if (record.fromRecipientId == selfRecipientId.toLong()) {
            Log.w(TAG, ExportSkips.identityUpdateForSelf(record.dateSent))
            continue
          }
          builder.updateMessage = simpleUpdate(SimpleChatUpdate.Type.IDENTITY_UPDATE)
          transformTimer.emit("simple-update")
        }

        MessageTypes.isIdentityVerified(record.type) -> {
          if (record.toRecipientId == selfRecipientId.toLong()) {
            Log.w(TAG, ExportSkips.identityVerifiedForSelf(record.dateSent))
            continue
          }
          builder.updateMessage = simpleUpdate(SimpleChatUpdate.Type.IDENTITY_VERIFIED)
          transformTimer.emit("simple-update")
        }

        MessageTypes.isIdentityDefault(record.type) -> {
          if (record.toRecipientId == selfRecipientId.toLong()) {
            Log.w(TAG, ExportSkips.identityDefaultForSelf(record.dateSent))
            continue
          }
          builder.updateMessage = simpleUpdate(SimpleChatUpdate.Type.IDENTITY_DEFAULT)
          transformTimer.emit("simple-update")
        }

        MessageTypes.isChangeNumber(record.type) -> {
          builder.updateMessage = simpleUpdate(SimpleChatUpdate.Type.CHANGE_NUMBER)
          transformTimer.emit("simple-update")
        }

        MessageTypes.isReleaseChannelDonationRequest(record.type) -> {
          if (exportState.threadIdToRecipientId[builder.chatId] != exportState.releaseNoteRecipientId) {
            Log.w(TAG, ExportSkips.donationRequestNotInReleaseNotesChat(builder.dateSent))
            continue
          }
          builder.updateMessage = simpleUpdate(SimpleChatUpdate.Type.RELEASE_CHANNEL_DONATION_REQUEST)
          transformTimer.emit("simple-update")
        }

        MessageTypes.isEndSessionType(record.type) -> {
          builder.updateMessage = simpleUpdate(SimpleChatUpdate.Type.END_SESSION)
          transformTimer.emit("simple-update")
        }

        MessageTypes.isChatSessionRefresh(record.type) -> {
          builder.updateMessage = simpleUpdate(SimpleChatUpdate.Type.CHAT_SESSION_REFRESH)
          transformTimer.emit("simple-update")
        }

        MessageTypes.isBadDecryptType(record.type) -> {
          builder.updateMessage = simpleUpdate(SimpleChatUpdate.Type.BAD_DECRYPT)
          transformTimer.emit("simple-update")
        }

        MessageTypes.isPaymentsActivated(record.type) -> {
          builder.updateMessage = simpleUpdate(SimpleChatUpdate.Type.PAYMENTS_ACTIVATED)
          transformTimer.emit("simple-update")
        }

        MessageTypes.isPaymentsRequestToActivate(record.type) -> {
          builder.updateMessage = simpleUpdate(SimpleChatUpdate.Type.PAYMENT_ACTIVATION_REQUEST)
          transformTimer.emit("simple-update")
        }

        MessageTypes.isUnsupportedMessageType(record.type) -> {
          builder.updateMessage = simpleUpdate(SimpleChatUpdate.Type.UNSUPPORTED_PROTOCOL_MESSAGE)
          transformTimer.emit("simple-update")
        }

        MessageTypes.isReportedSpam(record.type) -> {
          builder.updateMessage = simpleUpdate(SimpleChatUpdate.Type.REPORTED_SPAM)
          transformTimer.emit("simple-update")
        }

        MessageTypes.isMessageRequestAccepted(record.type) -> {
          builder.updateMessage = simpleUpdate(SimpleChatUpdate.Type.MESSAGE_REQUEST_ACCEPTED)
          transformTimer.emit("simple-update")
        }

        MessageTypes.isBlocked(record.type) -> {
          builder.updateMessage = simpleUpdate(SimpleChatUpdate.Type.BLOCKED)
          transformTimer.emit("simple-update")
        }

        MessageTypes.isUnblocked(record.type) -> {
          builder.updateMessage = simpleUpdate(SimpleChatUpdate.Type.UNBLOCKED)
          transformTimer.emit("simple-update")
        }

        MessageTypes.isExpirationTimerUpdate(record.type) -> {
          if (exportState.threadIdToRecipientId[record.threadId] in exportState.groupRecipientIds) {
            builder.updateMessage = record.toRemoteGroupExpireTimerUpdateFromGv1(exportState) ?: continue
          } else {
            builder.updateMessage = ChatUpdateMessage(expirationTimerChange = ExpirationTimerChatUpdate(record.expiresIn))
          }

          builder.expireStartDate = null
          builder.expiresInMs = null
          transformTimer.emit("expire-update")
        }

        MessageTypes.isProfileChange(record.type) -> {
          if (record.threadId == noteToSelfThreadId) {
            Log.w(TAG, ExportSkips.profileChangeInNoteToSelf(record.dateSent))
            continue
          }

          builder.updateMessage = record.toRemoteProfileChangeUpdate() ?: continue
          transformTimer.emit("profile-change")
        }

        MessageTypes.isSessionSwitchoverType(record.type) -> {
          builder.updateMessage = record.toRemoteSessionSwitchoverUpdate(record.dateSent)?.takeIf { builder.authorIsAciContact(exportState) } ?: continue
          transformTimer.emit("sse")
        }

        MessageTypes.isThreadMergeType(record.type) -> {
          builder.updateMessage = record.toRemoteThreadMergeUpdate(record.dateSent)?.takeIf { builder.authorIsAciContact(exportState) } ?: continue
          transformTimer.emit("thread-merge")
        }

        MessageTypes.isGroupV2(record.type) && MessageTypes.isGroupUpdate(record.type) -> {
          if (builder.authorId != selfRecipientId.toLong() && exportState.recipientIdToAci[builder.authorId] == null) {
            Log.w(TAG, ExportSkips.groupUpdateHasInvalidAuthor(record.dateSent))
            continue
          }

          val update = record.toRemoteGroupUpdate() ?: continue
          if (update.groupChange!!.updates.isEmpty()) {
            Log.w(TAG, ExportSkips.groupUpdateHasNoUpdates(record.dateSent))
            continue
          }
          builder.updateMessage = update
          transformTimer.emit("group-update-v2")
        }

        MessageTypes.isGroupUpdate(record.type) || MessageTypes.isGroupQuit(record.type) -> {
          builder.updateMessage = record.toRemoteGroupUpdateFromGv1(exportState) ?: continue
          transformTimer.emit("group-update-v1")
        }

        MessageTypes.isGroupV1MigrationEvent(record.type) -> {
          builder.updateMessage = ChatUpdateMessage(
            groupChange = GroupChangeChatUpdate(
              updates = listOf(GroupChangeChatUpdate.Update(groupV2MigrationUpdate = GroupV2MigrationUpdate()))
            )
          )
          transformTimer.emit("gv1-migration")
        }

        MessageTypes.isCallLog(record.type) -> {
          val call = db.callTable.getCallByMessageId(record.id)
          builder.updateMessage = call?.toRemoteCallUpdate(exportState, record) ?: continue
          transformTimer.emit("call-log")
        }

        MessageTypes.isPaymentsNotification(record.type) -> {
          if (record.threadId == noteToSelfThreadId) {
            Log.w(TAG, ExportSkips.paymentNotificationInNoteToSelf(record.dateSent))
            continue
          }
          builder.paymentNotification = record.toRemotePaymentNotificationUpdate(db)
          transformTimer.emit("payment")
        }

        MessageTypes.isGiftBadge(record.type) -> {
          builder.giftBadge = record.toRemoteGiftBadgeUpdate() ?: continue
          transformTimer.emit("gift-badge")
        }

        !record.sharedContacts.isNullOrEmpty() -> {
          builder.contactMessage = record.toRemoteContactMessage(reactionRecords = extraData.reactionsById[id], attachments = extraData.attachmentsById[id], exportState = exportState) ?: continue
          transformTimer.emit("contact")
        }

        record.viewOnce -> {
          builder.viewOnceMessage = record.toRemoteViewOnceMessage(exportState = exportState, reactionRecords = extraData.reactionsById[id], attachments = extraData.attachmentsById[id])
          transformTimer.emit("voice")
        }

        record.parentStoryId != 0L -> {
          if (record.threadId == noteToSelfThreadId) {
            Log.w(TAG, ExportSkips.directStoryReplyInNoteToSelf(record.dateSent))
            continue
          }
          builder.directStoryReplyMessage = record.toRemoteDirectStoryReplyMessage(reactionRecords = extraData.reactionsById[id], attachments = extraData.attachmentsById[record.id], exportState = exportState) ?: continue
          transformTimer.emit("story")
        }

        MessageTypes.isPollTerminate(record.type) -> {
          val pollTerminateUpdate = record.toRemotePollTerminateUpdate()
          if (pollTerminateUpdate == null) {
            Log.w(TAG, ExportSkips.pollTerminateIsEmpty(record.dateSent))
            continue
          }
          builder.updateMessage = ChatUpdateMessage(pollTerminate = pollTerminateUpdate)
          transformTimer.emit("poll-terminate")
        }

        extraData.pollsById[record.id] != null -> {
          val poll = extraData.pollsById[record.id]!!
          if (!poll.hasValidQuestionForExport()) {
            Log.w(TAG, ExportSkips.invalidPollQuestion(record.dateSent))
            continue
          }
          if (!poll.hasValidOptionsForExport()) {
            Log.w(TAG, ExportSkips.invalidPollOption(record.dateSent))
            continue
          }
          builder.poll = poll.toRemotePollMessage(reactionRecords = extraData.reactionsById[record.id], exportState = exportState)
          transformTimer.emit("poll")
        }

        MessageTypes.isPinnedMessageUpdate(record.type) -> {
          val pinMessageUpdate = record.toRemotePinMessageUpdate(exportState)
          if (pinMessageUpdate == null) {
            Log.w(TAG, ExportSkips.pinMessageIsInvalid(record.dateSent))
            continue
          }
          builder.updateMessage = ChatUpdateMessage(pinMessage = pinMessageUpdate)
          transformTimer.emit("pin-message")
        }

        else -> {
          val attachments = extraData.attachmentsById[record.id]
          val sticker = attachments?.firstOrNull { dbAttachment -> dbAttachment.isSticker && !dbAttachment.quote }

          if (sticker?.stickerLocator != null) {
            builder.stickerMessage = sticker.toRemoteStickerMessage(sentTimestamp = record.dateSent, reactions = extraData.reactionsById[id], exportState = exportState)
          } else {
            val standardMessage = record.toRemoteStandardMessage(
              exportState = exportState,
              chatItemAuthorId = builder.authorId,
              reactionRecords = extraData.reactionsById[id],
              mentions = extraData.mentionsById[id],
              attachments = extraData.attachmentsById[record.id]
            )

            if (standardMessage.text.isNullOrBlank() && standardMessage.attachments.isEmpty()) {
              Log.w(TAG, ExportSkips.emptyStandardMessage(record.dateSent))
              continue
            }

            builder.standardMessage = standardMessage
            transformTimer.emit("standard")
          }
        }
      }

      if (record.latestRevisionId == null) {
        builder.revisions = revisionMap.remove(record.id)?.repairRevisions(builder) ?: emptyList()
        val chatItem = builder.build().validateChatItem(exportState, selfRecipientId) ?: continue
        buffer += chatItem
      } else {
        var previousEdits = revisionMap[record.latestRevisionId]
        if (previousEdits == null) {
          previousEdits = ArrayList()
          revisionMap[record.latestRevisionId] = previousEdits
        }
        previousEdits += builder.build()
      }
      transformTimer.emit("revisions")
    }
    eventTimer.emit("transform")

    records.clear()

    records = readNextMessageRecordBatch()
    eventTimer.emit("messages")

    return if (buffer.isNotEmpty()) {
      buffer.remove()
    } else {
      null
    }
  }

  override fun close() {
    Log.d(TAG, "[ChatItemArchiveExporter][batchSize = $batchSize] ${eventTimer.stop().summary}")
    Log.d(TAG, "[ChatItemArchiveExporterTransform][batchSize = $batchSize] ${transformTimer.stop().summary}")
    Log.d(TAG, "[ChatItemArchiveExporterExtraData][batchSize = $batchSize] ${extraDataTimer.stop().summary}")
  }

  @VisibleForTesting
  internal fun readNextMessageRecordBatch(): LinkedHashMap<Long, BackupMessageRecord> {
    var limit = rowLimit

    while (true) {
      val batch: LinkedHashMap<Long, BackupMessageRecord> = LinkedHashMap(limit.coerceAtMost(batchSize))
      var estimatedBatchMemorySize = 0
      var rowsRead = 0

      cursorGenerator(lastSeenReceivedTime, limit).use { cursor ->
        while (cursor.moveToNext()) {
          rowsRead++

          val record = cursor.toBackupMessageRecord(lastSeenReceivedTimeIds, backupStartTime) ?: continue

          if (record.dateReceived != lastSeenReceivedTime) {
            lastSeenReceivedTime = record.dateReceived
            lastSeenReceivedTimeIds.clear()
          }
          lastSeenReceivedTimeIds += record.id

          batch[record.id] = record
          estimatedBatchMemorySize += record.estimatedSizeInBytes

          if (estimatedBatchMemorySize >= maxBufferMemorySize) {
            break
          }
        }
      }

      if (batch.isEmpty() && rowsRead >= limit) {
        limit = lastSeenReceivedTimeIds.size + MIN_ROW_LIMIT
        Log.w(TAG, "[readNextMessageRecordBatch] All $rowsRead rows read were already exported. Retrying with a limit of $limit.")
        continue
      }

      if (batch.isNotEmpty()) {
        val previousRowLimit = rowLimit
        val averageRecordSize = max(1, estimatedBatchMemorySize / batch.size)
        val sizeBasedLimit = ((maxBufferMemorySize / averageRecordSize) * ROW_LIMIT_HEADROOM).toInt()

        rowLimit = sizeBasedLimit.coerceIn(MIN_ROW_LIMIT, max(MIN_ROW_LIMIT, batchSize)) + lastSeenReceivedTimeIds.size

        if (rowLimit != previousRowLimit) {
          Log.d(TAG, "[readNextMessageRecordBatch] recordsSize = ${batch.size}, recordsMemSize = ${estimatedBatchMemorySize.bytes.toUnitString(spaced = false)}, avgRecordSize = ${averageRecordSize.bytes.toUnitString(spaced = false)}. Adjusting rowLimit $previousRowLimit -> $rowLimit")
        }
      }

      return batch
    }
  }

  private fun fetchExtraMessageData(db: SignalDatabase, messageIds: Set<Long>): ExtraMessageData {
    val executor = SignalExecutors.BOUNDED

    val mentionsFuture = executor.submitTyped {
      extraDataTimer.timeEvent("mentions") {
        db.mentionTable.getMentionsForMessages(messageIds)
      }
    }

    val reactionsFuture = executor.submitTyped {
      extraDataTimer.timeEvent("reactions") {
        db.reactionTable.getReactionsForMessages(messageIds)
      }
    }

    val attachmentsFuture = executor.submitTyped {
      extraDataTimer.timeEvent("attachments") {
        db.attachmentTable.getAttachmentsForMessagesArchive(messageIds)
      }
    }

    val groupReceiptsFuture = executor.submitTyped {
      extraDataTimer.timeEvent("group-receipts") {
        db.groupReceiptTable.getGroupReceiptInfoForMessages(messageIds)
      }
    }

    val pollsFuture = executor.submitTyped {
      extraDataTimer.timeEvent("polls") {
        db.pollTable.getPollsForMessages(messageIds = messageIds, includePending = false)
      }
    }

    val mentionsResult = mentionsFuture.get()
    val reactionsResult = reactionsFuture.get()
    val attachmentsResult = attachmentsFuture.get()
    val groupReceiptsResult = groupReceiptsFuture.get()
    val pollsResult = pollsFuture.get()

    return ExtraMessageData(
      mentionsById = mentionsResult,
      reactionsById = reactionsResult,
      attachmentsById = attachmentsResult,
      groupReceiptsById = groupReceiptsResult,
      pollsById = pollsResult
    )
  }
}

@VisibleForTesting
internal fun PollRecord.hasValidQuestionForExport(): Boolean {
  return question.isNotEmpty() && StringUtil.getGraphemeCount(question) <= MAX_POLL_QUESTION_GRAPHEME_LENGTH
}

@VisibleForTesting
internal fun PollRecord.hasValidOptionsForExport(): Boolean {
  return pollOptions.isNotEmpty() && pollOptions.size <= MAX_POLL_OPTIONS && pollOptions.all { it.text.isNotEmpty() && StringUtil.getGraphemeCount(it.text) <= MAX_POLL_OPTION_GRAPHEME_LENGTH }
}

private fun simpleUpdate(type: SimpleChatUpdate.Type): ChatUpdateMessage {
  return ChatUpdateMessage(simpleUpdate = SimpleChatUpdate(type = type))
}

private fun BackupMessageRecord.toBasicChatItemBuilder(selfRecipientId: RecipientId, groupReceipts: List<GroupReceiptTable.GroupReceiptInfo>?, exportState: ExportState, backupStartTime: Long): ChatItem.Builder? {
  val record = this

  if (this.threadId !in exportState.threadIds) {
    return null
  }

  val direction = when {
    record.type.isDirectionlessType() && record.deletedBy == null -> {
      Direction.DIRECTIONLESS
    }
    MessageTypes.isOutgoingMessageType(record.type) || record.fromRecipientId == selfRecipientId.toLong() -> {
      Direction.OUTGOING
    }
    else -> {
      Direction.INCOMING
    }
  }

  // If a user restores a backup with a different number, then they'll have outgoing messages from a non-self contact.
  // We want to ensure all outgoing messages are from ourselves.
  val fromRecipientId = when {
    direction == Direction.OUTGOING -> selfRecipientId.toLong()
    record.type.isIdentityVerifyType() -> record.toRecipientId
    MessageTypes.isEndSessionType(record.type) && MessageTypes.isOutgoingMessageType(record.type) -> record.toRecipientId
    MessageTypes.isExpirationTimerUpdate(record.type) && MessageTypes.isOutgoingMessageType(type) -> selfRecipientId.toLong()
    MessageTypes.isOutgoingAudioCall(type) || MessageTypes.isOutgoingVideoCall(type) -> selfRecipientId.toLong()
    MessageTypes.isMessageRequestAccepted(type) -> selfRecipientId.toLong()
    else -> record.fromRecipientId
  }

  if (!exportState.contactRecipientIds.contains(fromRecipientId)) {
    Log.w(TAG, ExportSkips.fromRecipientIsNotAnIndividual(this.dateSent))
    return null
  }

  val threadRecipientId = exportState.threadIdToRecipientId[record.threadId]!!
  if (exportState.contactRecipientIds.contains(threadRecipientId) && fromRecipientId != threadRecipientId && fromRecipientId != selfRecipientId.toLong()) {
    Log.w(TAG, ExportSkips.oneOnOneMessageInTheWrongChat(this.dateSent))
    return null
  }

  val builder = ChatItem.Builder().apply {
    chatId = record.threadId
    authorId = fromRecipientId
    dateSent = record.dateSent.clampToValidBackupRange()
    expireStartDate = record.expireStarted.takeIf { it > 0 }
    expiresInMs = record.expiresIn.takeIf { it > 0 }
    revisions = emptyList()
    sms = record.type.isSmsType()
    pinDetails = record.toPinDetails()
    when (direction) {
      Direction.DIRECTIONLESS -> {
        directionless = ChatItem.DirectionlessMessageDetails()
      }
      Direction.OUTGOING -> {
        outgoing = ChatItem.OutgoingMessageDetails(
          sendStatus = record.toRemoteSendStatus(isGroupThread = exportState.threadIdToRecipientId[this.chatId] in exportState.groupRecipientIds, groupReceipts = groupReceipts, exportState = exportState),
          dateReceived = dateReceived
        )

        if (expiresInMs != null && outgoing?.sendStatus?.all { it.pending == null && it.failed == null } == true && expireStartDate == null) {
          Log.w(TAG, ExportOddities.outgoingMessageWasSentButTimerNotStarted(record.dateSent))
          expireStartDate = record.dateReceived
        }
      }
      Direction.INCOMING -> {
        incoming = ChatItem.IncomingMessageDetails(
          dateServerSent = record.dateServer.takeIf { it > 0 },
          dateReceived = record.dateReceived,
          read = record.read,
          sealedSender = record.sealedSender
        )

        if (expiresInMs != null && incoming?.read == true && expireStartDate == null) {
          Log.w(TAG, ExportOddities.incomingMessageWasReadButTimerNotStarted(record.dateSent))
          expireStartDate = record.dateReceived
        }
      }
    }
  }

  if (!MessageTypes.isExpirationTimerUpdate(record.type) && builder.expiresInMs != null) {
    if (exportState.backupMode.isPlaintextExport) {
      Log.w(TAG, ExportSkips.messageExpiresTooSoon(record.dateSent))
      return null
    }

    if (builder.expireStartDate != null) {
      val cutoffDuration = ChatItemArchiveExporter.EXPIRATION_CUTOFF.inWholeMilliseconds
      val expiresAt = builder.expireStartDate!! + builder.expiresInMs!!
      val threshold = if (exportState.backupMode.isLinkAndSync) backupStartTime else backupStartTime + cutoffDuration

      if (expiresAt < threshold || (builder.expiresInMs!! <= cutoffDuration && !exportState.backupMode.isLinkAndSync)) {
        Log.w(TAG, ExportSkips.messageExpiresTooSoon(record.dateSent))
        return null
      }
    }
  }

  if (builder.expireStartDate != null && builder.expiresInMs == null) {
    builder.expireStartDate = null
  }

  return builder
}

private fun BackupMessageRecord.toRemoteProfileChangeUpdate(): ChatUpdateMessage? {
  val profileChangeDetails = this.messageExtras?.profileChangeDetails
    ?: Base64.decodeOrNull(this.body)?.let { ProfileChangeDetails.ADAPTER.decode(it) }

  return if (profileChangeDetails?.profileNameChange != null) {
    if (profileChangeDetails.profileNameChange.previous.isNotBlank() && profileChangeDetails.profileNameChange.newValue.isNotBlank()) {
      ChatUpdateMessage(profileChange = ProfileChangeChatUpdate(previousName = profileChangeDetails.profileNameChange.previous, newName = profileChangeDetails.profileNameChange.newValue))
    } else {
      Log.w(TAG, ExportSkips.emptyProfileNameChange(this.dateSent))
      null
    }
  } else if (profileChangeDetails?.learnedProfileName != null) {
    val e164 = profileChangeDetails.learnedProfileName.e164?.e164ToLong()
    val username = profileChangeDetails.learnedProfileName.username
    val sharedName = profileChangeDetails.learnedProfileName.sharedName
    if (e164 != null || username.isNotNullOrBlank() || sharedName.isNotNullOrBlank()) {
      ChatUpdateMessage(learnedProfileChange = LearnedProfileChatUpdate(e164 = e164, username = username, sharedName = sharedName))
    } else {
      Log.w(TAG, ExportSkips.emptyLearnedProfileChange(this.dateSent))
      null
    }
  } else {
    null
  }
}

private fun BackupMessageRecord.toRemoteSessionSwitchoverUpdate(sentTimestamp: Long): ChatUpdateMessage? {
  if (this.body == null) {
    return ChatUpdateMessage(sessionSwitchover = SessionSwitchoverChatUpdate())
  }

  return ChatUpdateMessage(
    sessionSwitchover = try {
      val event = SessionSwitchoverEvent.ADAPTER.decode(Base64.decodeOrThrow(this.body))
      val e164 = event.e164.e164ToLong() ?: return null.logW(TAG, ExportSkips.invalidE164InSessionSwitchover(sentTimestamp))
      SessionSwitchoverChatUpdate(e164)
    } catch (e: IOException) {
      null
    }
  )
}

private fun BackupMessageRecord.toRemoteThreadMergeUpdate(sentTimestamp: Long): ChatUpdateMessage? {
  if (this.body == null) {
    return null
  }

  try {
    val event = ThreadMergeEvent.ADAPTER.decode(Base64.decodeOrThrow(this.body))
    val e164 = event.previousE164.e164ToLong() ?: return null.logW(TAG, ExportSkips.invalidE164InThreadMerge(sentTimestamp))
    return ChatUpdateMessage(threadMerge = ThreadMergeChatUpdate(e164))
  } catch (_: IOException) {
    Log.w(TAG, ExportSkips.failedToParseThreadMergeEvent(sentTimestamp))
    return null
  }
}

private fun BackupMessageRecord.toRemoteGroupUpdate(): ChatUpdateMessage? {
  val groupChange = this.messageExtras?.gv2UpdateDescription?.groupChangeUpdate
  if (groupChange != null) {
    return ChatUpdateMessage(
      groupChange = groupChange
    )
  }

  body?.let { body ->
    return try {
      val decoded: ByteArray = Base64.decode(body)
      val context = DecryptedGroupV2Context.ADAPTER.decode(decoded)
      ChatUpdateMessage(
        groupChange = GroupsV2UpdateMessageConverter.translateDecryptedChange(selfIds = SignalStore.account.getServiceIds(), context)
      )
    } catch (e: IOException) {
      Log.w(TAG, ExportSkips.failedToParseGroupUpdate(this.dateSent), e)
      null
    }
  }

  return null
}

private fun BackupMessageRecord.toRemoteGroupUpdateFromGv1(exportState: ExportState): ChatUpdateMessage? {
  val aci = exportState.recipientIdToAci[this.fromRecipientId] ?: return null
  return ChatUpdateMessage(
    groupChange = GroupChangeChatUpdate(
      updates = listOf(
        GroupChangeChatUpdate.Update(
          genericGroupUpdate = GenericGroupUpdate(
            updaterAci = aci
          )
        )
      )
    )
  )
}

private fun BackupMessageRecord.toRemoteGroupExpireTimerUpdateFromGv1(exportState: ExportState): ChatUpdateMessage? {
  val updater = exportState.recipientIdToAci[this.fromRecipientId] ?: return null
  return ChatUpdateMessage(
    groupChange = GroupChangeChatUpdate(
      updates = listOf(
        GroupChangeChatUpdate.Update(
          groupExpirationTimerUpdate = GroupExpirationTimerUpdate(
            expiresInMs = this.expiresIn,
            updaterAci = updater
          )
        )
      )
    )
  )
}

private fun CallTable.Call.toRemoteCallUpdate(exportState: ExportState, messageRecord: BackupMessageRecord): ChatUpdateMessage? {
  return when (this.type) {
    CallTable.Type.GROUP_CALL -> {
      val groupCallUpdateDetails = GroupCallUpdateDetailsUtil.parse(messageRecord.body)

      ChatUpdateMessage(
        groupCall = GroupCall(
          callId = this.callId,
          state = when (this.event) {
            CallTable.Event.MISSED -> GroupCall.State.MISSED
            CallTable.Event.ONGOING -> GroupCall.State.GENERIC
            CallTable.Event.ACCEPTED -> GroupCall.State.ACCEPTED
            CallTable.Event.NOT_ACCEPTED -> GroupCall.State.GENERIC
            CallTable.Event.MISSED_NOTIFICATION_PROFILE -> GroupCall.State.MISSED_NOTIFICATION_PROFILE
            CallTable.Event.GENERIC_GROUP_CALL -> GroupCall.State.GENERIC
            CallTable.Event.JOINED -> GroupCall.State.JOINED
            CallTable.Event.RINGING -> GroupCall.State.RINGING
            CallTable.Event.DECLINED -> GroupCall.State.DECLINED
            CallTable.Event.OUTGOING_RING -> GroupCall.State.OUTGOING_RING
            CallTable.Event.DELETE -> return null
          },
          ringerRecipientId = this.ringerRecipient?.toLong()?.takeIf { exportState.recipientIdToAci[it] != null },
          startedCallRecipientId = groupCallUpdateDetails.startedCallUuid.takeIf { it.isNotEmpty() }?.let { exportState.aciToRecipientId[it] },
          startedCallTimestamp = this.timestamp.clampToValidBackupRange(),
          endedCallTimestamp = groupCallUpdateDetails.endedCallTimestamp.clampToValidBackupRange().takeIf { it > 0 },
          read = messageRecord.read
        )
      )
    }

    CallTable.Type.AUDIO_CALL,
    CallTable.Type.VIDEO_CALL -> {
      ChatUpdateMessage(
        individualCall = IndividualCall(
          callId = this.callId,
          type = if (this.type == CallTable.Type.VIDEO_CALL) IndividualCall.Type.VIDEO_CALL else IndividualCall.Type.AUDIO_CALL,
          direction = if (this.direction == CallTable.Direction.INCOMING) IndividualCall.Direction.INCOMING else IndividualCall.Direction.OUTGOING,
          state = when (this.event) {
            CallTable.Event.MISSED -> IndividualCall.State.MISSED
            CallTable.Event.MISSED_NOTIFICATION_PROFILE -> IndividualCall.State.MISSED_NOTIFICATION_PROFILE
            CallTable.Event.ACCEPTED -> IndividualCall.State.ACCEPTED
            CallTable.Event.NOT_ACCEPTED -> IndividualCall.State.NOT_ACCEPTED
            CallTable.Event.ONGOING -> IndividualCall.State.ACCEPTED
            CallTable.Event.DELETE -> return null
            // Past bugs have caused some calls to have group event state (all below), map to 1:1 as best effort
            CallTable.Event.JOINED -> IndividualCall.State.ACCEPTED
            CallTable.Event.DECLINED -> IndividualCall.State.NOT_ACCEPTED
            CallTable.Event.GENERIC_GROUP_CALL,
            CallTable.Event.RINGING,
            CallTable.Event.OUTGOING_RING -> {
              Log.w(TAG, ExportSkips.individualCallStateNotMappable(messageRecord.dateSent, this.event))
              return null
            }
          },
          startedCallTimestamp = this.timestamp.clampToValidBackupRange(),
          read = this.read
        )
      )
    }

    CallTable.Type.AD_HOC_CALL -> throw IllegalArgumentException("AdHoc calls are not update messages!")
  }
}

private fun BackupMessageRecord.toRemotePaymentNotificationUpdate(db: SignalDatabase): PaymentNotification {
  val paymentUuid = UuidUtil.parseOrNull(this.body)
  val payment = if (paymentUuid != null) {
    db.paymentTable.getPayment(paymentUuid)
  } else {
    null
  }

  return if (payment == null) {
    PaymentNotification()
  } else {
    PaymentNotification(
      amountMob = payment.amount.requireMobileCoin().amountDecimalString,
      feeMob = payment.fee.requireMobileCoin().amountDecimalString,
      note = payment.note.takeUnless { it.isEmpty() },
      transactionDetails = payment.toRemoteTransactionDetails()
    )
  }
}

private fun BackupMessageRecord.toRemotePollTerminateUpdate(): PollTerminateUpdate? {
  val pollTerminate = this.messageExtras?.pollTerminate ?: return null
  return PollTerminateUpdate(
    targetSentTimestamp = pollTerminate.targetTimestamp,
    question = pollTerminate.question
  )
}

private fun BackupMessageRecord.toPinDetails(): ChatItem.PinDetails? {
  return if (this.pinnedAt == 0L || this.pinnedUntil == 0L) {
    null
  } else {
    ChatItem.PinDetails(
      pinnedAtTimestamp = this.pinnedAt,
      pinExpiresAtTimestamp = this.pinnedUntil.takeIf { it != MessageTable.PIN_FOREVER },
      pinNeverExpires = (this.pinnedUntil == MessageTable.PIN_FOREVER).takeIf { it }
    )
  }
}

private fun BackupMessageRecord.toRemotePinMessageUpdate(exportState: ExportState): PinMessageUpdate? {
  val pinMessage = this.messageExtras?.pinnedMessage ?: return null
  val authorId = exportState.aciToRecipientId[ServiceId.ACI.parseOrNull(pinMessage.targetAuthorAci).toString()] ?: return null
  return PinMessageUpdate(
    targetSentTimestamp = pinMessage.targetTimestamp,
    authorId = authorId
  )
}

private fun BackupMessageRecord.toRemoteSharedContact(attachments: List<DatabaseAttachment>?): Contact? {
  if (this.sharedContacts.isNullOrEmpty()) {
    return null
  }

  val attachmentIdMap: Map<AttachmentId, DatabaseAttachment> = attachments?.associateBy { it.attachmentId } ?: emptyMap()

  return try {
    val jsonContacts = JSONArray(sharedContacts)
    if (jsonContacts.length() == 0) {
      return null
    }

    val contact: Contact = Contact.deserialize(jsonContacts.getJSONObject(0).toString())

    return if (contact.avatar != null && contact.avatar!!.attachmentId != null) {
      val attachment = attachmentIdMap[contact.avatar!!.attachmentId]

      val updatedAvatar = Contact.Avatar(
        contact.avatar!!.attachmentId,
        attachment,
        contact.avatar!!.isProfile
      )

      Contact(contact, updatedAvatar)
    } else {
      contact
    }
  } catch (e: JSONException) {
    Log.w(TAG, ExportSkips.failedToParseSharedContact(this.dateSent), e)
    null
  } catch (e: IOException) {
    Log.w(TAG, ExportSkips.failedToParseSharedContact(this.dateSent), e)
    null
  }
}

private fun BackupMessageRecord.toRemoteLinkPreviews(attachments: List<DatabaseAttachment>?): List<LinkPreview> {
  if (linkPreview.isNullOrEmpty()) {
    return emptyList()
  }
  val attachmentIdMap: Map<AttachmentId, DatabaseAttachment> = attachments?.associateBy { it.attachmentId } ?: emptyMap()

  try {
    val previews: MutableList<LinkPreview> = LinkedList()
    val jsonPreviews = JSONArray(linkPreview)

    for (i in 0 until jsonPreviews.length()) {
      val preview = LinkPreview.deserialize(jsonPreviews.getJSONObject(i).toString())

      if (preview.attachmentId != null) {
        val attachment = attachmentIdMap[preview.attachmentId]

        if (attachment != null) {
          previews += LinkPreview(preview.url, preview.title, preview.description, preview.date.clampToValidBackupRange(), attachment)
        } else {
          previews += preview
        }
      } else {
        previews += preview
      }
    }

    return previews
  } catch (e: JSONException) {
    Log.w(TAG, ExportOddities.failedToParseLinkPreview(this.dateSent), e)
  } catch (e: IOException) {
    Log.w(TAG, ExportOddities.failedToParseLinkPreview(this.dateSent), e)
  }

  return emptyList()
}

private fun LinkPreview.toRemoteLinkPreview(backupMode: BackupMode): org.signal.archive.proto.LinkPreview {
  return org.signal.archive.proto.LinkPreview(
    url = url,
    title = title.nullIfEmpty(),
    image = (thumbnail.orNull() as? DatabaseAttachment)?.toRemoteMessageAttachment(backupMode = backupMode)?.pointer,
    description = description.nullIfEmpty(),
    date = date.clampToValidBackupRange()
  )
}

private fun BackupMessageRecord.toRemoteViewOnceMessage(exportState: ExportState, reactionRecords: List<ReactionRecord>?, attachments: List<DatabaseAttachment>?): ViewOnceMessage {
  val attachment: MessageAttachment? = if (exportState.backupMode.isLinkAndSync) {
    attachments
      ?.firstOrNull()
      ?.takeUnless { !it.hasData && it.size == 0L && it.remoteDigest == null && it.width == 0 && it.height == 0 && it.blurHash == null }
      ?.toRemoteMessageAttachment(backupMode = exportState.backupMode)
  } else {
    null
  }

  return ViewOnceMessage(
    attachment = attachment,
    reactions = reactionRecords.toRemote(exportState)
  )
}

private fun BackupMessageRecord.toRemoteContactMessage(reactionRecords: List<ReactionRecord>?, attachments: List<DatabaseAttachment>?, exportState: ExportState): ContactMessage? {
  val sharedContact = toRemoteSharedContact(attachments) ?: return null

  return ContactMessage(
    contact = ContactAttachment(
      name = sharedContact.name.toRemote(),
      avatar = (sharedContact.avatar?.attachment as? DatabaseAttachment)?.toRemoteMessageAttachment(backupMode = exportState.backupMode)?.pointer,
      organization = sharedContact.organization ?: "",
      number = sharedContact.phoneNumbers.mapNotNull { phone ->
        ContactAttachment.Phone(
          value_ = phone.number,
          type = phone.type.toRemote(),
          label = phone.label ?: ""
        ).takeUnless { it.value_.isBlank() }
      },
      email = sharedContact.emails.mapNotNull { email ->
        ContactAttachment.Email(
          value_ = email.email,
          label = email.label ?: "",
          type = email.type.toRemote()
        ).takeUnless { it.value_.isBlank() }
      },
      address = sharedContact.postalAddresses.mapNotNull { address ->
        ContactAttachment.PostalAddress(
          type = address.type.toRemote(),
          label = address.label ?: "",
          street = address.street ?: "",
          pobox = address.poBox ?: "",
          neighborhood = address.neighborhood ?: "",
          city = address.city ?: "",
          region = address.region ?: "",
          postcode = address.postalCode ?: "",
          country = address.country ?: ""
        ).takeUnless { it.street.isBlank() && it.pobox.isBlank() && it.neighborhood.isBlank() && it.city.isBlank() && it.region.isBlank() && it.postcode.isBlank() && it.country.isBlank() }
      },
      aci = ServiceId.ACI.parseOrNull(sharedContact.aci)?.takeIf { it.isValid }?.toByteString() ?: ByteString.EMPTY,
      nickname = sharedContact.nickname.toRemote(),
      note = sharedContact.note ?: ""
    ),
    reactions = reactionRecords.toRemote(exportState)
  )
}

private fun Contact.SignalNickname?.toRemote(): ContactAttachment.SignalNickname? {
  if (this == null || this.isEmpty) {
    return null
  }

  return ContactAttachment.SignalNickname(
    given = this.given ?: "",
    family = this.family ?: ""
  )
}

private fun Contact.Name.toRemote(): ContactAttachment.Name? {
  if (givenName.isNullOrEmpty() &&
    familyName.isNullOrEmpty() &&
    prefix.isNullOrEmpty() &&
    suffix.isNullOrEmpty() &&
    middleName.isNullOrEmpty() &&
    nickname.isNullOrEmpty()
  ) {
    return null
  }

  return ContactAttachment.Name(
    givenName = givenName ?: "",
    familyName = familyName ?: "",
    prefix = prefix ?: "",
    suffix = suffix ?: "",
    middleName = middleName ?: "",
    nickname = nickname ?: ""
  )
}

private fun Contact.Phone.Type.toRemote(): ContactAttachment.Phone.Type {
  return when (this) {
    Contact.Phone.Type.HOME -> ContactAttachment.Phone.Type.HOME
    Contact.Phone.Type.MOBILE -> ContactAttachment.Phone.Type.MOBILE
    Contact.Phone.Type.WORK -> ContactAttachment.Phone.Type.WORK
    Contact.Phone.Type.CUSTOM -> ContactAttachment.Phone.Type.CUSTOM
  }
}

private fun Contact.Email.Type.toRemote(): ContactAttachment.Email.Type {
  return when (this) {
    Contact.Email.Type.HOME -> ContactAttachment.Email.Type.HOME
    Contact.Email.Type.MOBILE -> ContactAttachment.Email.Type.MOBILE
    Contact.Email.Type.WORK -> ContactAttachment.Email.Type.WORK
    Contact.Email.Type.CUSTOM -> ContactAttachment.Email.Type.CUSTOM
  }
}

private fun Contact.PostalAddress.Type.toRemote(): ContactAttachment.PostalAddress.Type {
  return when (this) {
    Contact.PostalAddress.Type.HOME -> ContactAttachment.PostalAddress.Type.HOME
    Contact.PostalAddress.Type.WORK -> ContactAttachment.PostalAddress.Type.WORK
    Contact.PostalAddress.Type.CUSTOM -> ContactAttachment.PostalAddress.Type.CUSTOM
  }
}

private fun BackupMessageRecord.toRemoteDirectStoryReplyMessage(reactionRecords: List<ReactionRecord>?, attachments: List<DatabaseAttachment>?, exportState: ExportState): DirectStoryReplyMessage? {
  if (this.body.isNullOrBlank()) {
    Log.w(TAG, ExportSkips.directStoryReplyHasNoBody(this.dateSent))
    return null
  }

  val isReaction = MessageTypes.isStoryReaction(this.type)

  val (bodyText, longTextAttachment) = this.getBodyText(attachments)

  return DirectStoryReplyMessage(
    emoji = if (isReaction) {
      this.body
    } else {
      null
    },
    textReply = if (!isReaction) {
      DirectStoryReplyMessage.TextReply(
        text = Text(
          body = bodyText,
          bodyRanges = this.bodyRanges?.toRemoteBodyRanges(this.dateSent) ?: emptyList()
        ),
        longText = longTextAttachment?.toRemoteFilePointer(backupMode = exportState.backupMode)
      )
    } else {
      null
    },
    reactions = reactionRecords.toRemote(exportState)
  )
}

private fun BackupMessageRecord.toRemoteStandardMessage(exportState: ExportState, chatItemAuthorId: Long, reactionRecords: List<ReactionRecord>?, mentions: List<Mention>?, attachments: List<DatabaseAttachment>?): StandardMessage {
  val linkPreviews = this.toRemoteLinkPreviews(attachments)
  val linkPreviewAttachments = linkPreviews.mapNotNull { it.thumbnail.orElse(null) }.toSet()
  val quotedAttachments = attachments?.filter { it.quote } ?: emptyList()
  val messageAttachments = attachments
    ?.filterNot { it.quote }
    ?.filterNot { linkPreviewAttachments.contains(it) }
    ?.filterNot { MediaUtil.isLongTextType(it.contentType) }
    ?: emptyList()
  val hasVoiceNote = messageAttachments.any { it.voiceNote }

  val (bodyText, longTextAttachment) = this.getBodyText(attachments)

  val text = bodyText.nullIfBlank()?.let {
    Text(
      body = it,
      bodyRanges = (this.bodyRanges?.toRemoteBodyRanges(this.dateSent) ?: emptyList()) + (mentions?.toRemoteBodyRanges(exportState) ?: emptyList())
    )
  }

  return StandardMessage(
    quote = this.toRemoteQuote(exportState, chatItemAuthorId, quotedAttachments),
    text = text.takeUnless { hasVoiceNote },
    attachments = messageAttachments.toRemoteAttachments(exportState.backupMode).withFixedVoiceNotes(textPresent = text != null || longTextAttachment != null),
    linkPreview = linkPreviews.map { it.toRemoteLinkPreview(exportState.backupMode) },
    longText = longTextAttachment?.toRemoteFilePointer(backupMode = exportState.backupMode),
    reactions = reactionRecords.toRemote(exportState)
  )
}

/**
 * Retrieves the body text, reading from a long text attachment if necessary. Will return an optional [DatabaseAttachment] that, if present, indicates that
 * you should set it as the value for [StandardMessage.longText].
 */
private fun BackupMessageRecord.getBodyText(attachments: List<DatabaseAttachment>?): Pair<String, DatabaseAttachment?> {
  val longTextAttachment = attachments?.firstOrNull { it.contentType == "text/x-signal-plain" && !it.quote }
  if (longTextAttachment == null) {
    return this.body.emptyIfNull() to null
  }

  if (longTextAttachment.uri == null || longTextAttachment.transferState != AttachmentTable.TRANSFER_PROGRESS_DONE) {
    Log.w(TAG, ExportOddities.undownloadedLongTextAttachment(this.dateSent))
    val body = StringUtil.trimToFit(this.body.emptyIfNull(), MAX_INLINED_BODY_SIZE_WITH_LONG_ATTACHMENT_POINTER)
    return body to longTextAttachment.takeUnless { body.isBlank() }
  }

  val longText = try {
    PartAuthority.getAttachmentStream(AppDependencies.application, longTextAttachment.uri!!)?.readFully()?.toString(Charsets.UTF_8)
  } catch (e: IOException) {
    Log.w(TAG, ExportOddities.unreadableLongTextAttachment(this.dateSent))
    return this.body.emptyIfNull() to null
  }

  if (longText == null) {
    Log.w(TAG, ExportOddities.unopenableLongTextAttachment(this.dateSent))
    val body = StringUtil.trimToFit(this.body.emptyIfNull(), MAX_INLINED_BODY_SIZE_WITH_LONG_ATTACHMENT_POINTER)
    return body to longTextAttachment.takeUnless { body.isBlank() }
  }

  val trimmed = StringUtil.trimToFit(longText, MAX_INLINED_BODY_SIZE)
  if (trimmed.length != longText.length) {
    Log.w(TAG, ExportOddities.bodyGreaterThanMaxLength(this.dateSent, longText.length))
  }

  return trimmed to null
}

@VisibleForTesting
internal fun BackupMessageRecord.toRemoteQuote(exportState: ExportState, chatItemAuthorId: Long, attachments: List<DatabaseAttachment>? = null): Quote? {
  if (this.quoteTargetSentTimestamp == MessageTable.QUOTE_NOT_PRESENT_ID || this.quoteAuthor <= 0 || exportState.groupRecipientIds.contains(this.quoteAuthor)) {
    return null
  }

  if (!exportState.recipientIds.contains(this.quoteAuthor)) {
    Log.w(TAG, ExportOddities.quoteAuthorNotFound(this.dateSent))
    return null
  }

  if (exportState.recipientIdToAci[this.quoteAuthor] == null && exportState.recipientIdToE164[this.quoteAuthor] == null) {
    Log.w(TAG, ExportOddities.quoteAuthorHasNoAciOrE164(this.dateSent))
    return null
  }

  val localType = QuoteModel.Type.fromCode(this.quoteType)
  val remoteType = when (localType) {
    QuoteModel.Type.NORMAL -> {
      if (attachments?.any { it.quoteTargetContentType == MediaUtil.VIEW_ONCE } == true) {
        Quote.Type.VIEW_ONCE
      } else {
        Quote.Type.NORMAL
      }
    }
    QuoteModel.Type.GIFT_BADGE -> Quote.Type.GIFT_BADGE
    QuoteModel.Type.POLL -> Quote.Type.POLL
  }

  val bodyRanges = this.quoteBodyRanges?.toRemoteBodyRanges(dateSent) ?: emptyList()
  val trimmedQuoteBody = StringUtil.trimToFit(this.quoteBody, MAX_INLINED_QUOTE_BODY_SIZE)
  val body = trimmedQuoteBody.takeUnless { it.isBlank() }?.let { body ->
    Text(
      body = body,
      bodyRanges = bodyRanges
    )
  }
  val attachments = if (remoteType == Quote.Type.VIEW_ONCE) {
    emptyList()
  } else {
    attachments?.toRemoteQuoteAttachments(exportState.backupMode) ?: emptyList()
  }

  if (remoteType == Quote.Type.NORMAL && body == null && attachments.isEmpty()) {
    Log.w(TAG, ExportOddities.emptyQuote(this.dateSent))
    return null
  }

  val privateReplyExport = this.toPrivateReplyExport(exportState, chatItemAuthorId)
  if (privateReplyExport == PrivateReplyExport.Dropped) {
    return null
  }

  val isTargetExported = this.quoteMissingState == QuoteMissingState.None && privateReplyExport != PrivateReplyExport.UnknownGroup

  return Quote(
    targetSentTimestamp = this.quoteTargetSentTimestamp.takeIf { isTargetExported && it != MessageTable.QUOTE_TARGET_MISSING_ID }?.clampToValidBackupRange(),
    authorId = this.quoteAuthor,
    text = body,
    attachments = attachments,
    type = remoteType,
    unknownPrivateReply = if (privateReplyExport == PrivateReplyExport.UnknownGroup) true else null,
    privateReplyGroupRecipientId = (privateReplyExport as? PrivateReplyExport.KnownGroup)?.groupRecipientId
  )
}

private fun BackupMessageRecord.toPrivateReplyExport(exportState: ExportState, chatItemAuthorId: Long): PrivateReplyExport {
  val quoteGroupRecipientId = this.quoteGroupRecipientId
  val isGroupMissing = this.quoteMissingState == QuoteMissingState.OriginalAndGroup

  if (quoteGroupRecipientId == null && !isGroupMissing) {
    return PrivateReplyExport.None
  }

  val selfRecipientId = exportState.selfRecipientId.toLong()
  val threadRecipientId = exportState.threadIdToRecipientId[this.threadId]
  if (threadRecipientId == null || threadRecipientId !in exportState.contactRecipientIds || threadRecipientId == selfRecipientId || threadRecipientId == exportState.releaseNoteRecipientId) {
    Log.w(TAG, ExportOddities.privateReplyNotInContactChat(this.dateSent))
    return PrivateReplyExport.Dropped
  }

  val expectedQuoteAuthor = if (chatItemAuthorId == selfRecipientId) threadRecipientId else selfRecipientId
  if (this.quoteAuthor != expectedQuoteAuthor) {
    Log.w(TAG, ExportOddities.privateReplyQuoteAuthorMismatch(this.dateSent))
    return PrivateReplyExport.Dropped
  }

  if (quoteGroupRecipientId == null) {
    return PrivateReplyExport.UnknownGroup
  }

  if (quoteGroupRecipientId !in exportState.groupRecipientIds) {
    Log.w(TAG, ExportOddities.privateReplyGroupNotExported(this.dateSent))
    return PrivateReplyExport.UnknownGroup
  }

  return PrivateReplyExport.KnownGroup(quoteGroupRecipientId)
}

private fun BackupMessageRecord.toRemoteGiftBadgeUpdate(): BackupGiftBadge? {
  val giftBadge = try {
    GiftBadge.ADAPTER.decode(Base64.decode(this.body ?: ""))
  } catch (e: IOException) {
    Log.w(TAG, ExportSkips.failedToParseGiftBadge(this.dateSent), e)
    return null
  }

  val backupGiftBadge = giftBadge.toBackupGiftBadgeOrNull()
  if (backupGiftBadge == null) {
    Log.w(TAG, ExportSkips.invalidGiftBadgeReceiptCredentialPresentation(this.dateSent))
  }

  return backupGiftBadge
}

/**
 * Returns null if the redemption token is not a valid [ReceiptCredentialPresentation]. Failed gift badges are exported
 * with an empty presentation, as required by the backup spec.
 */
@VisibleForTesting
internal fun GiftBadge.toBackupGiftBadgeOrNull(): BackupGiftBadge? {
  val state = when (redemptionState) {
    GiftBadge.RedemptionState.REDEEMED -> {
      BackupGiftBadge.State.REDEEMED
    }
    GiftBadge.RedemptionState.PENDING -> {
      BackupGiftBadge.State.UNOPENED
    }
    GiftBadge.RedemptionState.STARTED -> {
      BackupGiftBadge.State.OPENED
    }
    GiftBadge.RedemptionState.FAILED -> {
      return BackupGiftBadge(receiptCredentialPresentation = ByteString.EMPTY, state = BackupGiftBadge.State.FAILED)
    }
  }

  try {
    ReceiptCredentialPresentation(redemptionToken.toByteArray())
  } catch (e: InvalidInputException) {
    return null
  }

  return BackupGiftBadge(receiptCredentialPresentation = redemptionToken, state = state)
}

private fun PollRecord.toRemotePollMessage(reactionRecords: List<ReactionRecord>?, exportState: ExportState): Poll {
  return Poll(
    question = this.question,
    allowMultiple = this.allowMultipleVotes,
    hasEnded = this.hasEnded,
    options = this.pollOptions.map { option ->
      Poll.PollOption(
        option = option.text,
        votes = option.voters.map { voter ->
          Poll.PollOption.PollVote(
            voterId = voter.id,
            voteCount = voter.voteCount
          )
        }
      )
    },
    reactions = reactionRecords.toRemote(exportState)
  )
}

private fun DatabaseAttachment.toRemoteStickerMessage(sentTimestamp: Long, reactions: List<ReactionRecord>?, exportState: ExportState): StickerMessage? {
  val stickerLocator = this.stickerLocator!!

  val packId = try {
    Hex.fromStringCondensed(stickerLocator.packId).takeIf { it.size == 16 } ?: throw IOException("Incorrect length!")
  } catch (e: IOException) {
    Log.w(TAG, ExportSkips.invalidChatItemStickerPackId(sentTimestamp), e)
    return null
  }

  val packKey = try {
    Hex.fromStringCondensed(stickerLocator.packKey).takeIf { it.size == 32 } ?: throw IOException("Incorrect length!")
  } catch (e: IOException) {
    Log.w(TAG, ExportSkips.invalidChatItemStickerPackKey(sentTimestamp), e)
    return null
  }

  return StickerMessage(
    sticker = Sticker(
      packId = packId.toByteString(),
      packKey = packKey.toByteString(),
      stickerId = stickerLocator.stickerId,
      emoji = stickerLocator.emoji,
      data_ = this.toRemoteMessageAttachment(backupMode = exportState.backupMode).pointer
    ),
    reactions = reactions.toRemote(exportState)
  )
}

private fun List<DatabaseAttachment>.toRemoteQuoteAttachments(backupMode: BackupMode): List<Quote.QuotedAttachment> {
  return this.map { attachment ->
    Quote.QuotedAttachment(
      contentType = attachment.quoteTargetContentType,
      fileName = attachment.fileName,
      thumbnail = attachment.toRemoteMessageAttachment(
        backupMode = backupMode,
        flagOverride = MessageAttachment.Flag.NONE,
        contentTypeOverride = attachment.contentType
      )
    )
  }
}

private fun DatabaseAttachment.toRemoteMessageAttachment(backupMode: BackupMode, flagOverride: MessageAttachment.Flag? = null, contentTypeOverride: String? = null): MessageAttachment {
  val pointer = this.toRemoteFilePointer(contentTypeOverride, backupMode)
  return MessageAttachment(
    pointer = pointer,
    wasDownloaded = (this.transferState == AttachmentTable.TRANSFER_PROGRESS_DONE || this.transferState == AttachmentTable.TRANSFER_NEEDS_RESTORE) && pointer.locatorInfo?.plaintextHash != null,
    flag = if (flagOverride != null) {
      flagOverride
    } else if (this.voiceNote) {
      MessageAttachment.Flag.VOICE_MESSAGE
    } else if (this.videoGif) {
      MessageAttachment.Flag.GIF
    } else if (this.borderless) {
      MessageAttachment.Flag.BORDERLESS
    } else {
      MessageAttachment.Flag.NONE
    },
    clientUuid = this.uuid?.let { UuidUtil.toByteString(uuid) }
  )
}

private fun List<DatabaseAttachment>.toRemoteAttachments(backupMode: BackupMode): List<MessageAttachment> {
  return this.map { attachment ->
    attachment.toRemoteMessageAttachment(backupMode = backupMode)
  }
}

private fun PaymentTable.PaymentTransaction.toRemoteTransactionDetails(): PaymentNotification.TransactionDetails {
  if (this.failureReason != null || this.state == State.FAILED) {
    return PaymentNotification.TransactionDetails(failedTransaction = PaymentNotification.TransactionDetails.FailedTransaction(reason = this.failureReason.toRemote()))
  }

  return PaymentNotification.TransactionDetails(
    transaction = PaymentNotification.TransactionDetails.Transaction(
      status = this.state.toRemote(),
      timestamp = this.timestamp.clampToValidBackupRange(),
      blockIndex = this.blockIndex,
      blockTimestamp = this.blockTimestamp.clampToValidBackupRange(),
      mobileCoinIdentification = this.paymentMetaData.mobileCoinTxoIdentification?.let {
        PaymentNotification.TransactionDetails.MobileCoinTxoIdentification(
          publicKey = it.publicKey.takeIf { this.direction.isReceived } ?: emptyList(),
          keyImages = it.keyImages.takeIf { this.direction.isSent } ?: emptyList()
        )
      },
      transaction = this.transaction?.toByteString(),
      receipt = this.receipt?.toByteString()
    )
  )
}

private fun State.toRemote(): PaymentNotification.TransactionDetails.Transaction.Status {
  return when (this) {
    State.INITIAL -> PaymentNotification.TransactionDetails.Transaction.Status.INITIAL
    State.SUBMITTED -> PaymentNotification.TransactionDetails.Transaction.Status.SUBMITTED
    State.SUCCESSFUL -> PaymentNotification.TransactionDetails.Transaction.Status.SUCCESSFUL
    State.FAILED -> throw IllegalArgumentException("state cannot be failed")
  }
}

private fun FailureReason?.toRemote(): PaymentNotification.TransactionDetails.FailedTransaction.FailureReason {
  return when (this) {
    FailureReason.UNKNOWN -> PaymentNotification.TransactionDetails.FailedTransaction.FailureReason.GENERIC
    FailureReason.INSUFFICIENT_FUNDS -> PaymentNotification.TransactionDetails.FailedTransaction.FailureReason.INSUFFICIENT_FUNDS
    FailureReason.NETWORK -> PaymentNotification.TransactionDetails.FailedTransaction.FailureReason.NETWORK
    else -> PaymentNotification.TransactionDetails.FailedTransaction.FailureReason.GENERIC
  }
}

private fun List<Mention>.toRemoteBodyRanges(exportState: ExportState): List<BackupBodyRange> {
  return this.mapNotNull {
    val aci = exportState.recipientIdToAci[it.recipientId.toLong()] ?: return@mapNotNull null
    BackupBodyRange(
      start = it.start,
      length = it.length,
      mentionAci = aci
    )
  }
}

private fun ByteArray.toRemoteBodyRanges(dateSent: Long): List<BackupBodyRange> {
  val decoded: BodyRangeList = try {
    BodyRangeList.ADAPTER.decode(this)
  } catch (e: IOException) {
    Log.w(TAG, ExportOddities.failedToParseBodyRangeList(dateSent), e)
    return emptyList()
  }

  return decoded.ranges.mapNotNull { range ->
    val mention = range.mentionUuid?.let { UuidUtil.parseOrNull(it) }?.toByteArray()?.toByteString()?.takeIf { it.isNotEmpty() }
    val style = if (mention == null) {
      range.style?.toRemote()
    } else {
      null
    }

    if (mention == null && style == null) {
      return@mapNotNull null
    }

    BackupBodyRange(
      start = range.start,
      length = range.length,
      mentionAci = mention,
      style = style
    )
  }
}

private fun BodyRangeList.BodyRange.Style.toRemote(): BackupBodyRange.Style {
  return when (this) {
    BodyRangeList.BodyRange.Style.BOLD -> BackupBodyRange.Style.BOLD
    BodyRangeList.BodyRange.Style.ITALIC -> BackupBodyRange.Style.ITALIC
    BodyRangeList.BodyRange.Style.STRIKETHROUGH -> BackupBodyRange.Style.STRIKETHROUGH
    BodyRangeList.BodyRange.Style.MONOSPACE -> BackupBodyRange.Style.MONOSPACE
    BodyRangeList.BodyRange.Style.SPOILER -> BackupBodyRange.Style.SPOILER
  }
}

private fun List<ReactionRecord>?.toRemote(exportState: ExportState): List<Reaction> {
  return this
    ?.mapNotNull {
      if (!it.author.hasAciOrE164(exportState)) {
        return@mapNotNull null
      }

      Reaction(
        emoji = it.emoji,
        authorId = it.author.toLong(),
        sentTimestamp = it.dateSent.clampToValidBackupRange(),
        sortOrder = it.dateReceived
      )
    } ?: emptyList()
}

private fun BackupMessageRecord.toRemoteSendStatus(isGroupThread: Boolean, groupReceipts: List<GroupReceiptTable.GroupReceiptInfo>?, exportState: ExportState): List<SendStatus> {
  if (isGroupThread || !groupReceipts.isNullOrEmpty()) {
    return groupReceipts.toRemoteSendStatus(this, this.networkFailureRecipientIds, this.identityMismatchRecipientIds, exportState)
  }

  if (!exportState.recipientIds.contains(this.toRecipientId)) {
    return emptyList()
  }

  if (this.toRecipientId == exportState.releaseNoteRecipientId) {
    return emptyList()
  }

  val statusBuilder = SendStatus.Builder()
    .recipientId(this.toRecipientId)
    .timestamp(max(this.receiptTimestamp, 0))

  when {
    this.identityMismatchRecipientIds.contains(this.toRecipientId) -> {
      statusBuilder.failed = SendStatus.Failed(
        reason = SendStatus.Failed.FailureReason.IDENTITY_KEY_MISMATCH
      )
    }
    this.networkFailureRecipientIds.contains(this.toRecipientId) -> {
      statusBuilder.failed = SendStatus.Failed(
        reason = SendStatus.Failed.FailureReason.NETWORK
      )
    }
    this.viewed -> {
      statusBuilder.viewed = SendStatus.Viewed(
        sealedSender = this.sealedSender
      )
    }
    this.hasReadReceipt -> {
      statusBuilder.read = SendStatus.Read(
        sealedSender = this.sealedSender
      )
    }
    this.hasDeliveryReceipt -> {
      statusBuilder.delivered = SendStatus.Delivered(
        sealedSender = this.sealedSender
      )
    }
    this.baseType == MessageTypes.BASE_SENT_FAILED_TYPE -> {
      statusBuilder.failed = SendStatus.Failed(
        reason = SendStatus.Failed.FailureReason.UNKNOWN
      )
    }
    this.baseType == MessageTypes.BASE_SENDING_SKIPPED_TYPE -> {
      statusBuilder.skipped = SendStatus.Skipped()
    }
    this.baseType == MessageTypes.BASE_SENT_TYPE -> {
      statusBuilder.sent = SendStatus.Sent(
        sealedSender = this.sealedSender
      )
    }
    else -> {
      statusBuilder.pending = SendStatus.Pending()
    }
  }

  return listOf(statusBuilder.build())
}

private fun List<GroupReceiptTable.GroupReceiptInfo>?.toRemoteSendStatus(messageRecord: BackupMessageRecord, networkFailureRecipientIds: Set<Long>, identityMismatchRecipientIds: Set<Long>, exportState: ExportState): List<SendStatus> {
  if (this == null) {
    return emptyList()
  }

  return this
    .filter { exportState.recipientIds.contains(it.recipientId.toLong()) }
    .filterNot { it.recipientId.toLong() == exportState.releaseNoteRecipientId }
    .map {
      val statusBuilder = SendStatus.Builder()
        .recipientId(it.recipientId.toLong())
        .timestamp(max(it.timestamp, 0))

      when {
        identityMismatchRecipientIds.contains(it.recipientId.toLong()) -> {
          statusBuilder.failed = SendStatus.Failed(
            reason = SendStatus.Failed.FailureReason.IDENTITY_KEY_MISMATCH
          )
        }
        MessageTypes.isFailedMessageType(messageRecord.type) && networkFailureRecipientIds.contains(it.recipientId.toLong()) -> {
          statusBuilder.failed = SendStatus.Failed(
            reason = SendStatus.Failed.FailureReason.NETWORK
          )
        }
        it.status == GroupReceiptTable.STATUS_FAILED -> {
          statusBuilder.failed = SendStatus.Failed(
            reason = SendStatus.Failed.FailureReason.UNKNOWN
          )
        }
        it.status == GroupReceiptTable.STATUS_UNKNOWN -> {
          if (MessageTypes.isPendingMessageType(messageRecord.type)) {
            statusBuilder.pending = SendStatus.Pending()
          } else {
            statusBuilder.skipped = SendStatus.Skipped()
          }
        }
        it.status == GroupReceiptTable.STATUS_UNDELIVERED -> {
          statusBuilder.sent = SendStatus.Sent(
            sealedSender = it.isUnidentified
          )
        }
        it.status == GroupReceiptTable.STATUS_DELIVERED -> {
          statusBuilder.delivered = SendStatus.Delivered(
            sealedSender = it.isUnidentified
          )
        }
        it.status == GroupReceiptTable.STATUS_READ -> {
          statusBuilder.read = SendStatus.Read(
            sealedSender = it.isUnidentified
          )
        }
        it.status == GroupReceiptTable.STATUS_VIEWED -> {
          statusBuilder.viewed = SendStatus.Viewed(
            sealedSender = it.isUnidentified
          )
        }
        it.status == GroupReceiptTable.STATUS_SKIPPED -> {
          statusBuilder.skipped = SendStatus.Skipped()
        }
        else -> {
          statusBuilder.pending = SendStatus.Pending()
        }
      }

      statusBuilder.build()
    }
}

private fun String?.parseNetworkFailures(): Set<Long> {
  if (this.isNullOrBlank()) {
    return emptySet()
  }

  return try {
    JsonUtils.fromJson(this, NetworkFailureSet::class.java).items.map { it.recipientId.toLong() }.toSet()
  } catch (e: IOException) {
    emptySet()
  }
}

private fun String?.parseIdentityMismatches(): Set<Long> {
  if (this.isNullOrBlank()) {
    return emptySet()
  }

  return try {
    JsonUtils.fromJson(this, IdentityKeyMismatchSet::class.java).items.map { it.recipientId.toLong() }.toSet()
  } catch (e: IOException) {
    emptySet()
  }
}

private fun ByteArray?.parseMessageExtras(): MessageExtras? {
  if (this == null) {
    return null
  }
  return try {
    MessageExtras.ADAPTER.decode(this)
  } catch (e: java.lang.Exception) {
    null
  }
}

private fun Long.isSmsType(): Boolean {
  if (MessageTypes.isSecureType(this)) {
    return false
  }

  if (MessageTypes.isCallLog(this)) {
    return false
  }

  return MessageTypes.isOutgoingMessageType(this) || MessageTypes.isInboxType(this)
}

private fun Long.isDirectionlessType(): Boolean {
  return MessageTypes.isCallLog(this) ||
    MessageTypes.isExpirationTimerUpdate(this) ||
    MessageTypes.isThreadMergeType(this) ||
    MessageTypes.isSessionSwitchoverType(this) ||
    MessageTypes.isProfileChange(this) ||
    MessageTypes.isJoinedType(this) ||
    MessageTypes.isIdentityUpdate(this) ||
    MessageTypes.isIdentityVerified(this) ||
    MessageTypes.isIdentityDefault(this) ||
    MessageTypes.isReleaseChannelDonationRequest(this) ||
    MessageTypes.isChangeNumber(this) ||
    MessageTypes.isEndSessionType(this) ||
    MessageTypes.isChatSessionRefresh(this) ||
    MessageTypes.isBadDecryptType(this) ||
    MessageTypes.isPaymentsActivated(this) ||
    MessageTypes.isPaymentsRequestToActivate(this) ||
    MessageTypes.isUnsupportedMessageType(this) ||
    MessageTypes.isReportedSpam(this) ||
    MessageTypes.isMessageRequestAccepted(this) ||
    MessageTypes.isBlocked(this) ||
    MessageTypes.isUnblocked(this) ||
    MessageTypes.isGroupCall(this) ||
    MessageTypes.isGroupUpdate(this) ||
    MessageTypes.isGroupV1MigrationEvent(this) ||
    MessageTypes.isGroupQuit(this) ||
    MessageTypes.isPollTerminate(this) ||
    MessageTypes.isPinnedMessageUpdate(this)
}

private fun Long.isIdentityVerifyType(): Boolean {
  return MessageTypes.isIdentityVerified(this) ||
    MessageTypes.isIdentityDefault(this)
}

private fun String.e164ToLong(): Long? {
  val fixed = if (this.startsWith("+")) {
    this.substring(1)
  } else {
    this
  }

  return fixed.toLongOrNull()?.takeIf { it > 0L }
}

private fun <T> ExecutorService.submitTyped(callable: Callable<T>): Future<T> {
  return this.submit(callable)
}

private fun ChatItem.validateChatItem(exportState: ExportState, selfRecipientId: RecipientId): ChatItem? {
  if (this.standardMessage == null &&
    this.contactMessage == null &&
    this.stickerMessage == null &&
    this.remoteDeletedMessage == null &&
    this.updateMessage == null &&
    this.paymentNotification == null &&
    this.giftBadge == null &&
    this.viewOnceMessage == null &&
    this.directStoryReplyMessage == null &&
    this.poll == null &&
    this.adminDeletedMessage == null
  ) {
    Log.w(TAG, ExportSkips.emptyChatItem(this.dateSent))
    return null
  }

  val validatedUpdateMessage = this.updateMessage
  if (validatedUpdateMessage != null && validatedUpdateMessage.isOnlyForIndividualChats() && exportState.threadIdToRecipientId[this.chatId] !in exportState.contactRecipientIds) {
    Log.w(TAG, ExportSkips.individualChatUpdateInWrongTypeOfChat(this.dateSent))
    return null
  }

  if (validatedUpdateMessage != null && validatedUpdateMessage.isOnlyForGroupChats() && exportState.threadIdToRecipientId[this.chatId] !in exportState.groupRecipientIds) {
    Log.w(TAG, ExportSkips.groupChatUpdateInWrongTypeOfChat(this.dateSent))
    return null
  }

  if (validatedUpdateMessage != null && validatedUpdateMessage.canOnlyBeAuthoredBySelf() && this.authorId != selfRecipientId.toLong()) {
    Log.w(TAG, ExportSkips.individualChatUpdateNotAuthoredBySelf(this.dateSent))
    return null
  }

  if (this.incoming != null && exportState.recipientIdToAci[this.authorId] == null && exportState.recipientIdToE164[this.authorId] == null) {
    Log.w(TAG, ExportSkips.incomingMessageAuthorDoesNotHaveAciOrE164(this.dateSent))
    return null
  }

  if (this.directionless != null && this.authorId != selfRecipientId.toLong() && exportState.recipientIdToAci[this.authorId] == null && exportState.recipientIdToE164[this.authorId] == null) {
    Log.w(TAG, ExportSkips.directionlessMessageAuthorDoesNotHaveAciOrE164(this.dateSent))
    return null
  }

  if (this.outgoing != null && exportState.releaseNoteRecipientId != null && exportState.threadIdToRecipientId[this.chatId] == exportState.releaseNoteRecipientId) {
    Log.w(TAG, ExportSkips.outgoingMessageToReleaseNotesChat(this.dateSent))
    return null
  }

  return this
}

private fun ChatUpdateMessage.isOnlyForIndividualChats(): Boolean {
  return this.simpleUpdate?.type == SimpleChatUpdate.Type.JOINED_SIGNAL ||
    this.simpleUpdate?.type == SimpleChatUpdate.Type.END_SESSION ||
    this.simpleUpdate?.type == SimpleChatUpdate.Type.CHAT_SESSION_REFRESH ||
    this.simpleUpdate?.type == SimpleChatUpdate.Type.PAYMENT_ACTIVATION_REQUEST ||
    this.simpleUpdate?.type == SimpleChatUpdate.Type.PAYMENTS_ACTIVATED ||
    this.sessionSwitchover != null ||
    this.threadMerge != null
}

private fun ChatUpdateMessage.isOnlyForGroupChats(): Boolean {
  return this.groupChange != null
}

private fun ChatUpdateMessage.canOnlyBeAuthoredBySelf(): Boolean {
  return this.simpleUpdate?.type == SimpleChatUpdate.Type.REPORTED_SPAM ||
    this.simpleUpdate?.type == SimpleChatUpdate.Type.MESSAGE_REQUEST_ACCEPTED ||
    this.simpleUpdate?.type == SimpleChatUpdate.Type.BLOCKED ||
    this.simpleUpdate?.type == SimpleChatUpdate.Type.UNBLOCKED
}

private fun List<ChatItem>.repairRevisions(current: ChatItem.Builder): List<ChatItem> {
  val authorFiltered = this.filter { it.authorId == current.authorId }
  if (authorFiltered.size != this.size) {
    Log.w(TAG, ExportOddities.mismatchedRevisionAuthor(current.dateSent))
  }

  return if (current.standardMessage != null) {
    val filtered = authorFiltered
      .filter { it.standardMessage != null }
      .map { it.withDowngradeVoiceNotes() }

    if (authorFiltered.size != filtered.size) {
      Log.w(TAG, ExportOddities.mismatchedRevisionHistory(current.dateSent))
    }

    filtered
  } else if (current.directStoryReplyMessage != null) {
    val filtered = authorFiltered.filter { it.directStoryReplyMessage != null }
    if (authorFiltered.size != filtered.size) {
      Log.w(TAG, ExportOddities.mismatchedRevisionHistory(current.dateSent))
    }
    filtered
  } else {
    Log.w(TAG, ExportOddities.revisionsOnUnexpectedMessageType(current.dateSent))
    emptyList()
  }
}

private fun Text?.isNullOrBlank(): Boolean {
  return this == null || this.body.isBlank()
}

private fun List<MessageAttachment>.withFixedVoiceNotes(textPresent: Boolean): List<MessageAttachment> {
  return this.map {
    if (textPresent && it.flag == MessageAttachment.Flag.VOICE_MESSAGE) {
      it.copy(flag = MessageAttachment.Flag.NONE)
    } else {
      it
    }
  }
}

private fun ChatItem.withDowngradeVoiceNotes(): ChatItem {
  val msg = this.standardMessage ?: return this

  if (msg.attachments.none { it.flag == MessageAttachment.Flag.VOICE_MESSAGE }) {
    return this
  }

  return this.copy(
    standardMessage = msg.copy(
      attachments = msg.attachments.map {
        if (it.flag == MessageAttachment.Flag.VOICE_MESSAGE) {
          it.copy(flag = MessageAttachment.Flag.NONE)
        } else {
          it
        }
      }
    )
  )
}

private fun ChatItem.Builder.authorIsAciContact(exportState: ExportState): Boolean {
  return exportState.recipientIdToAci[this.authorId] != null && this.authorId != exportState.selfRecipientId.toLong() && this.authorId != exportState.releaseNoteRecipientId
}

private fun RecipientId.hasAciOrE164(exportState: ExportState): Boolean {
  return exportState.recipientIdToAci[this.toLong()] != null || exportState.recipientIdToE164[this.toLong()] != null
}

private fun Cursor.toBackupMessageRecord(skipIds: Set<Long>, backupStartTime: Long): BackupMessageRecord? {
  val id = this.requireLong(MessageTable.ID)
  if (skipIds.contains(id)) {
    return null
  }

  val expiresIn = this.requireLong(MessageTable.EXPIRES_IN)
  val expireStarted = this.requireLong(MessageTable.EXPIRE_STARTED)
  val messageExtras = this.requireBlob(MessageTable.MESSAGE_EXTRAS)

  return BackupMessageRecord(
    id = id,
    dateSent = this.requireLong(MessageTable.DATE_SENT).clampToValidBackupRange(),
    dateReceived = this.requireLong(MessageTable.DATE_RECEIVED).clampToValidBackupRange(),
    dateServer = this.requireLong(MessageTable.DATE_SERVER).clampToValidBackupRange(),
    type = this.requireLong(MessageTable.TYPE),
    threadId = this.requireLong(MessageTable.THREAD_ID),
    body = this.requireString(MessageTable.BODY),
    bodyRanges = this.requireBlob(MessageTable.MESSAGE_RANGES),
    fromRecipientId = this.requireLong(MessageTable.FROM_RECIPIENT_ID),
    toRecipientId = this.requireLong(MessageTable.TO_RECIPIENT_ID),
    expiresIn = expiresIn,
    expireStarted = expireStarted,
    sealedSender = this.requireBoolean(MessageTable.UNIDENTIFIED),
    linkPreview = this.requireString(MessageTable.LINK_PREVIEWS),
    sharedContacts = this.requireString(MessageTable.SHARED_CONTACTS),
    quoteTargetSentTimestamp = this.requireLong(MessageTable.QUOTE_ID),
    quoteAuthor = this.requireLong(MessageTable.QUOTE_AUTHOR),
    quoteBody = this.requireString(MessageTable.QUOTE_BODY),
    quoteMissingState = QuoteMissingState.fromCode(this.requireInt(MessageTable.QUOTE_MISSING)),
    quoteBodyRanges = this.requireBlob(MessageTable.QUOTE_BODY_RANGES),
    quoteType = this.requireInt(MessageTable.QUOTE_TYPE),
    quoteGroupRecipientId = this.requireLongOrNull(MessageTable.QUOTE_GROUP_RECIPIENT_ID),
    originalMessageId = this.requireLongOrNull(MessageTable.ORIGINAL_MESSAGE_ID),
    latestRevisionId = this.requireLongOrNull(MessageTable.LATEST_REVISION_ID),
    hasDeliveryReceipt = this.requireBoolean(MessageTable.HAS_DELIVERY_RECEIPT),
    viewed = this.requireBoolean(MessageTable.VIEWED_COLUMN),
    hasReadReceipt = this.requireBoolean(MessageTable.HAS_READ_RECEIPT),
    read = this.requireBoolean(MessageTable.READ),
    receiptTimestamp = this.requireLong(MessageTable.RECEIPT_TIMESTAMP),
    networkFailureRecipientIds = this.requireString(MessageTable.NETWORK_FAILURES).parseNetworkFailures(),
    identityMismatchRecipientIds = this.requireString(MessageTable.MISMATCHED_IDENTITIES).parseIdentityMismatches(),
    baseType = this.requireLong(MessageTable.TYPE) and MessageTypes.BASE_TYPE_MASK,
    messageExtras = messageExtras.parseMessageExtras(),
    viewOnce = this.requireBoolean(MessageTable.VIEW_ONCE),
    parentStoryId = this.requireLong(MessageTable.PARENT_STORY_ID),
    pinnedAt = this.requireLong(MessageTable.PINNED_AT),
    pinnedUntil = this.requireLong(MessageTable.PINNED_UNTIL),
    deletedBy = this.requireLongOrNull(MessageTable.DELETED_BY),
    messageExtrasSize = messageExtras?.size ?: 0
  )
}

internal class BackupMessageRecord(
  val id: Long,
  val dateSent: Long,
  val dateReceived: Long,
  val dateServer: Long,
  val type: Long,
  val threadId: Long,
  val body: String?,
  val bodyRanges: ByteArray?,
  val fromRecipientId: Long,
  val toRecipientId: Long,
  val expiresIn: Long,
  val expireStarted: Long,
  val sealedSender: Boolean,
  val linkPreview: String?,
  val sharedContacts: String?,
  val quoteTargetSentTimestamp: Long,
  val quoteAuthor: Long,
  val quoteBody: String?,
  val quoteMissingState: QuoteMissingState,
  val quoteBodyRanges: ByteArray?,
  val quoteType: Int,
  val quoteGroupRecipientId: Long?,
  val originalMessageId: Long?,
  val parentStoryId: Long,
  val latestRevisionId: Long?,
  val hasDeliveryReceipt: Boolean,
  val hasReadReceipt: Boolean,
  val viewed: Boolean,
  val receiptTimestamp: Long,
  val read: Boolean,
  val networkFailureRecipientIds: Set<Long>,
  val identityMismatchRecipientIds: Set<Long>,
  val baseType: Long,
  val messageExtras: MessageExtras?,
  val viewOnce: Boolean,
  val pinnedAt: Long,
  val pinnedUntil: Long,
  val deletedBy: Long?,
  private val messageExtrasSize: Int
) {
  val estimatedSizeInBytes: Int = (body?.length ?: 0) +
    (linkPreview?.length ?: 0) +
    (sharedContacts?.length ?: 0) +
    (quoteBody?.length ?: 0) +
    (quoteBodyRanges?.size ?: 0) +
    messageExtrasSize +
    ((17 + networkFailureRecipientIds.size + identityMismatchRecipientIds.size) * 8)
}

private data class ExtraMessageData(
  val mentionsById: Map<Long, List<Mention>>,
  val reactionsById: Map<Long, List<ReactionRecord>>,
  val attachmentsById: Map<Long, List<DatabaseAttachment>>,
  val groupReceiptsById: Map<Long, List<GroupReceiptTable.GroupReceiptInfo>>,
  val pollsById: Map<Long, PollRecord>
)

private enum class Direction {
  OUTGOING, INCOMING, DIRECTIONLESS
}

private sealed interface PrivateReplyExport {
  /** Not a private reply. */
  data object None : PrivateReplyExport

  data class KnownGroup(val groupRecipientId: Long) : PrivateReplyExport

  /** The group, and so the original, is not in the backup. */
  data object UnknownGroup : PrivateReplyExport

  /** A private reply outside a 1:1 chat, or not quoting the other person in it. Exported without its quote. */
  data object Dropped : PrivateReplyExport
}
