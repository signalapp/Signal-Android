/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import io.mockk.every
import io.mockk.mockk
import org.junit.Test
import org.thoughtcrime.securesms.conversation.ConversationItemDisplayMode
import org.thoughtcrime.securesms.conversation.ConversationMessage
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.util.StickyHeaderDecoration
import java.util.Calendar

class ConversationDateHeaderAdapterTest {

  private val dayOne = timestamp(2026, Calendar.MARCH, 1)
  private val dayTwo = timestamp(2026, Calendar.MARCH, 2)

  @Test
  fun `positions outside the list have no header`() {
    val headers = ConversationDateHeaderAdapter(adapter(ConversationItemDisplayMode.Starred, message(conversationTimestamp = dayOne)), false)

    assertThat(headers.getHeaderId(-1)).isEqualTo(StickyHeaderDecoration.StickyHeaderAdapter.NO_HEADER_ID)
    assertThat(headers.getHeaderId(1)).isEqualTo(StickyHeaderDecoration.StickyHeaderAdapter.NO_HEADER_ID)
  }

  @Test
  fun `standard modes group by conversation timestamp`() {
    val headers = ConversationDateHeaderAdapter(
      adapter(
        ConversationItemDisplayMode.Condensed(ConversationItemDisplayMode.MessageMode.STANDARD),
        message(conversationTimestamp = dayOne, dateSent = dayTwo),
        message(conversationTimestamp = dayOne, dateSent = dayOne)
      ),
      false
    )

    assertThat(headers.getHeaderId(0)).isEqualTo(headers.getHeaderId(1))
  }

  @Test
  fun `edit history groups by date sent`() {
    val headers = ConversationDateHeaderAdapter(
      adapter(
        ConversationItemDisplayMode.EditHistory,
        message(conversationTimestamp = dayOne, dateSent = dayTwo),
        message(conversationTimestamp = dayOne, dateSent = dayOne)
      ),
      false
    )

    assertThat(headers.getHeaderId(0)).isNotEqualTo(headers.getHeaderId(1))
  }

  @Test
  fun `scheduled messages group by scheduled date`() {
    val headers = ConversationDateHeaderAdapter(
      adapter(
        ConversationItemDisplayMode.Condensed(ConversationItemDisplayMode.MessageMode.SCHEDULED),
        message(conversationTimestamp = dayOne, scheduledDate = dayTwo),
        message(conversationTimestamp = dayOne, scheduledDate = dayOne)
      ),
      false
    )

    assertThat(headers.getHeaderId(0)).isNotEqualTo(headers.getHeaderId(1))
  }

  private fun adapter(displayMode: ConversationItemDisplayMode, vararg messages: ConversationMessage): ConversationAdapterV2 {
    return mockk {
      every { this@mockk.displayMode } returns displayMode
      every { itemCount } returns messages.size
      messages.forEachIndexed { index, message -> every { getConversationMessage(index) } returns message }
    }
  }

  private fun message(conversationTimestamp: Long, dateSent: Long = conversationTimestamp, scheduledDate: Long = -1): ConversationMessage {
    val record = mockk<MmsMessageRecord> {
      every { this@mockk.dateSent } returns dateSent
      every { this@mockk.scheduledDate } returns scheduledDate
    }

    return mockk {
      every { this@mockk.conversationTimestamp } returns conversationTimestamp
      every { messageRecord } returns record
    }
  }

  private fun timestamp(year: Int, month: Int, day: Int): Long {
    return Calendar.getInstance().apply { set(year, month, day, 12, 0, 0) }.timeInMillis
  }
}
