/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation

import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.recipients.Recipient

@Suppress("ClassName")
class MenuStateTest_replyPrivately {

  private val author: Recipient = mockk()
  private val group: Recipient = mockk()
  private val message: MessageRecord = mockk()

  @Before
  fun setUp() {
    mockkStatic(RemoteConfig::class)
    every { RemoteConfig.replyPrivately } returns true

    every { author.isSelf } returns false
    every { author.isBlocked } returns false

    every { group.isPushGroup } returns true
    every { group.isActiveGroup } returns true

    every { message.fromRecipient } returns author
    every { message.isOutgoing } returns false
    every { message.isRemoteDelete } returns false
    every { message.isPending } returns false
    every { message.isFailed } returns false
    every { message.isSecure } returns true
  }

  @After
  fun tearDown() {
    unmockkStatic(RemoteConfig::class)
  }

  @Test
  fun `incoming group message can be replied to privately`() {
    assertThat(canReplyPrivately()).isTrue()
  }

  @Test
  fun `group the user has left still allows a private reply`() {
    every { group.isActiveGroup } returns false

    assertThat(canReplyPrivately()).isTrue()
  }

  @Test
  fun `flag off hides the action`() {
    every { RemoteConfig.replyPrivately } returns false

    assertThat(canReplyPrivately()).isFalse()
  }

  @Test
  fun `1-1 chat hides the action`() {
    every { group.isPushGroup } returns false

    assertThat(canReplyPrivately()).isFalse()
  }

  @Test
  fun `own message hides the action`() {
    every { message.isOutgoing } returns true
    every { author.isSelf } returns true

    assertThat(canReplyPrivately()).isFalse()
  }

  @Test
  fun `blocked author hides the action`() {
    every { author.isBlocked } returns true

    assertThat(canReplyPrivately()).isFalse()
  }

  @Test
  fun `deleted message hides the action`() {
    every { message.isRemoteDelete } returns true

    assertThat(canReplyPrivately()).isFalse()
  }

  @Test
  fun `message with a pending admin delete hides the action`() {
    every { message.isPending } returns true

    assertThat(canReplyPrivately()).isFalse()
  }

  @Test
  fun `message with a failed admin delete hides the action`() {
    every { message.isFailed } returns true

    assertThat(canReplyPrivately()).isFalse()
  }

  @Test
  fun `update message hides the action`() {
    assertThat(canReplyPrivately(actionMessage = true)).isFalse()
  }

  @Test
  fun `pending message request hides the action`() {
    assertThat(canReplyPrivately(isDisplayingMessageRequest = true)).isFalse()
  }

  private fun canReplyPrivately(actionMessage: Boolean = false, isDisplayingMessageRequest: Boolean = false): Boolean {
    return MenuState.canReplyPrivately(group, actionMessage, message, isDisplayingMessageRequest)
  }
}
