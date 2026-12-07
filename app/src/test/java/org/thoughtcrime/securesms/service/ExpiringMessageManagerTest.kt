/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.service

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isGreaterThanOrEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import io.mockk.every
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.MessageId
import org.thoughtcrime.securesms.database.model.ReactionRecord
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.notifications.v2.NotificationStateProvider
import org.thoughtcrime.securesms.notifications.v2.ReactionNotification
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class ExpiringMessageManagerTest {

  companion object {
    private const val EXPIRES_IN = 60_000L
    private const val AWAIT_TIMEOUT_MS = 5_000L
    private const val SENTINEL_DELAY_MS = 1_000L
  }

  @get:Rule
  val recipients = RecipientTestRule()

  private val context: Context = ApplicationProvider.getApplicationContext()
  private val trackedMessages = CopyOnWriteArrayList<Long>()
  private val refreshes = CopyOnWriteArrayList<List<Long>>()

  private val messages: MessageTable
    get() = SignalDatabase.messages

  @Before
  fun setUp() {
    every { AppDependencies.messageNotifier.updateNotification(any<Context>()) } answers {
      refreshes += trackedMessages.filter { messageExists(it) }
    }
  }

  @Test
  fun `deletes messages that had already expired when it started`() {
    val sender = recipients.createRecipient("Alice Startup")
    val threadId = threadFor(sender)
    val first = insertExpiring(threadId, sender, time = 1000, expireStarted = expiredStart())
    val second = insertExpiring(threadId, sender, time = 1001, expireStarted = expiredStart())

    ExpiringMessageManager(context)

    awaitUntil { !messageExists(first) && !messageExists(second) }
  }

  @Test
  fun `keeps messages whose timers have not started`() {
    val sender = recipients.createRecipient("Bob Unstarted")
    val threadId = threadFor(sender)
    val unstarted = insertExpiring(threadId, sender, time = 1000, expireStarted = null)
    val expired = insertExpiring(threadId, sender, time = 1001, expireStarted = expiredStart())

    ExpiringMessageManager(context)

    awaitUntil { !messageExists(expired) }
    assertThat(messages.getMessageRecordOrNull(unstarted)).isNotNull()
  }

  @Test
  fun `deletes a scheduled message only once its timer runs out`() {
    val sender = recipients.createRecipient("Carol Scheduled")
    val message = insertExpiring(threadFor(sender), sender, time = 1000, expireStarted = null)
    val manager = ExpiringMessageManager(context)

    val startedAt = System.currentTimeMillis()
    manager.scheduleDeletion(message, true, startedAt, SENTINEL_DELAY_MS)

    assertThat(messages.getMessageRecordOrNull(message)).isNotNull()
    awaitUntil { !messageExists(message) }
    assertThat(System.currentTimeMillis()).isGreaterThanOrEqualTo(startedAt + SENTINEL_DELAY_MS)
  }

  @Test
  fun `deletes messages scheduled in bulk`() {
    val sender = recipients.createRecipient("Dave Bulk")
    val threadId = threadFor(sender)
    val first = insertExpiring(threadId, sender, time = 1000, expireStarted = null)
    val second = insertExpiring(threadId, sender, time = 1001, expireStarted = null)
    val manager = ExpiringMessageManager(context)

    manager.scheduleDeletion(
      listOf(
        MessageTable.ExpirationInfo(id = first, expiresIn = EXPIRES_IN, expireStarted = expiredStart(), isMms = true),
        MessageTable.ExpirationInfo(id = second, expiresIn = EXPIRES_IN, expireStarted = expiredStart(), isMms = true)
      )
    )

    awaitUntil { !messageExists(first) && !messageExists(second) }
  }

  @Test
  fun `refreshes notifications when a message in an active notification expires`() {
    val sender = recipients.createRecipient("Erin Posted")
    val message = insertExpiring(threadFor(sender), sender, time = 1000, expireStarted = expiredStart())
    messages.setNotifiedTimestamp(System.currentTimeMillis(), listOf(message))

    ExpiringMessageManager(context)

    awaitRefreshAfterAllDeleted()
    assertThat(refreshes).containsExactly(emptyList<Long>())
  }

  @Test
  fun `refreshes notifications once when several notified messages expire together`() {
    val sender = recipients.createRecipient("Frank Batch")
    val threadId = threadFor(sender)
    val posted = listOf(
      insertExpiring(threadId, sender, time = 1000, expireStarted = expiredStart()),
      insertExpiring(threadId, sender, time = 1001, expireStarted = expiredStart()),
      insertExpiring(threadId, sender, time = 1002, expireStarted = expiredStart())
    )
    messages.setNotifiedTimestamp(System.currentTimeMillis(), posted)

    ExpiringMessageManager(context)

    awaitRefreshAfterAllDeleted()
    assertThat(refreshes).containsExactly(emptyList<Long>())
  }

  @Test
  fun `refreshes notifications when a message with a reaction in an active notification expires`() {
    every { recipients.signalStore.settings.reactionNotifications } returns true
    val reactor = recipients.createRecipient("Judy Reactor")
    threadFor(reactor)
    val message = recipients.insertOutgoingMessage(reactor, sentTimeMillis = 1000)
    trackedMessages += message
    SignalDatabase.reactions.addReaction(MessageId(message), ReactionRecord(emoji = "👍", author = reactor, dateSent = 2000, dateReceived = 2000))

    val state = NotificationStateProvider.constructNotificationState(emptyMap(), null)
    assertThat(state.notificationItems.filterIsInstance<ReactionNotification>().map { it.id }).containsExactly(message)
    messages.setNotifiedTimestamp(System.currentTimeMillis(), state.notificationItems.map { it.id })

    ExpiringMessageManager(context).scheduleDeletion(message, true, expiredStart(), EXPIRES_IN)

    awaitRefreshAfterAllDeleted()
    assertThat(refreshes).containsExactly(emptyList<Long>())
  }

  @Test
  fun `does not refresh notifications when the expired message was never posted`() {
    val sender = recipients.createRecipient("Grace Unposted")
    val threadId = threadFor(sender)
    insertExpiring(threadId, sender, time = 1000, expireStarted = expiredStart())
    val sentinel = insertPostedSentinel(threadId, sender, time = 1001)

    ExpiringMessageManager(context)

    awaitRefreshAfterAllDeleted()
    assertThat(refreshes).containsExactly(emptyList<Long>())
    assertThat(messages.getMessageRecordOrNull(sentinel)).isNull()
  }

  @Test
  fun `does not refresh notifications when the expired message's notification was dismissed`() {
    val sender = recipients.createRecipient("Heidi Dismissed")
    val threadId = threadFor(sender)
    val dismissed = insertExpiring(threadId, sender, time = 1000, expireStarted = expiredStart())
    messages.setNotifiedTimestamp(System.currentTimeMillis(), listOf(dismissed))
    messages.markAsNotified(listOf(dismissed))
    insertPostedSentinel(threadId, sender, time = 1001)

    ExpiringMessageManager(context)

    awaitRefreshAfterAllDeleted()
    assertThat(refreshes).containsExactly(emptyList<Long>())
  }

  /**
   * Returns the thread for [recipientId], seeded with a message that never expires so the thread outlives the
   * messages under test.
   */
  private fun threadFor(recipientId: RecipientId): Long {
    recipients.insertOutgoingMessage(recipientId, sentTimeMillis = 1)
    return SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(recipientId))
  }

  private fun expiredStart(): Long {
    return System.currentTimeMillis() - EXPIRES_IN - 1
  }

  private fun insertExpiring(threadId: Long, from: RecipientId, time: Long, expireStarted: Long?, expiresIn: Long = EXPIRES_IN): Long {
    val message = IncomingMessage(
      type = MessageType.NORMAL,
      from = from,
      sentTimeMillis = time,
      serverTimeMillis = time,
      receivedTimeMillis = time,
      body = "msg $time",
      expiresIn = expiresIn
    )
    val messageId = messages.insertMessageInbox(message, threadId).get().messageId

    if (expireStarted != null) {
      messages.markExpireStarted(messageId, expireStarted)
    }

    trackedMessages += messageId
    return messageId
  }

  /**
   * Inserts a posted message that expires after everything else in the test has had time to be processed, so a
   * refresh caused by an earlier expiration shows up as a separate refresh that still sees the sentinel.
   */
  private fun insertPostedSentinel(threadId: Long, from: RecipientId, time: Long): Long {
    val sentinel = insertExpiring(threadId, from, time, expireStarted = System.currentTimeMillis() + SENTINEL_DELAY_MS - EXPIRES_IN)
    messages.setNotifiedTimestamp(System.currentTimeMillis(), listOf(sentinel))
    return sentinel
  }

  private fun messageExists(messageId: Long): Boolean {
    return messages.getMessageRecordOrNull(messageId) != null
  }

  private fun awaitRefreshAfterAllDeleted() {
    awaitUntil { refreshes.any { it.isEmpty() } }
  }

  private fun awaitUntil(condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + AWAIT_TIMEOUT_MS
    while (!condition()) {
      if (System.currentTimeMillis() > deadline) {
        throw AssertionError("Condition not met within ${AWAIT_TIMEOUT_MS}ms")
      }
      Thread.sleep(10)
    }
  }
}
