/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import android.app.Application
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.database.update
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import kotlin.time.Duration.Companion.days

@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class ThreadTableTest_trimAllThreads {

  @get:Rule
  val recipients = RecipientTestRule()

  private lateinit var alice: RecipientId
  private lateinit var bob: RecipientId

  @Before
  fun setUp() {
    alice = recipients.createRecipient("Alice")
    bob = recipients.createRecipient("Bob")
  }

  @Test
  fun `trims messages before the date and keeps newer ones`() {
    val old = insertMessage(alice, ageDays = 40)
    val recent = insertMessage(alice, ageDays = 1)

    SignalDatabase.threads.trimAllThreads(ThreadTable.NO_TRIM_MESSAGE_COUNT_SET, cutoff())

    assertThat(messageExists(old)).isFalse()
    assertThat(messageExists(recent)).isTrue()
  }

  @Test
  fun `skips abandoned row cleanup when nothing was trimmed`() {
    insertMessage(alice, ageDays = 1)
    val abandoned = insertAbandonedMessage(bob)

    SignalDatabase.threads.trimAllThreads(ThreadTable.NO_TRIM_MESSAGE_COUNT_SET, cutoff())

    assertThat(messageExists(abandoned)).isTrue()
  }

  @Test
  fun `cleans up abandoned rows when something was trimmed`() {
    val old = insertMessage(alice, ageDays = 40)
    val abandoned = insertAbandonedMessage(bob)

    SignalDatabase.threads.trimAllThreads(ThreadTable.NO_TRIM_MESSAGE_COUNT_SET, cutoff())

    assertThat(messageExists(old)).isFalse()
    assertThat(messageExists(abandoned)).isFalse()
  }

  private fun cutoff(): Long {
    return System.currentTimeMillis() - 30.days.inWholeMilliseconds
  }

  private fun insertMessage(recipientId: RecipientId, ageDays: Int): Long {
    val messageId = recipients.insertOutgoingMessage(recipientId)

    SignalDatabase.messages.writableDatabase
      .update(MessageTable.TABLE_NAME)
      .values(MessageTable.DATE_RECEIVED to System.currentTimeMillis() - ageDays.days.inWholeMilliseconds)
      .where("${MessageTable.ID} = ?", messageId)
      .run()

    return messageId
  }

  private fun insertAbandonedMessage(recipientId: RecipientId): Long {
    val messageId = insertMessage(recipientId, ageDays = 1)
    val threadId = SignalDatabase.messages.getThreadIdForMessage(messageId)

    SignalDatabase.threads.writableDatabase
      .update(ThreadTable.TABLE_NAME)
      .values(ThreadTable.ACTIVE to 0)
      .where("${ThreadTable.ID} = ?", threadId)
      .run()

    return messageId
  }

  private fun messageExists(messageId: Long): Boolean {
    return SignalDatabase.messages.getMessageRecordOrNull(messageId) != null
  }
}
