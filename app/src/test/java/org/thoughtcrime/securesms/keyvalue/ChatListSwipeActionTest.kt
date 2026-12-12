/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.keyvalue

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test
import org.thoughtcrime.securesms.keyvalue.SettingsValues.ChatListSwipeAction

class ChatListSwipeActionTest {

  @Test
  fun `serialize and deserialize round trip for every action`() {
    for (action in ChatListSwipeAction.entries) {
      assertThat(ChatListSwipeAction.deserialize(action.serialize(), ChatListSwipeAction.NONE)).isEqualTo(action)
    }
  }

  @Test
  fun `persisted codes are stable`() {
    // These values are written to the key-value store; renumbering them would
    // silently change every user's configured swipe actions.
    assertThat(ChatListSwipeAction.NONE.serialize()).isEqualTo(0)
    assertThat(ChatListSwipeAction.ARCHIVE.serialize()).isEqualTo(1)
    assertThat(ChatListSwipeAction.MARK_UNREAD.serialize()).isEqualTo(2)
    assertThat(ChatListSwipeAction.MUTE.serialize()).isEqualTo(3)
    assertThat(ChatListSwipeAction.PIN.serialize()).isEqualTo(4)
  }

  @Test
    assertThat(ChatListSwipeAction.deserialize(99, ChatListSwipeAction.ARCHIVE)).isEqualTo(ChatListSwipeAction.ARCHIVE)
    assertThat(ChatListSwipeAction.deserialize(-1, ChatListSwipeAction.NONE)).isEqualTo(ChatListSwipeAction.NONE)
  }
}
