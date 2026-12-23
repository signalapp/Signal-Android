/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.notifications.v2

import android.app.Application
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.thoughtcrime.securesms.keyvalue.SettingsValues
import org.thoughtcrime.securesms.service.KeyCachingService
import org.thoughtcrime.securesms.testutil.MockSignalStoreRule

class DefaultMessageNotifierTest {

  @get:Rule
  val signalStore = MockSignalStoreRule(relaxed = setOf(SettingsValues::class))

  private lateinit var notifier: DefaultMessageNotifier

  @Before
  fun setUp() {
    mockkStatic(KeyCachingService::class)
    every { KeyCachingService.isLocked(any()) } returns false

    notifier = DefaultMessageNotifier(mockk<Application>(relaxed = true))
  }

  @After
  fun tearDown() {
    unmockkStatic(KeyCachingService::class)
  }

  @Test
  fun `clearVisibleThread clears when given an equal but different instance`() {
    notifier.setVisibleThread(ConversationId.forConversation(1))

    notifier.clearVisibleThread(ConversationId.forConversation(1))

    assertThat(notifier.visibleThread.isPresent).isFalse()
  }

  @Test
  fun `clearVisibleThread does not clear a different visible thread`() {
    notifier.setVisibleThread(ConversationId.forConversation(2))

    notifier.clearVisibleThread(ConversationId.forConversation(1))

    assertThat(notifier.visibleThread.get()).isEqualTo(ConversationId.forConversation(2))
  }
}
