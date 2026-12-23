/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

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
import org.signal.core.util.requireLong
import org.thoughtcrime.securesms.testutil.RecipientTestRule

@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class RecipientTableTest_getAllContactsWithoutThreads {

  @get:Rule
  val recipients = RecipientTestRule()

  @Test
  fun `includes profile-sharing recipient without a thread`() {
    val alice = recipients.createRecipient("Alice Anderson", profileSharing = true)

    assertThat(query("Alice")).containsExactlyInAnyOrder(alice)
  }

  @Test
  fun `includes system contact without profile sharing`() {
    val alice = recipients.createRecipient("Alice Anderson", profileSharing = false)
    SignalDatabase.recipients.setSystemContactName(alice, "Alice Anderson")

    assertThat(query("Alice")).containsExactlyInAnyOrder(alice)
  }

  @Test
  fun `excludes non-contact after their conversation is deleted`() {
    val stranger = recipients.createRecipient("Alice Anderson", profileSharing = false)
    recipients.insertIncomingMessage(stranger)
    val threadId = SignalDatabase.threads.getThreadIdFor(stranger)!!

    SignalDatabase.threads.deleteConversation(threadId, syncThreadDelete = false)

    assertThat(query("Alice")).isEmpty()
  }

  @Test
  fun `excludes contact with an active thread`() {
    val alice = recipients.createRecipient("Alice Anderson", profileSharing = true)
    recipients.insertIncomingMessage(alice)

    assertThat(query("Alice")).isEmpty()
  }

  @Test
  fun `excludes blocked contact`() {
    val blocked = recipients.createRecipient("Alice Anderson", profileSharing = true)
    SignalDatabase.recipients.setBlocked(blocked, true, 0)

    assertThat(query("Alice")).isEmpty()
  }

  @Test
  fun `excludes hidden contact`() {
    val hidden = recipients.createRecipient("Alice Anderson", profileSharing = true)
    SignalDatabase.recipients.markHidden(hidden)

    assertThat(query("Alice")).isEmpty()
  }

  private fun query(text: String): List<RecipientId> {
    return SignalDatabase.recipients.getAllContactsWithoutThreads(text, 100).use { cursor ->
      generateSequence { if (cursor.moveToNext()) RecipientId.from(cursor.requireLong(RecipientTable.ID)) else null }.toList()
    }
  }
}
