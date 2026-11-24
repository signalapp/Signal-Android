/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.backup.v2.database

import android.app.Application
import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEmpty
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.readToList
import org.thoughtcrime.securesms.database.AttachmentTable
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.testutil.RecipientTestRule

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class DeleteMessagesPendingDeletionTest {

  @get:Rule
  val recipients = RecipientTestRule()

  @Test
  fun `removes only messages before the watermark in threads with a pending delete`() {
    val alice = recipients.createRecipient("Alice")
    val bob = recipients.createRecipient("Bob")
    val pendingThreadId = SignalDatabase.threads.getOrCreateThreadIdFor(recipients.createGroup(alice).recipientId, true)
    val otherThreadId = SignalDatabase.threads.getOrCreateThreadIdFor(recipients.createGroup(bob).recipientId, true)

    insertIncoming(alice, pendingThreadId, receivedTime = 100)
    insertIncoming(alice, pendingThreadId, receivedTime = 200)
    val updateMessageId = insertIncoming(alice, pendingThreadId, receivedTime = 300)
    val laterMessageId = insertIncoming(alice, pendingThreadId, receivedTime = 400)
    val otherOldMessageId = insertIncoming(bob, otherThreadId, receivedTime = 100)
    val otherNewMessageId = insertIncoming(bob, otherThreadId, receivedTime = 400)

    SignalDatabase.threads.setPendingMessageDelete(pendingThreadId, 300)

    SignalDatabase.instance!!.deleteMessagesPendingDeletion()

    assertThat(messageIdsInThread(pendingThreadId)).containsExactlyInAnyOrder(updateMessageId, laterMessageId)
    assertThat(messageIdsInThread(otherThreadId)).containsExactlyInAnyOrder(otherOldMessageId, otherNewMessageId)
  }

  @Test
  fun `removes attachment rows only for messages pending deletion`() {
    val alice = recipients.createRecipient("Alice")
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(recipients.createGroup(alice).recipientId, true)

    val deletedMessageId = insertIncoming(alice, threadId, receivedTime = 100)
    val keptMessageId = insertIncoming(alice, threadId, receivedTime = 300)
    insertAttachmentRow(deletedMessageId)
    insertAttachmentRow(keptMessageId)
    insertAttachmentRow(AttachmentTable.WALLPAPER_MESSAGE_ID)

    SignalDatabase.threads.setPendingMessageDelete(threadId, 300)

    SignalDatabase.instance!!.deleteMessagesPendingDeletion()

    assertThat(attachmentMessageIds()).containsExactlyInAnyOrder(keptMessageId, AttachmentTable.WALLPAPER_MESSAGE_ID)
  }

  @Test
  fun `drops the search and message send log triggers`() {
    SignalDatabase.instance!!.dropTriggersForExport()

    val remaining = SignalDatabase.attachments.readableDatabase.rawQuery("SELECT name FROM sqlite_master WHERE type = 'trigger'", null).readToList { it.getString(0) }

    assertThat(remaining).isEmpty()
  }

  private fun insertAttachmentRow(messageId: Long) {
    SignalDatabase.attachments.writableDatabase.execSQL("INSERT INTO ${AttachmentTable.TABLE_NAME} (${AttachmentTable.MESSAGE_ID}) VALUES ($messageId)")
  }

  private fun attachmentMessageIds(): List<Long> {
    return SignalDatabase.attachments.readableDatabase.rawQuery("SELECT ${AttachmentTable.MESSAGE_ID} FROM ${AttachmentTable.TABLE_NAME}", null).readToList { it.getLong(0) }
  }

  private fun insertIncoming(from: RecipientId, threadId: Long, receivedTime: Long): Long {
    return SignalDatabase.messages.insertMessageInbox(
      IncomingMessage(
        type = MessageType.NORMAL,
        from = from,
        body = "hi",
        sentTimeMillis = receivedTime,
        serverTimeMillis = receivedTime,
        receivedTimeMillis = receivedTime
      ),
      threadId
    ).get().messageId
  }

  private fun messageIdsInThread(threadId: Long): List<Long> {
    return SignalDatabase.messages.getConversation(threadId).use { cursor ->
      buildList {
        while (cursor.moveToNext()) {
          add(cursor.getLong(cursor.getColumnIndexOrThrow("_id")))
        }
      }
    }
  }
}
