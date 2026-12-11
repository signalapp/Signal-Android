/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import android.app.Application
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.database.select
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.readToSingleBoolean
import org.thoughtcrime.securesms.database.model.ParentStoryId
import org.thoughtcrime.securesms.notifications.v2.ConversationId
import org.thoughtcrime.securesms.testutil.RecipientTestRule

@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class MessageTableTest_markNotified {

  @get:Rule
  val recipients = RecipientTestRule()

  private val messages: MessageTable
    get() = SignalDatabase.messages

  @Test
  fun `markAsNotified marks only the given messages`() {
    val sender = recipients.createRecipient("Alice Bulk")
    val threadId = recipients.threadFor(sender)

    val first = insertIncoming(threadId, sender, time = 1000)
    val second = insertIncoming(threadId, sender, time = 1001)
    val untouched = insertIncoming(threadId, sender, time = 1002)

    messages.markAsNotified(listOf(first, second))

    assertThat(isNotified(first)).isTrue()
    assertThat(isNotified(second)).isTrue()
    assertThat(isNotified(untouched)).isFalse()
  }

  @Test
  fun `markAsNotified with no ids is a no-op`() {
    val sender = recipients.createRecipient("Bob Empty")
    val threadId = recipients.threadFor(sender)
    val message = insertIncoming(threadId, sender, time = 1000)

    messages.markAsNotified(emptyList())

    assertThat(isNotified(message)).isFalse()
  }

  @Test
  fun `markAsNotified marks every revision of an edited message`() {
    val sender = recipients.createRecipient("Carol Editor")
    val threadId = recipients.threadFor(sender)

    val original = insertIncoming(threadId, sender, time = 1000)
    val edit = insertEdit(sender, originalSentTimestamp = 1000, editSentTimeMillis = 1001)

    messages.markAsNotified(listOf(original))

    assertThat(isNotified(original)).isTrue()
    assertThat(isNotified(edit)).isTrue()
  }

  @Test
  fun `markConversationsAsNotified marks unnotified messages up to the bound`() {
    val sender = recipients.createRecipient("Dave Bound")
    val threadId = recipients.threadFor(sender)

    val first = insertIncoming(threadId, sender, time = 1000)
    val second = insertIncoming(threadId, sender, time = 1001)

    messages.markConversationsAsNotified(listOf(ConversationId.forConversation(threadId)), second)

    assertThat(isNotified(first)).isTrue()
    assertThat(isNotified(second)).isTrue()
  }

  @Test
  fun `markConversationsAsNotified leaves messages above the bound alone`() {
    val sender = recipients.createRecipient("Erin Snapshot")
    val threadId = recipients.threadFor(sender)

    val inSnapshot = insertIncoming(threadId, sender, time = 1000)
    val arrivedAfter = insertIncoming(threadId, sender, time = 1001)

    messages.markConversationsAsNotified(listOf(ConversationId.forConversation(threadId)), inSnapshot)

    assertThat(isNotified(inSnapshot)).isTrue()
    assertThat(isNotified(arrivedAfter)).isFalse()
  }

  @Test
  fun `markConversationsAsNotified bounds by id and not by received time`() {
    val sender = recipients.createRecipient("Frank Backdated")
    val threadId = recipients.threadFor(sender)

    val inSnapshot = insertIncoming(threadId, sender, time = 5000)
    val backdated = insertIncoming(threadId, sender, time = 1000)

    messages.markConversationsAsNotified(listOf(ConversationId.forConversation(threadId)), inSnapshot)

    assertThat(isNotified(inSnapshot)).isTrue()
    assertThat(isNotified(backdated)).isFalse()
  }

  @Test
  fun `markConversationsAsNotified only touches the given threads`() {
    val included = recipients.createRecipient("Grace Included")
    val excluded = recipients.createRecipient("Heidi Excluded")
    val includedThreadId = recipients.threadFor(included)
    val excludedThreadId = recipients.threadFor(excluded)

    val includedMessage = insertIncoming(includedThreadId, included, time = 1000)
    val excludedMessage = insertIncoming(excludedThreadId, excluded, time = 1001)

    messages.markConversationsAsNotified(listOf(ConversationId.forConversation(includedThreadId)), excludedMessage)

    assertThat(isNotified(includedMessage)).isTrue()
    assertThat(isNotified(excludedMessage)).isFalse()
  }

  @Test
  fun `markConversationsAsNotified with no conversations is a no-op`() {
    val sender = recipients.createRecipient("Ivan None")
    val threadId = recipients.threadFor(sender)
    val message = insertIncoming(threadId, sender, time = 1000)

    messages.markConversationsAsNotified(emptyList(), message)

    assertThat(isNotified(message)).isFalse()
  }

  @Test
  fun `markConversationsAsNotified with a non-positive bound is a no-op`() {
    val sender = recipients.createRecipient("Judy Zero")
    val threadId = recipients.threadFor(sender)
    val message = insertIncoming(threadId, sender, time = 1000)

    messages.markConversationsAsNotified(listOf(ConversationId.forConversation(threadId)), 0)

    assertThat(isNotified(message)).isFalse()
  }

  @Test
  fun `markConversationsAsNotified for a group story reply leaves the main chat alone`() {
    val sender = recipients.createRecipient("Karl Story")
    val group = recipients.createGroup(sender)
    val threadId = recipients.threadFor(group.recipientId)

    val storyId = insertIncoming(threadId, sender, time = 1000)
    val chatMessage = insertIncoming(threadId, sender, time = 1001)
    val reply = insertGroupReply(threadId, sender, time = 1002, parentStoryId = storyId)

    messages.markConversationsAsNotified(listOf(ConversationId(threadId, storyId)), reply)

    assertThat(isNotified(reply)).isTrue()
    assertThat(isNotified(chatMessage)).isFalse()
  }

  @Test
  fun `markConversationsAsNotified for a chat leaves group story replies alone`() {
    val sender = recipients.createRecipient("Lena Chat")
    val group = recipients.createGroup(sender)
    val threadId = recipients.threadFor(group.recipientId)

    val storyId = insertIncoming(threadId, sender, time = 1000)
    val chatMessage = insertIncoming(threadId, sender, time = 1001)
    val reply = insertGroupReply(threadId, sender, time = 1002, parentStoryId = storyId)

    messages.markConversationsAsNotified(listOf(ConversationId.forConversation(threadId)), reply)

    assertThat(isNotified(chatMessage)).isTrue()
    assertThat(isNotified(reply)).isFalse()
  }

  @Test
  fun `isInActiveNotification is false for a message that was never posted`() {
    val sender = recipients.createRecipient("Mallory Unposted")
    val message = insertIncoming(recipients.threadFor(sender), sender, time = 1000)

    assertThat(messages.isInActiveNotification(message)).isFalse()
  }

  @Test
  fun `isInActiveNotification is true for a posted message that is not yet notified`() {
    val sender = recipients.createRecipient("Niaj Posted")
    val message = insertIncoming(recipients.threadFor(sender), sender, time = 1000)

    messages.setNotifiedTimestamp(2000, listOf(message))

    assertThat(messages.isInActiveNotification(message)).isTrue()
  }

  @Test
  fun `isInActiveNotification is false once a posted message is marked notified`() {
    val sender = recipients.createRecipient("Olivia Dismissed")
    val message = insertIncoming(recipients.threadFor(sender), sender, time = 1000)

    messages.setNotifiedTimestamp(2000, listOf(message))
    messages.markAsNotified(listOf(message))

    assertThat(messages.isInActiveNotification(message)).isFalse()
  }

  @Test
  fun `isInActiveNotification is false for a missing message`() {
    assertThat(messages.isInActiveNotification(12345)).isFalse()
  }

  private fun insertIncoming(threadId: Long, from: RecipientId, time: Long): Long {
    return MessageTestHelper.insertIncoming(from = from, sentTimeMillis = time, body = "msg $time", threadId = threadId)
  }

  private fun insertGroupReply(threadId: Long, from: RecipientId, time: Long, parentStoryId: Long): Long {
    return MessageTestHelper.insertIncoming(
      from = from,
      sentTimeMillis = time,
      body = "reply $time",
      parentStoryId = ParentStoryId.GroupReply(parentStoryId),
      threadId = threadId
    )
  }

  private fun insertEdit(from: RecipientId, originalSentTimestamp: Long, editSentTimeMillis: Long): Long {
    return MessageTestHelper.insertIncomingEdit(from = from, targetSentTimeMillis = originalSentTimestamp, sentTimeMillis = editSentTimeMillis)
  }

  private fun isNotified(messageId: Long): Boolean {
    return SignalDatabase.writableDatabase
      .select(MessageTable.NOTIFIED)
      .from(MessageTable.TABLE_NAME)
      .where("${MessageTable.ID} = ?", messageId)
      .run()
      .readToSingleBoolean()
  }
}
