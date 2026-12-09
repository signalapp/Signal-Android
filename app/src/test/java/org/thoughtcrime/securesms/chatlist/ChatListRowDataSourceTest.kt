/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import io.mockk.every
import io.mockk.mockk
import org.junit.Test
import org.signal.paging.PagedDataSource
import org.thoughtcrime.securesms.chatlist.ChatListTestData.thread
import org.thoughtcrime.securesms.conversationlist.model.Conversation

class ChatListRowDataSourceTest {

  private val first = mockk<Conversation>()
  private val second = mockk<Conversation>()
  private val signal = PagedDataSource.CancellationSignal { false }

  private val delegate = mockk<PagedDataSource<Long, Conversation>> {
    every { size() } returns 40
    every { load(15, 2, 40, signal) } returns listOf(first, second)
  }

  private val dataSource = ChatListRowDataSource(
    delegate = delegate,
    map = { if (it === first) thread(1) else ChatListRow.ArchivedFooter(archivedCount = 5) }
  )

  @Test
  fun `size is the size of the conversations it pages`() {
    assertThat(dataSource.size()).isEqualTo(40)
  }

  @Test
  fun `load maps the page it is asked for, in order`() {
    assertThat(dataSource.load(15, 2, 40, signal)).containsExactly(thread(1), ChatListRow.ArchivedFooter(archivedCount = 5))
  }

  @Test
  fun `rows are keyed by their own key`() {
    assertThat(dataSource.getKey(thread(9))).isEqualTo(9L)
    assertThat(dataSource.getKey(ChatListRow.Empty)).isEqualTo(ChatListRow.Empty.key)
  }
}
