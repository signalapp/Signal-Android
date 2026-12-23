/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.ui.compose.keyboard

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w360dp-h640dp-xhdpi")
class KeyboardSheetScaffoldTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val actions = mutableListOf<KeyboardSheetAction>()

  @Test
  fun `a keyboard that settles undisturbed is reported shown`() {
    val controller = KeyboardSheetController(initialKeyboardHeightPx = KEYBOARD_HEIGHT_PX)
    setContent(controller)

    controller.show(KEY)
    composeTestRule.waitForIdle()

    assertThat(actions).isEqualTo(listOf(KeyboardSheetAction.KeyboardShown(KEY)))
  }

  @Test
  fun `a drag that interrupts the sheet arriving still reports the keyboard shown`() {
    val controller = KeyboardSheetController(initialKeyboardHeightPx = KEYBOARD_HEIGHT_PX)
    setContent(controller)

    composeTestRule.mainClock.autoAdvance = false
    controller.show(KEY)
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(ARRIVAL_INTERRUPT_MS)
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag(DRAG_TAG).performTouchInput {
      swipe(start = center, end = center - Offset(0f, DRAG_DISTANCE.toPx()), durationMillis = 100)
    }

    composeTestRule.mainClock.autoAdvance = true
    composeTestRule.waitForIdle()

    assertThat(actions).isEqualTo(listOf(KeyboardSheetAction.KeyboardShown(KEY)))
    assertThat(controller.isExpanded).isTrue()
  }

  private fun setContent(controller: KeyboardSheetController) {
    composeTestRule.setContent {
      KeyboardSheetScaffold(
        controller = controller,
        onAction = { actions += it },
        keyboardsProvider = {
          keyboard(key = KEY, expandable = true) {
            Column(modifier = Modifier.fillMaxSize()) {
              KeyboardSheetDragRegion {
                Box(
                  modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag(DRAG_TAG)
                )
              }
            }
          }
        }
      ) {
        Box(modifier = Modifier.fillMaxSize())
      }
    }
    composeTestRule.waitForIdle()
  }

  companion object {
    private val KEY = KeyboardSheetKey("test")
    private const val DRAG_TAG = "drag"

    /** Carries the sheet well past keyboard height from wherever its arrival has got it to, so it settles expanded. */
    private val DRAG_DISTANCE = 500.dp
    private const val KEYBOARD_HEIGHT_PX = 600

    /** Long enough for the top of the sheet to be on screen, well short of the settle finishing. */
    private const val ARRIVAL_INTERRUPT_MS = 64L
  }
}
