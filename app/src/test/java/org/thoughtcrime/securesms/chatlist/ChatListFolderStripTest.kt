/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import android.app.Application
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isCloseTo
import assertk.assertions.isGreaterThanOrEqualTo
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.ui.compose.theme.SignalTheme
import org.signal.emoji.EmojiDependenciesRule
import org.thoughtcrime.securesms.main.rememberScrollTint
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule
import org.thoughtcrime.securesms.testutil.SignalStoreRule

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ChatListFolderStripTest {

  companion object {
    private val NARROW = 150.dp
    private val WIDE = 360.dp
  }

  @get:Rule
  val composeTestRule = createComposeRule()

  @get:Rule
  val dependencies: RuleChain = RuleChain
    .outerRule(MockAppDependenciesRule())
    .around(SignalStoreRule())
    .around(EmojiDependenciesRule(ApplicationProvider.getApplicationContext()))

  private var selectedIndex by mutableIntStateOf(0)

  @Test
  fun `selecting a folder brings the one after it just into view, even when that one was not laid out`() {
    setContent(width = NARROW)
    composeTestRule.onNodeWithTag(ChatListTestTags.folder(2)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(ChatListTestTags.folder(3)).assertDoesNotExist()

    selectedIndex = 2
    composeTestRule.waitForIdle()

    val selected = composeTestRule.onNodeWithTag(ChatListTestTags.folder(2)).getBoundsInRoot()
    val next = composeTestRule.onNodeWithTag(ChatListTestTags.folder(3)).getBoundsInRoot()

    assertThat(selected.left.value).isGreaterThanOrEqualTo(0f)
    assertThat((next.right + 16.dp).value).isCloseTo(NARROW.value, delta = 1f)
  }

  @Test
  fun `selecting a folder whose neighbours are already in view does not scroll the strip`() {
    setContent(width = WIDE)
    val before = composeTestRule.onNodeWithTag(ChatListTestTags.folder(0)).getBoundsInRoot()

    selectedIndex = 1
    composeTestRule.waitForIdle()

    assertThat(composeTestRule.onNodeWithTag(ChatListTestTags.folder(0)).getBoundsInRoot().left.value).isCloseTo(before.left.value, delta = 0.5f)
  }

  private fun setContent(width: Dp) {
    composeTestRule.setContent {
      SignalTheme {
        ChatListFolderStrip(
          folders = List(8) { index ->
            ChatListFolder(id = index.toLong(), name = "Folder number $index", isAllChats = false, unreadCount = 0, isEmpty = false, isMuted = false, isSelected = index == selectedIndex)
          },
          menuFolderId = null,
          scrollTint = rememberScrollTint(isScrolled = false),
          onEvent = {},
          modifier = Modifier.width(width)
        )
      }
    }
  }
}
