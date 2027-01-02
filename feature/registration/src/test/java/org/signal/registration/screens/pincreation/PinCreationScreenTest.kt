/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.registration.screens.pincreation

import android.app.Application
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.ui.CoreUiDependenciesRule
import org.signal.core.ui.compose.theme.SignalTheme
import org.signal.registration.R
import org.signal.registration.test.TestTags

/**
 * Tests for PinCreationScreen that validate event emissions.
 * Uses Robolectric to run fast JUnit tests without an emulator.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PinCreationScreenTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @get:Rule
  val coreUiDependenciesRule = CoreUiDependenciesRule(ApplicationProvider.getApplicationContext())

  @Test
  fun `screen displays input and next button`() {
    composeTestRule.setContent {
      SignalTheme {
        PinCreationScreen(
          state = PinCreationState(),
          onEvent = {}
        )
      }
    }

    composeTestRule.onNodeWithTag(TestTags.PIN_CREATION_INPUT).assertIsDisplayed()
    composeTestRule.onNodeWithTag(TestTags.PIN_CREATION_NEXT_BUTTON).assertIsDisplayed()
  }

  @Test
  fun `when toggle keyboard is clicked, ToggleKeyboard event is emitted`() {
    var emittedEvent: PinCreationScreenEvents? = null

    composeTestRule.setContent {
      SignalTheme {
        PinCreationScreen(
          state = PinCreationState(),
          onEvent = { emittedEvent = it }
        )
      }
    }

    composeTestRule.onNodeWithTag(TestTags.PIN_CREATION_TOGGLE_KEYBOARD_BUTTON).performClick()

    assert(emittedEvent == PinCreationScreenEvents.ToggleKeyboard)
  }

  @Test
  fun `next is disabled when pin is empty`() {
    composeTestRule.setContent {
      SignalTheme {
        PinCreationScreen(
          state = PinCreationState(),
          onEvent = {}
        )
      }
    }

    composeTestRule.onNodeWithTag(TestTags.PIN_CREATION_NEXT_BUTTON).assertIsNotEnabled()
  }

  @Test
  fun `when a pin is entered and next is clicked, PinSubmitted event is emitted`() {
    var emittedEvent: PinCreationScreenEvents? = null

    composeTestRule.setContent {
      SignalTheme {
        PinCreationScreen(
          state = PinCreationState(),
          onEvent = { emittedEvent = it }
        )
      }
    }

    composeTestRule.onNodeWithTag(TestTags.PIN_CREATION_INPUT).performTextInput("1234")
    composeTestRule.onNodeWithTag(TestTags.PIN_CREATION_NEXT_BUTTON).performClick()

    assert(emittedEvent is PinCreationScreenEvents.PinSubmitted)
  }

  @Test
  fun `when the pin is too weak, the stronger pin error is displayed`() {
    composeTestRule.setContent {
      SignalTheme {
        PinCreationScreen(
          state = PinCreationState(pinTooWeak = true),
          onEvent = {}
        )
      }
    }

    val context = ApplicationProvider.getApplicationContext<Application>()
    composeTestRule.onNodeWithText(context.getString(R.string.PinCreationScreen__choose_a_stronger_pin)).assertIsDisplayed()
  }

  @Test
  fun `alphanumeric pin creation input disables suggestions and personalized learning`() {
    val editorInfo = capturePinEditorInfo(PinCreationState(isAlphanumericKeyboard = true))

    assertThat(editorInfo.inputType and InputType.TYPE_MASK_CLASS).isEqualTo(InputType.TYPE_CLASS_TEXT)
    assertThat(editorInfo.inputType and InputType.TYPE_MASK_VARIATION).isEqualTo(InputType.TYPE_TEXT_VARIATION_PASSWORD)
    assertThat(editorInfo.inputType and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT).isEqualTo(0)
    assertThat(editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING).isNotEqualTo(0)
  }

  @Test
  fun `numeric pin creation input uses password variation and disables personalized learning`() {
    val editorInfo = capturePinEditorInfo(PinCreationState(isAlphanumericKeyboard = false))

    assertThat(editorInfo.inputType and InputType.TYPE_MASK_CLASS).isEqualTo(InputType.TYPE_CLASS_NUMBER)
    assertThat(editorInfo.inputType and InputType.TYPE_MASK_VARIATION).isEqualTo(InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    assertThat(editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING).isNotEqualTo(0)
  }

  @OptIn(ExperimentalComposeUiApi::class)
  private fun capturePinEditorInfo(state: PinCreationState): EditorInfo {
    var capturedEditorInfo: EditorInfo? = null

    composeTestRule.setContent {
      SignalTheme {
        InterceptPlatformTextInput(
          interceptor = { request, nextHandler ->
            val editorInfo = EditorInfo()
            request.createInputConnection(editorInfo)
            capturedEditorInfo = editorInfo
            nextHandler.startInputMethod(request)
          }
        ) {
          PinCreationScreen(
            state = state,
            onEvent = {}
          )
        }
      }
    }

    composeTestRule.waitForIdle()
    assertThat(capturedEditorInfo).isNotNull()
    return capturedEditorInfo!!
  }
}
