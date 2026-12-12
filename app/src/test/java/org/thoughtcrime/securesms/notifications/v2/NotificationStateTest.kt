/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.notifications.v2

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import io.mockk.every
import io.mockk.mockk
import org.junit.Test
import org.thoughtcrime.securesms.recipients.Recipient

class NotificationStateTest {

  private val self: Recipient = mockk { every { isSelf } returns true }
  private val other: Recipient = mockk { every { isSelf } returns false }
  private val threadRecipient: Recipient = mockk { every { isGroup } returns false }

  @Test
  fun `withoutNewIncomingNotifications drops conversations that only have new incoming items`() {
    val state = stateOf(conversation(1, item(isNew = true, author = other)))

    val filtered = state.withoutNewIncomingNotifications()

    assertThat(filtered.conversations).isEmpty()
  }

  @Test
  fun `withoutNewIncomingNotifications keeps already notified items in a conversation with new items`() {
    val old = item(isNew = false, author = other, timestamp = 1)
    val new = item(isNew = true, author = other, timestamp = 2)
    val state = stateOf(conversation(1, old, new))

    val filtered = state.withoutNewIncomingNotifications()

    assertThat(filtered.conversations.single().notificationItems).containsExactly(old)
    assertThat(filtered.conversations.single().mostRecentNotification).isSameInstanceAs(old)
  }

  @Test
  fun `withoutNewIncomingNotifications keeps new items authored by self`() {
    val conversation = conversation(1, item(isNew = true, author = self))
    val state = stateOf(conversation)

    val filtered = state.withoutNewIncomingNotifications()

    assertThat(filtered.conversations.single()).isSameInstanceAs(conversation)
  }

  @Test
  fun `withoutNewIncomingNotifications leaves conversations without new items untouched`() {
    val conversation = conversation(1, item(isNew = false, author = other))
    val state = stateOf(conversation, conversation(2, item(isNew = true, author = other)))

    val filtered = state.withoutNewIncomingNotifications()

    assertThat(filtered.conversations).containsExactly(conversation)
  }

  @Test
  fun `getFirstConversationWithNewIncomingNotification returns the conversation holding a new incoming item`() {
    val state = stateOf(
      conversation(1, item(isNew = false, author = other)),
      conversation(2, item(isNew = true, author = self)),
      conversation(3, item(isNew = true, author = other))
    )

    assertThat(state.getFirstConversationWithNewIncomingNotification()).isEqualTo(ConversationId.forConversation(3))
  }

  @Test
  fun `getFirstConversationWithNewIncomingNotification returns null when nothing is new and incoming`() {
    val state = stateOf(
      conversation(1, item(isNew = false, author = other)),
      conversation(2, item(isNew = true, author = self))
    )

    assertThat(state.getFirstConversationWithNewIncomingNotification()).isNull()
  }

  @Test
  fun `getNewIncomingNotificationIds returns ids of new incoming items, including ids shared with already notified items`() {
    val state = stateOf(
      conversation(1, item(isNew = false, author = other, id = 10), item(isNew = true, author = other, id = 10, timestamp = 2)),
      conversation(2, item(isNew = true, author = other, id = 20))
    )

    assertThat(state.getNewIncomingNotificationIds()).containsExactlyInAnyOrder(10L, 20L)
  }

  @Test
  fun `getNewIncomingNotificationIds ignores self authored and already notified items`() {
    val state = stateOf(
      conversation(1, item(isNew = false, author = other, id = 10)),
      conversation(2, item(isNew = true, author = self, id = 20))
    )

    assertThat(state.getNewIncomingNotificationIds()).isEmpty()
  }

  @Test
  fun `capped conversation preserves total message count, earliest timestamp, and new flag`() {
    val displayed = listOf(
      item(isNew = false, author = other, timestamp = 100, id = 8725),
      item(isNew = false, author = other, timestamp = 101, id = 8726)
    )
    val conversation = NotificationConversation(
      recipient = threadRecipient,
      thread = ConversationId.forConversation(1),
      notificationItems = displayed,
      totalMessageCount = 8726,
      earliestTimestamp = 1,
      hasNewNotification = true
    )
    val state = stateOf(conversation)

    assertThat(conversation.messageCount).isEqualTo(8726)
    assertThat(conversation.earliestTimestamp).isEqualTo(1L)
    assertThat(conversation.hasNewNotifications()).isTrue()
    assertThat(state.messageCount).isEqualTo(8726)
  }

  @Test
  fun `withoutNewIncomingNotifications adjusts the total count of a capped conversation`() {
    val old = item(isNew = false, author = other, timestamp = 100, id = 8725)
    val new = item(isNew = true, author = other, timestamp = 101, id = 8726)
    val conversation = NotificationConversation(
      recipient = threadRecipient,
      thread = ConversationId.forConversation(1),
      notificationItems = listOf(old, new),
      totalMessageCount = 8726,
      earliestTimestamp = 1,
      hasNewNotification = true
    )

    val filtered = stateOf(conversation).withoutNewIncomingNotifications()

    assertThat(filtered.conversations.single().notificationItems).containsExactly(old)
    assertThat(filtered.conversations.single().messageCount).isEqualTo(8725)
    assertThat(filtered.conversations.single().earliestTimestamp).isEqualTo(1L)
    assertThat(filtered.conversations.single().hasNewNotifications()).isFalse()
  }

  private fun stateOf(vararg conversations: NotificationConversation): NotificationState {
    return NotificationState(conversations.toList(), emptyList(), emptyList(), emptyList())
  }

  private fun conversation(threadId: Long, vararg items: NotificationItem): NotificationConversation {
    return NotificationConversation(threadRecipient, ConversationId.forConversation(threadId), items.toList())
  }

  private fun item(isNew: Boolean, author: Recipient, timestamp: Long = 1, id: Long = 0): NotificationItem {
    return mockk {
      every { this@mockk.id } returns id
      every { isNewNotification } returns isNew
      every { authorRecipient } returns author
      every { this@mockk.timestamp } returns timestamp
      every { isJoined } returns false
    }
  }
}
