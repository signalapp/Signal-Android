/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.core.view.children
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.ui.compose.theme.SignalTheme
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.conversationlist.chatfilter.ConversationListFilterPullView
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule
import org.thoughtcrime.securesms.testutil.SignalStoreRule

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ChatListPullToFilterTest {

  companion object {
    private const val LIST = "list"
  }

  @get:Rule(order = 0)
  val dependencies: RuleChain = RuleChain
    .outerRule(MockAppDependenciesRule())
    .around(SignalStoreRule())

  @get:Rule(order = 1)
  val composeTestRule = createAndroidComposeRule<ComponentActivity>()

  private var isFiltered by mutableStateOf(false)

  @Test
  fun `the latch has no view while the list is at rest and unfiltered`() {
    setContent()

    assertThat(hasPullView()).isFalse()
  }

  @Test
  fun `a list that starts out filtered has the latch's view from the start`() {
    isFiltered = true
    setContent()

    assertThat(hasPullView()).isTrue()
  }

  @Test
  fun `pulling the list down brings in the latch's view`() {
    setContent()

    composeTestRule.onNodeWithTag(LIST).performTouchInput { swipeDown() }
    composeTestRule.waitForIdle()

    assertThat(hasPullView()).isTrue()
  }

  @Test
  fun `turning the filter on from elsewhere brings in the latch's view`() {
    setContent()

    isFiltered = true
    composeTestRule.waitForIdle()

    assertThat(hasPullView()).isTrue()
  }

  private fun setContent() {
    composeTestRule.activity.setTheme(R.style.TextSecure_LightTheme)
    composeTestRule.setContent {
      SignalTheme {
        PullToFilter(isFiltered = isFiltered, enabled = true, onEvent = {}, modifier = Modifier.fillMaxSize()) {
          LazyColumn(
            modifier = Modifier
              .fillMaxSize()
              .testTag(LIST)
          ) {
            items(30) { index -> Text(text = "Row $index", modifier = Modifier.height(64.dp)) }
          }
        }
      }
    }
  }

  private fun hasPullView(): Boolean = composeTestRule.activity.window.decorView.containsPullView()

  private fun View.containsPullView(): Boolean {
    return this is ConversationListFilterPullView || (this is ViewGroup && children.any { it.containsPullView() })
  }
}
