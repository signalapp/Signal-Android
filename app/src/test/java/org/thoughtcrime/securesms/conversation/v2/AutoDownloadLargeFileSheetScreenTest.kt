/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import assertk.assertThat
import assertk.assertions.containsExactly
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.util.ByteSize
import org.signal.core.util.mebiBytes

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AutoDownloadLargeFileSheetScreenTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val events = mutableListOf<AutoDownloadLargeFileEvent>()

  @Test
  fun `clicking don't auto-download emits DontAutoDownloadClicked`() {
    setContent(createState())

    composeTestRule.onNodeWithTag(AutoDownloadLargeFileTestTags.BUTTON_DONT_AUTO_DOWNLOAD).performClick()

    assertThat(events).containsExactly(AutoDownloadLargeFileEvent.DontAutoDownloadClicked)
  }

  @Test
  fun `clicking auto-download emits AutoDownloadClicked`() {
    setContent(createState())

    composeTestRule.onNodeWithTag(AutoDownloadLargeFileTestTags.BUTTON_AUTO_DOWNLOAD).performClick()

    assertThat(events).containsExactly(AutoDownloadLargeFileEvent.AutoDownloadClicked)
  }

  @Test
  fun `body shows the max auto-download size`() {
    setContent(createState(autoDownloadMaxBytes = 200.mebiBytes))

    composeTestRule.onNodeWithText("200 MB", substring = true).assertIsDisplayed()
  }

  private fun setContent(state: AutoDownloadLargeFileViewModel.AutoDownloadState) {
    composeTestRule.setContent {
      AutoDownloadLargeFileSheet(
        state = state,
        onEvent = { events += it }
      )
    }
  }

  private fun createState(
    autoDownloadMaxBytes: ByteSize = 200.mebiBytes
  ): AutoDownloadLargeFileViewModel.AutoDownloadState {
    return AutoDownloadLargeFileViewModel.AutoDownloadState(
      autoDownloadMaxBytes = autoDownloadMaxBytes
    )
  }
}
