/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.backup.v2.exporters

import android.app.Application
import android.database.Cursor
import android.database.MatrixCursor
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isGreaterThan
import assertk.assertions.isLessThan
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import io.mockk.mockk
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.signal.libsignal.zkgroup.ServerSecretParams
import org.signal.libsignal.zkgroup.receipts.ClientZkReceiptOperations
import org.signal.libsignal.zkgroup.receipts.ReceiptSerial
import org.signal.libsignal.zkgroup.receipts.ServerZkReceiptOperations
import org.thoughtcrime.securesms.backup.v2.BackupMode
import org.thoughtcrime.securesms.backup.v2.ExportState
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.databaseprotos.GiftBadge
import org.thoughtcrime.securesms.mms.QuoteMissingState
import org.thoughtcrime.securesms.polls.PollOption
import org.thoughtcrime.securesms.polls.PollRecord
import org.signal.archive.proto.GiftBadge as BackupGiftBadge

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ChatItemArchiveExporterTest {

  @Test
  fun `all records exported exactly once when memory limit ends every batch`() {
    val rows = (1L..1000L).map { FakeRow(id = it, dateReceived = it, bodySize = LARGE_BODY) }
    val table = FakeMessageTable(rows)

    val exported = table.exporter(batchSize = 1000).drain()

    assertThat(exported).isEqualTo(rows.map { it.id })
    assertThat(table.requestedCounts.size).isGreaterThan(1)
  }

  @Test
  fun `all records exported exactly once when row limit ends every batch`() {
    val rows = (1L..1000L).map { FakeRow(id = it, dateReceived = it, bodySize = SMALL_BODY) }
    val table = FakeMessageTable(rows)

    val exported = table.exporter(batchSize = 100).drain()

    assertThat(exported).isEqualTo(rows.map { it.id })
  }

  @Test(timeout = 30_000)
  fun `all records exported exactly once when every record shares a dateReceived`() {
    val rows = (1L..500L).map { FakeRow(id = it, dateReceived = 1000L, bodySize = LARGE_BODY) }
    val table = FakeMessageTable(rows)

    val exported = table.exporter(batchSize = 1000).drain()

    assertThat(exported).isEqualTo(rows.map { it.id })
  }

  @Test(timeout = 30_000)
  fun `all records exported exactly once when large groups of records share a dateReceived`() {
    val rows = (1L..1000L).map { FakeRow(id = it, dateReceived = it / 300L, bodySize = LARGE_BODY) }
    val table = FakeMessageTable(rows)

    val exported = table.exporter(batchSize = 1000).drain()

    assertThat(exported).isEqualTo(rows.map { it.id })
  }

  @Test
  fun `asks for fewer rows after memory pressure and more once records shrink`() {
    val large = (1L..600L).map { FakeRow(id = it, dateReceived = it, bodySize = LARGE_BODY) }
    val small = (601L..3000L).map { FakeRow(id = it, dateReceived = it, bodySize = SMALL_BODY) }
    val table = FakeMessageTable(large + small)

    val batches = table.exporter(batchSize = BATCH_SIZE).drainBatches()

    assertThat(table.requestedCounts.first()).isEqualTo(BATCH_SIZE)
    assertThat(table.requestedCounts.min()).isLessThan(BATCH_SIZE)
    assertThat(table.requestedCounts.last()).isGreaterThan(table.requestedCounts.min())
    assertThat(table.requestedCounts.min()).isGreaterThan(MIN_ROW_LIMIT - 1)

    assertThat(batches.first().size).isLessThan(batches.last().size)
  }

  @Test
  fun `no batch exceeds the memory limit by more than one record`() {
    val rows = (1L..1000L).map { FakeRow(id = it, dateReceived = it, bodySize = LARGE_BODY) }
    val exporter = FakeMessageTable(rows).exporter(batchSize = 1000)

    var batch = exporter.records
    while (batch.isNotEmpty()) {
      val batchSize = batch.values.sumOf { it.estimatedSizeInBytes }
      val largestRecord = batch.values.maxOf { it.estimatedSizeInBytes }
      assertThat(batchSize).isLessThan(MAX_MEMORY + largestRecord)
      batch = exporter.readNextMessageRecordBatch()
    }
  }

  @Test
  fun `empty table produces no records`() {
    val exporter = FakeMessageTable(emptyList()).exporter(batchSize = 100)

    assertThat(exporter.records).isEmpty()
    assertThat(exporter.hasNext()).isEqualTo(false)
  }

  @Test(timeout = 30_000)
  fun `all records exported exactly once when the requested batch size is degenerate`() {
    val rows = (1L..500L).map { FakeRow(id = it, dateReceived = it, bodySize = SMALL_BODY) }
    val table = FakeMessageTable(rows)

    val exported = table.exporter(batchSize = 0).drain()

    assertThat(exported).isEqualTo(rows.map { it.id })
  }

  @Test
  fun `records within a batch are ordered by dateReceived`() {
    val rows = (1L..300L).map { FakeRow(id = 301L - it, dateReceived = it, bodySize = SMALL_BODY) }
    val table = FakeMessageTable(rows)

    val exported = table.exporter(batchSize = 100).drain()

    assertThat(exported).hasSize(300)
    assertThat(exported).isEqualTo(rows.sortedBy { it.dateReceived }.map { it.id })
  }

  @Test
  fun `poll question of 200 multi-codepoint graphemes is valid for export`() {
    assertThat(poll(question = FAMILY_EMOJI.repeat(200)).hasValidQuestionForExport()).isTrue()
  }

  @Test
  fun `poll question exceeding 200 multi-codepoint graphemes is invalid for export`() {
    assertThat(poll(question = FAMILY_EMOJI.repeat(201)).hasValidQuestionForExport()).isFalse()
  }

  @Test
  fun `empty poll question is invalid for export`() {
    assertThat(poll(question = "").hasValidQuestionForExport()).isFalse()
  }

  @Test
  fun `poll options of 100 multi-codepoint graphemes are valid for export`() {
    assertThat(poll(options = listOf(FLAG_EMOJI.repeat(100), "e\u0301".repeat(100))).hasValidOptionsForExport()).isTrue()
  }

  @Test
  fun `poll option exceeding 100 multi-codepoint graphemes is invalid for export`() {
    assertThat(poll(options = listOf(FLAG_EMOJI.repeat(101), "option2")).hasValidOptionsForExport()).isFalse()
  }

  @Test
  fun `empty poll option is invalid for export`() {
    assertThat(poll(options = listOf("", "option2")).hasValidOptionsForExport()).isFalse()
  }

  @Test
  fun `poll with too many options is invalid for export`() {
    assertThat(poll(options = List(11) { "option$it" }).hasValidOptionsForExport()).isFalse()
  }

  @Test
  fun `gift badge with a valid presentation keeps its token and state`() {
    val token = validReceiptCredentialPresentation()
    val result = GiftBadge(redemptionToken = token, redemptionState = GiftBadge.RedemptionState.REDEEMED).toBackupGiftBadgeOrNull()

    assertThat(result).isEqualTo(BackupGiftBadge(receiptCredentialPresentation = token, state = BackupGiftBadge.State.REDEEMED))
  }

  @Test
  fun `gift badge with an invalid presentation is not exported`() {
    val result = GiftBadge(redemptionToken = byteArrayOf(1, 2, 3).toByteString(), redemptionState = GiftBadge.RedemptionState.PENDING).toBackupGiftBadgeOrNull()

    assertThat(result).isNull()
  }

  @Test
  fun `gift badge with an empty presentation is not exported`() {
    val result = GiftBadge(redemptionToken = ByteString.EMPTY, redemptionState = GiftBadge.RedemptionState.STARTED).toBackupGiftBadgeOrNull()

    assertThat(result).isNull()
  }

  @Test
  fun `failed gift badge with a token is exported with an empty presentation`() {
    val result = GiftBadge(redemptionToken = validReceiptCredentialPresentation(), redemptionState = GiftBadge.RedemptionState.FAILED).toBackupGiftBadgeOrNull()

    assertThat(result).isEqualTo(BackupGiftBadge(receiptCredentialPresentation = ByteString.EMPTY, state = BackupGiftBadge.State.FAILED))
  }

  @Test
  fun `failed gift badge without a token is exported with an empty presentation`() {
    val result = GiftBadge(redemptionToken = ByteString.EMPTY, redemptionState = GiftBadge.RedemptionState.FAILED).toBackupGiftBadgeOrNull()

    assertThat(result).isEqualTo(BackupGiftBadge(receiptCredentialPresentation = ByteString.EMPTY, state = BackupGiftBadge.State.FAILED))
  }

  @Test
  fun `outgoing private reply quoting the other person keeps its group`() {
    val quote = privateReplyRecord(threadId = CONTACT_THREAD_ID, quoteAuthor = CONTACT_ID).toRemoteQuote(privateReplyExportState(), chatItemAuthorId = SELF_ID)

    assertThat(quote).isNotNull()
    assertThat(quote!!.privateReplyGroupRecipientId).isEqualTo(GROUP_ID)
    assertThat(quote.targetSentTimestamp).isEqualTo(QUOTE_TIMESTAMP)
  }

  @Test
  fun `incoming private reply quoting self keeps its group`() {
    val quote = privateReplyRecord(threadId = CONTACT_THREAD_ID, quoteAuthor = SELF_ID).toRemoteQuote(privateReplyExportState(), chatItemAuthorId = CONTACT_ID)

    assertThat(quote).isNotNull()
    assertThat(quote!!.privateReplyGroupRecipientId).isEqualTo(GROUP_ID)
  }

  @Test
  fun `private reply whose group is missing is exported as unknown without a target`() {
    val record = privateReplyRecord(threadId = CONTACT_THREAD_ID, quoteAuthor = CONTACT_ID, quoteGroupRecipientId = null, quoteMissingState = QuoteMissingState.OriginalAndGroup)

    val quote = record.toRemoteQuote(privateReplyExportState(), chatItemAuthorId = SELF_ID)

    assertThat(quote).isNotNull()
    assertThat(quote!!.unknownPrivateReply).isEqualTo(true)
    assertThat(quote.privateReplyGroupRecipientId).isNull()
    assertThat(quote.targetSentTimestamp).isNull()
  }

  @Test
  fun `private reply in a group chat drops the quote`() {
    val quote = privateReplyRecord(threadId = GROUP_THREAD_ID, quoteAuthor = CONTACT_ID).toRemoteQuote(privateReplyExportState(), chatItemAuthorId = SELF_ID)

    assertThat(quote).isNull()
  }

  @Test
  fun `private reply in Note to Self drops the quote`() {
    val quote = privateReplyRecord(threadId = NOTE_TO_SELF_THREAD_ID, quoteAuthor = SELF_ID).toRemoteQuote(privateReplyExportState(), chatItemAuthorId = SELF_ID)

    assertThat(quote).isNull()
  }

  @Test
  fun `private reply in the release notes chat drops the quote`() {
    val quote = privateReplyRecord(threadId = RELEASE_NOTES_THREAD_ID, quoteAuthor = SELF_ID).toRemoteQuote(privateReplyExportState(), chatItemAuthorId = RELEASE_NOTES_ID)

    assertThat(quote).isNull()
  }

  @Test
  fun `outgoing private reply quoting self drops the quote`() {
    val quote = privateReplyRecord(threadId = CONTACT_THREAD_ID, quoteAuthor = SELF_ID).toRemoteQuote(privateReplyExportState(), chatItemAuthorId = SELF_ID)

    assertThat(quote).isNull()
  }

  @Test
  fun `incoming private reply quoting the sender drops the quote`() {
    val quote = privateReplyRecord(threadId = CONTACT_THREAD_ID, quoteAuthor = CONTACT_ID).toRemoteQuote(privateReplyExportState(), chatItemAuthorId = CONTACT_ID)

    assertThat(quote).isNull()
  }

  @Test
  fun `private reply quoting a third person drops the quote`() {
    val quote = privateReplyRecord(threadId = CONTACT_THREAD_ID, quoteAuthor = OTHER_CONTACT_ID).toRemoteQuote(privateReplyExportState(), chatItemAuthorId = SELF_ID)

    assertThat(quote).isNull()
  }

  @Test
  fun `normal quote in Note to Self is kept`() {
    val record = privateReplyRecord(threadId = NOTE_TO_SELF_THREAD_ID, quoteAuthor = SELF_ID, quoteGroupRecipientId = null)

    val quote = record.toRemoteQuote(privateReplyExportState(), chatItemAuthorId = SELF_ID)

    assertThat(quote).isNotNull()
    assertThat(quote!!.privateReplyGroupRecipientId).isNull()
    assertThat(quote.unknownPrivateReply).isNull()
  }

  private fun privateReplyExportState(): ExportState {
    return ExportState(backupTime = 0, backupMode = BackupMode.REMOTE, selfRecipientId = RecipientId.from(SELF_ID)).apply {
      recipientIds += listOf(SELF_ID, CONTACT_ID, OTHER_CONTACT_ID, RELEASE_NOTES_ID, GROUP_ID)
      contactRecipientIds += listOf(SELF_ID, CONTACT_ID, OTHER_CONTACT_ID, RELEASE_NOTES_ID)
      groupRecipientIds += GROUP_ID
      releaseNoteRecipientId = RELEASE_NOTES_ID
      listOf(SELF_ID, CONTACT_ID, OTHER_CONTACT_ID).forEach { recipientIdToAci[it] = ByteString.of(it.toByte()) }
      threadIdToRecipientId[CONTACT_THREAD_ID] = CONTACT_ID
      threadIdToRecipientId[NOTE_TO_SELF_THREAD_ID] = SELF_ID
      threadIdToRecipientId[RELEASE_NOTES_THREAD_ID] = RELEASE_NOTES_ID
      threadIdToRecipientId[GROUP_THREAD_ID] = GROUP_ID
    }
  }

  private fun privateReplyRecord(
    threadId: Long,
    quoteAuthor: Long,
    quoteGroupRecipientId: Long? = GROUP_ID,
    quoteMissingState: QuoteMissingState = QuoteMissingState.None
  ): BackupMessageRecord {
    return BackupMessageRecord(
      id = 1,
      dateSent = 1_000,
      dateReceived = 1_000,
      dateServer = 1_000,
      type = 0,
      threadId = threadId,
      body = "reply",
      bodyRanges = null,
      fromRecipientId = SELF_ID,
      toRecipientId = CONTACT_ID,
      expiresIn = 0,
      expireStarted = 0,
      sealedSender = false,
      linkPreview = null,
      sharedContacts = null,
      quoteTargetSentTimestamp = QUOTE_TIMESTAMP,
      quoteAuthor = quoteAuthor,
      quoteBody = "original",
      quoteMissingState = quoteMissingState,
      quoteBodyRanges = null,
      quoteType = 0,
      quoteGroupRecipientId = quoteGroupRecipientId,
      originalMessageId = null,
      parentStoryId = 0,
      latestRevisionId = null,
      hasDeliveryReceipt = false,
      hasReadReceipt = false,
      viewed = false,
      receiptTimestamp = 0,
      read = true,
      networkFailureRecipientIds = emptySet(),
      identityMismatchRecipientIds = emptySet(),
      baseType = 0,
      messageExtras = null,
      viewOnce = false,
      pinnedAt = 0,
      pinnedUntil = 0,
      deletedBy = null,
      messageExtrasSize = 0
    )
  }

  private fun validReceiptCredentialPresentation(): ByteString {
    val serverSecretParams = ServerSecretParams.generate()
    val clientOperations = ClientZkReceiptOperations(serverSecretParams.publicParams)
    val context = clientOperations.createReceiptCredentialRequestContext(ReceiptSerial(ByteArray(ReceiptSerial.SIZE)))
    val response = ServerZkReceiptOperations(serverSecretParams).issueReceiptCredential(context.request, 86400L, 100L)
    val credential = clientOperations.receiveReceiptCredential(context, response)

    return clientOperations.createReceiptCredentialPresentation(credential).serialize().toByteString()
  }

  private fun poll(question: String = "how are you", options: List<String> = listOf("option1", "option2")): PollRecord {
    return PollRecord(
      id = 1,
      question = question,
      pollOptions = options.mapIndexed { index, text -> PollOption(id = index.toLong(), text = text, voters = emptyList()) },
      allowMultipleVotes = false,
      hasEnded = false,
      authorId = 1,
      messageId = 1
    )
  }

  private fun ChatItemArchiveExporter.drain(): List<Long> {
    return drainBatches().flatten()
  }

  private fun ChatItemArchiveExporter.drainBatches(): List<List<Long>> {
    val batches = mutableListOf<List<Long>>()
    var batch = records
    var reads = 0

    while (batch.isNotEmpty()) {
      batches += batch.keys.toList()
      check(++reads < MAX_READS) { "Read $reads batches without exhausting the data. Export is not making progress." }
      batch = readNextMessageRecordBatch()
    }

    return batches
  }

  private data class FakeRow(val id: Long, val dateReceived: Long, val bodySize: Int)

  /**
   * Stands in for the real export query, which returns rows with `date_received >= lastSeenReceivedTime` ordered by
   * `date_received` ascending, capped at the requested count.
   */
  private class FakeMessageTable(private val rows: List<FakeRow>) {
    val requestedCounts = mutableListOf<Int>()

    fun exporter(batchSize: Int): ChatItemArchiveExporter {
      return ChatItemArchiveExporter(
        db = mockk<SignalDatabase>(relaxed = true),
        selfRecipientId = RecipientId.from(1),
        noteToSelfThreadId = 1,
        backupStartTime = 0,
        batchSize = batchSize,
        exportState = mockk<ExportState>(relaxed = true),
        cursorGenerator = ::query,
        maxBufferMemorySize = MAX_MEMORY
      )
    }

    private fun query(lastSeenReceivedTime: Long, count: Int): Cursor {
      requestedCounts += count

      val cursor = MatrixCursor(COLUMNS)
      rows
        .filter { it.dateReceived >= lastSeenReceivedTime }
        .sortedBy { it.dateReceived }
        .take(count)
        .forEach { row ->
          cursor.newRow()
            .add(MessageTable.ID, row.id)
            .add(MessageTable.DATE_RECEIVED, row.dateReceived)
            .add(MessageTable.DATE_SENT, row.dateReceived)
            .add(MessageTable.BODY, "b".repeat(row.bodySize))
        }

      return cursor
    }
  }

  companion object {
    private const val MAX_MEMORY = 200_000
    private const val BATCH_SIZE = 1000
    private const val LARGE_BODY = 1000
    private const val SMALL_BODY = 10
    private const val MAX_READS = 10_000

    private const val SELF_ID = 1L
    private const val CONTACT_ID = 2L
    private const val OTHER_CONTACT_ID = 3L
    private const val RELEASE_NOTES_ID = 4L
    private const val GROUP_ID = 5L
    private const val CONTACT_THREAD_ID = 10L
    private const val NOTE_TO_SELF_THREAD_ID = 11L
    private const val RELEASE_NOTES_THREAD_ID = 12L
    private const val GROUP_THREAD_ID = 13L
    private const val QUOTE_TIMESTAMP = 500L

    /** Mirrors ChatItemArchiveExporter.MIN_ROW_LIMIT, which is private. */
    private const val MIN_ROW_LIMIT = 100

    private const val FAMILY_EMOJI = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"
    private const val FLAG_EMOJI = "\uD83C\uDDFA\uD83C\uDDF8"

    private val COLUMNS = arrayOf(
      MessageTable.ID,
      MessageTable.DATE_SENT,
      MessageTable.DATE_RECEIVED,
      MessageTable.DATE_SERVER,
      MessageTable.TYPE,
      MessageTable.THREAD_ID,
      MessageTable.BODY,
      MessageTable.MESSAGE_RANGES,
      MessageTable.FROM_RECIPIENT_ID,
      MessageTable.TO_RECIPIENT_ID,
      MessageTable.EXPIRES_IN,
      MessageTable.EXPIRE_STARTED,
      MessageTable.UNIDENTIFIED,
      MessageTable.LINK_PREVIEWS,
      MessageTable.SHARED_CONTACTS,
      MessageTable.QUOTE_ID,
      MessageTable.QUOTE_AUTHOR,
      MessageTable.QUOTE_BODY,
      MessageTable.QUOTE_MISSING,
      MessageTable.QUOTE_BODY_RANGES,
      MessageTable.QUOTE_TYPE,
      MessageTable.QUOTE_GROUP_RECIPIENT_ID,
      MessageTable.ORIGINAL_MESSAGE_ID,
      MessageTable.LATEST_REVISION_ID,
      MessageTable.HAS_DELIVERY_RECEIPT,
      MessageTable.VIEWED_COLUMN,
      MessageTable.HAS_READ_RECEIPT,
      MessageTable.READ,
      MessageTable.RECEIPT_TIMESTAMP,
      MessageTable.NETWORK_FAILURES,
      MessageTable.MISMATCHED_IDENTITIES,
      MessageTable.MESSAGE_EXTRAS,
      MessageTable.VIEW_ONCE,
      MessageTable.PARENT_STORY_ID,
      MessageTable.PINNED_AT,
      MessageTable.PINNED_UNTIL,
      MessageTable.DELETED_BY
    )
  }
}
