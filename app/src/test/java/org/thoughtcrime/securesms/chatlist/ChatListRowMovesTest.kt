/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Test
import org.thoughtcrime.securesms.chatlist.ChatListTestData.thread

class ChatListRowMovesTest {

  @Test
  fun `a chat that changed and moved counts`() {
    val old = listOf(thread(1), thread(2), thread(3))
    val new = listOf(thread(3, unreadCount = 1), thread(1), thread(2))

    assertThat(ChatListRowMoves.changedRowMoved(old, new)).isTrue()
  }

  @Test
  fun `a chat that changed in place does not count`() {
    val old = listOf(thread(1), thread(2))
    val new = listOf(thread(1, unreadCount = 1), thread(2))

    assertThat(ChatListRowMoves.changedRowMoved(old, new)).isFalse()
  }

  @Test
  fun `chats that only shuffle around do not count`() {
    val old = listOf(thread(1), thread(2), thread(3))
    val new = listOf(thread(2), thread(3), thread(1))

    assertThat(ChatListRowMoves.changedRowMoved(old, new)).isFalse()
  }

  @Test
  fun `rows shifting to fill the place of one that went away do not count`() {
    val old = listOf(thread(1), thread(2), thread(3))
    val new = listOf(thread(1), thread(3))

    assertThat(ChatListRowMoves.changedRowMoved(old, new)).isFalse()
  }

  @Test
  fun `a new chat arriving at the top does not count`() {
    val old = listOf(thread(1), thread(2))
    val new = listOf(thread(9), thread(1), thread(2))

    assertThat(ChatListRowMoves.changedRowMoved(old, new)).isFalse()
  }

  @Test
  fun `rows that are not loaded are ignored`() {
    val old = listOf(thread(1), null, thread(3))
    val new = listOf(null, thread(3, unreadCount = 2), thread(1))

    assertThat(ChatListRowMoves.changedRowMoved(old, new)).isTrue()
  }

  @Test
  fun `the first rows to arrive do not count`() {
    assertThat(ChatListRowMoves.changedRowMoved(emptyList(), listOf(thread(1)))).isFalse()
  }

  @Test
  fun `a row that has gone counts as removed`() {
    val old = listOf(thread(1), thread(2))
    val new = listOf(thread(2))

    assertThat(ChatListRowMoves.removedKeys(old, new)).isEqualTo(setOf(thread(1).key))
  }

  @Test
  fun `rows that only change, move or arrive are not removals`() {
    val old = listOf(thread(1), thread(2))
    val new = listOf(thread(3), thread(2, unreadCount = 4), thread(1))

    assertThat(ChatListRowMoves.removedKeys(old, new)).isEmpty()
  }

  @Test
  fun `a row that is no longer loaded after a reload is not a removal`() {
    val old = listOf(thread(1), thread(2), thread(3), thread(4))
    val new = listOf(thread(1), thread(2), null, null)

    assertThat(ChatListRowMoves.removedKeys(old, new)).isEmpty()
  }

  @Test
  fun `a row that has gone is still a removal when rows further off are no longer loaded`() {
    val old = listOf(thread(1), thread(2), thread(3), thread(4), thread(5))
    val new = listOf(thread(1), thread(3), null, null)

    assertThat(ChatListRowMoves.removedKeys(old, new)).isEqualTo(setOf(thread(2).key))
  }

  @Test
  fun `every row counts as removed when the list empties`() {
    val old = listOf(thread(1), thread(2))

    assertThat(ChatListRowMoves.removedKeys(old, emptyList())).isEqualTo(setOf(thread(1).key, thread(2).key))
  }

  @Test
  fun `a row that was still loading is not a removal when its chat takes its place`() {
    val old = listOf(thread(1), null)
    val new = listOf(thread(1), thread(2))

    assertThat(ChatListRowMoves.removedKeys(old, new)).isEmpty()
  }
}
