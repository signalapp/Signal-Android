/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.backup.v2.importer

import android.app.Application
import android.content.ContentValues
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.archive.proto.ChatItem
import org.signal.archive.proto.Quote
import org.signal.archive.proto.RemoteDeletedMessage
import org.signal.archive.proto.StandardMessage
import org.signal.archive.proto.Text
import org.signal.core.models.backup.MediaRootBackupKey
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.backup.v2.BackupMode
import org.thoughtcrime.securesms.backup.v2.ImportState
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.SQLiteDatabase
import org.thoughtcrime.securesms.mms.QuoteMissingState
import org.thoughtcrime.securesms.recipients.Recipient

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ChatItemArchiveImporterTest {

  private val importState = ImportState(MediaRootBackupKey(ByteArray(32)), BackupMode.REMOTE).apply {
    remoteToLocalRecipientId[AUTHOR_ID] = RecipientId.from(2)
    chatIdToLocalRecipientId[CHAT_ID] = RecipientId.from(2)
    chatIdToLocalThreadId[CHAT_ID] = 1L
    chatIdToBackupRecipientId[CHAT_ID] = AUTHOR_ID
    remoteToLocalRecipientId[REMOTE_SELF_ID] = SELF
  }

  private val importer by lazy {
    ChatItemArchiveImporter(mockk<SQLiteDatabase>(relaxed = true), importState, batchSize = 100, clock = { NOW })
  }

  @Before
  fun setUp() {
    mockkObject(Recipient.Companion)
    every { Recipient.self() } returns Recipient(id = SELF, isResolving = false)
  }

  @After
  fun tearDown() {
    unmockkAll()
  }

  @Test
  fun `skips message whose timer has already run out`() {
    importer.import(chatItem(expireStartDate = NOW - 2_000, expiresInMs = 1_000))

    assertThat(importer.flush()).isFalse()
  }

  @Test
  fun `skips message that expires exactly now`() {
    importer.import(chatItem(expireStartDate = NOW - 1_000, expiresInMs = 1_000))

    assertThat(importer.flush()).isFalse()
  }

  @Test
  fun `imports message whose timer has not run out`() {
    importer.import(chatItem(expireStartDate = NOW - 1_000, expiresInMs = 2_000))

    assertThat(importer.flush()).isTrue()
  }

  @Test
  fun `imports message whose timer has not started`() {
    importer.import(chatItem(expireStartDate = 0, expiresInMs = 1_000))

    assertThat(importer.flush()).isTrue()
  }

  @Test
  fun `imports message without a timer`() {
    importer.import(chatItem(expireStartDate = null, expiresInMs = null))

    assertThat(importer.flush()).isTrue()
  }

  @Test
  fun `unknown private reply with a target timestamp is stored without the target`() {
    val values = importOutgoingQuote(privateReply(unknownPrivateReply = true))

    assertThat(values.getAsLong(MessageTable.QUOTE_ID)).isEqualTo(MessageTable.QUOTE_TARGET_MISSING_ID)
    assertThat(values.getAsInteger(MessageTable.QUOTE_MISSING)).isEqualTo(QuoteMissingState.OriginalAndGroup.code)
    assertThat(values.getAsLong(MessageTable.QUOTE_GROUP_RECIPIENT_ID)).isNull()
  }

  @Test
  fun `private reply naming a group that wasn't imported is stored as unknown`() {
    val values = importOutgoingQuote(privateReply(privateReplyGroupRecipientId = REMOTE_MISSING_GROUP_ID))

    assertThat(values.getAsLong(MessageTable.QUOTE_ID)).isEqualTo(MessageTable.QUOTE_TARGET_MISSING_ID)
    assertThat(values.getAsInteger(MessageTable.QUOTE_MISSING)).isEqualTo(QuoteMissingState.OriginalAndGroup.code)
    assertThat(values.getAsLong(MessageTable.QUOTE_GROUP_RECIPIENT_ID)).isNull()
  }

  private fun importOutgoingQuote(quote: Quote): ContentValues {
    val item = ChatItem(
      chatId = CHAT_ID,
      authorId = REMOTE_SELF_ID,
      dateSent = 1_000,
      outgoing = ChatItem.OutgoingMessageDetails(),
      standardMessage = StandardMessage(text = Text(body = "reply"), quote = quote)
    )

    return with(importer) { item.toMessageContentValues(SELF, CONTACT, threadId = 1L) }
  }

  private fun privateReply(unknownPrivateReply: Boolean? = null, privateReplyGroupRecipientId: Long? = null): Quote {
    return Quote(
      targetSentTimestamp = QUOTE_TIMESTAMP,
      authorId = AUTHOR_ID,
      text = Text(body = "original"),
      type = Quote.Type.NORMAL,
      unknownPrivateReply = unknownPrivateReply,
      privateReplyGroupRecipientId = privateReplyGroupRecipientId
    )
  }

  private fun chatItem(expireStartDate: Long?, expiresInMs: Long?): ChatItem {
    return ChatItem(
      chatId = CHAT_ID,
      authorId = AUTHOR_ID,
      dateSent = 1_000,
      expireStartDate = expireStartDate,
      expiresInMs = expiresInMs,
      incoming = ChatItem.IncomingMessageDetails(dateReceived = 1_000),
      remoteDeletedMessage = RemoteDeletedMessage()
    )
  }

  companion object {
    private const val NOW = 1_000_000L
    private const val CHAT_ID = 10L
    private const val AUTHOR_ID = 20L
    private const val REMOTE_SELF_ID = 21L
    private const val REMOTE_MISSING_GROUP_ID = 30L
    private const val QUOTE_TIMESTAMP = 500L

    private val SELF = RecipientId.from(1)
    private val CONTACT = RecipientId.from(2)
  }
}
