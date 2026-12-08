/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.appsettings.editprofile

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeDown
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isGreaterThan
import assertk.assertions.isTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w360dp-h640dp-xhdpi")
class AvatarPreviewScreenTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val events = mutableListOf<AvatarPreviewEvent>()

  private fun setContent(toolbarVisible: Boolean = true, avatar: @Composable (Modifier) -> Unit = {}) {
    composeTestRule.setContent {
      AvatarPreviewScreen(title = "Peter Parker", toolbarVisible = toolbarVisible, onEvent = { events += it }, avatar = avatar)
    }
  }

  private fun setContentWithImage() {
    setContent(avatar = { modifier -> Box(modifier = modifier.testTag(IMAGE)) })
  }

  private fun imageWidth(): Float = composeTestRule.onNodeWithTag(IMAGE).fetchSemanticsNode().boundsInRoot.width

  /** NaN compares greater than any number, so an unusable width has to be ruled out before comparing. */
  private fun assertZoomedIn(restingWidth: Float) {
    val width = imageWidth()
    assertThat(width.isFinite(), "finite width").isTrue()
    assertThat(width).isGreaterThan(restingWidth)
  }

  @Test
  fun `the back button navigates back`() {
    setContent()

    composeTestRule.onNodeWithTag(AvatarPreviewTestTags.BUTTON_BACK).performClick()

    assertThat(events).containsExactly(AvatarPreviewEvent.NavigateBackClicked)
  }

  @Test
  fun `tapping the avatar toggles the toolbar`() {
    setContent()

    composeTestRule.onNodeWithTag(AvatarPreviewTestTags.AVATAR).performClick()
    composeTestRule.mainClock.advanceTimeBy(500)

    assertThat(events).containsExactly(AvatarPreviewEvent.AvatarClicked)
  }

  @Test
  fun `tapping beside the avatar toggles the toolbar`() {
    setContent()

    composeTestRule.onNodeWithTag(AvatarPreviewTestTags.GESTURE_AREA).performTouchInput { click(Offset(centerX, bottom - 10f)) }
    composeTestRule.mainClock.advanceTimeBy(500)

    assertThat(events).containsExactly(AvatarPreviewEvent.AvatarClicked)
  }

  @Test
  fun `double-tapping beside the avatar zooms in`() {
    setContentWithImage()
    val restingWidth = imageWidth()

    composeTestRule.onNodeWithTag(AvatarPreviewTestTags.GESTURE_AREA).performTouchInput { doubleClick(Offset(centerX, bottom - 10f)) }
    composeTestRule.waitForIdle()

    assertZoomedIn(restingWidth)
  }

  @Test
  fun `lifting the fingers after a pinch leaves the avatar zoomed`() {
    setContentWithImage()
    val restingWidth = imageWidth()

    composeTestRule.onNodeWithTag(AvatarPreviewTestTags.AVATAR).performTouchInput {
      pinch(
        start0 = center - Offset(20f, 0f),
        end0 = center - Offset(200f, 0f),
        start1 = center + Offset(20f, 0f),
        end1 = center + Offset(200f, 0f)
      )
    }
    composeTestRule.waitForIdle()

    assertZoomedIn(restingWidth)
  }

  @Test
  fun `dragging the avatar away dismisses it`() {
    setContent()

    composeTestRule.onNodeWithTag(AvatarPreviewTestTags.AVATAR).performTouchInput { swipeDown(startY = centerY, endY = bottom, durationMillis = 300) }
    composeTestRule.waitForIdle()

    assertThat(events).containsExactly(AvatarPreviewEvent.AvatarDraggedAway)
  }

  @Test
  fun `the toolbar shows the user's name`() {
    setContent()

    composeTestRule.onNodeWithTag(AvatarPreviewTestTags.TITLE).assertIsDisplayed()
  }

  @Test
  fun `a hidden toolbar has no back button`() {
    setContent(toolbarVisible = false)

    composeTestRule.onNodeWithTag(AvatarPreviewTestTags.BUTTON_BACK).assertDoesNotExist()
  }

  companion object {
    private const val IMAGE = "image"
  }
}
