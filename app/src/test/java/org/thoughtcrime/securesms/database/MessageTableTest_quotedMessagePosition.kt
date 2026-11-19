/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import android.app.Application
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.RecipientTestRule

@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class MessageTableTest_quotedMessagePosition {

  @get:Rule
  val recipients = RecipientTestRule()

  private lateinit var alice: RecipientId
  private lateinit var group: RecipientTestRule.TestGroupInfo
  private var aliceThreadId: Long = 0
  private var groupThreadId: Long = 0

  @Before
  fun setUp() {
    alice = recipients.createRecipient("Alice Android")
    group = recipients.createGroup(alice)
    aliceThreadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(alice))
    groupThreadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(group.recipientId))
  }

  @Test
  fun positionCountsNewerMessagesInTheSameThread() {
    insertGroupMessage(sentTimeMillis = 1000)
    insertGroupMessage(sentTimeMillis = 2000)
    insertGroupMessage(sentTimeMillis = 3000)

    assertThat(SignalDatabase.messages.getQuotedMessagePosition(groupThreadId, 1000, alice)).isEqualTo(2)
    assertThat(SignalDatabase.messages.getQuotedMessagePosition(groupThreadId, 3000, alice)).isEqualTo(0)
  }

  @Test
  fun messageInAnotherThreadIsNotFound() {
    insertGroupMessage(sentTimeMillis = 1000)

    assertThat(SignalDatabase.messages.getQuotedMessagePosition(aliceThreadId, 1000, alice)).isEqualTo(-1)
  }

  @Test
  fun unknownMessageIsNotFound() {
    insertGroupMessage(sentTimeMillis = 1000)

    assertThat(SignalDatabase.messages.getQuotedMessagePosition(groupThreadId, 5000, alice)).isEqualTo(-1)
  }

  private fun insertGroupMessage(sentTimeMillis: Long) {
    val message = IncomingMessage(
      type = MessageType.NORMAL,
      from = alice,
      sentTimeMillis = sentTimeMillis,
      serverTimeMillis = sentTimeMillis,
      receivedTimeMillis = sentTimeMillis,
      groupId = group.groupId,
      body = "message at $sentTimeMillis"
    )
    SignalDatabase.messages.insertMessageInbox(message, groupThreadId).get()
  }
}
