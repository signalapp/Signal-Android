/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.appsettings.dataandstorage

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.calls.CallDataMode
import org.signal.core.models.media.SentMediaQuality

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DataAndStorageSettingsScreenTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val events = mutableListOf<DataAndStorageSettingsEvent>()
  private val interactionEvents: List<DataAndStorageSettingsEvent>
    get() = events.filterNot { it == DataAndStorageSettingsEvent.ScreenResumed }

  @Test
  fun `showing the screen emits ScreenResumed and nothing else`() {
    setContent(DataAndStorageSettingsState())

    assertThat(events).containsExactly(DataAndStorageSettingsEvent.ScreenResumed)
  }

  @Test
  fun `clicking the navigation icon emits NavigateBackClicked`() {
    setContent(DataAndStorageSettingsState())

    composeTestRule.onNodeWithContentDescription("Close").performClick()

    assertThat(interactionEvents).containsExactly(DataAndStorageSettingsEvent.NavigateBackClicked)
  }

  @Test
  fun `storage use shows calculating until it is known`() {
    setContent(DataAndStorageSettingsState(totalStorageUseBytes = null))

    composeTestRule.onNodeWithText("Calculating…", substring = true).assertIsDisplayed()
  }

  @Test
  fun `clicking manage storage emits ManageStorageClicked`() {
    setContent(DataAndStorageSettingsState())

    composeTestRule.onNodeWithTag(DataAndStorageSettingsTestTags.ROW_MANAGE_STORAGE).performClick()

    assertThat(interactionEvents).containsExactly(DataAndStorageSettingsEvent.ManageStorageClicked)
  }

  /** The multi-select dialog caps its height at the screen height minus 200dp, which pushes its buttons offscreen on Robolectric's default screen. */
  @Test
  @Config(qualifiers = "w411dp-h891dp")
  fun `picking an auto download type emits AutoDownloadChanged for that network`() {
    setContent(DataAndStorageSettingsState(autoDownload = mapOf(AutoDownloadNetwork.WIFI to setOf(AutoDownloadMediaType.IMAGES))))

    val tag = DataAndStorageSettingsTestTags.ROW_AUTO_DOWNLOAD_PREFIX + AutoDownloadNetwork.WIFI.name
    scrollTo(tag)
    composeTestRule.onNodeWithTag(tag).performClick()
    composeTestRule.onNodeWithText("Video").performClick()
    composeTestRule.onNodeWithText("OK").performClick()

    assertThat(interactionEvents).containsExactly(
      DataAndStorageSettingsEvent.AutoDownloadChanged(AutoDownloadNetwork.WIFI, setOf(AutoDownloadMediaType.IMAGES, AutoDownloadMediaType.VIDEO))
    )
  }

  @Test
  fun `toggling auto download large files emits AutoDownloadLargeFilesToggled`() {
    setContent(
      DataAndStorageSettingsState(
        autoDownload = mapOf(AutoDownloadNetwork.WIFI to setOf(AutoDownloadMediaType.DOCUMENTS)),
        showAutoDownloadLargeFiles = true,
        autoDownloadLargeFiles = false
      )
    )

    scrollTo(DataAndStorageSettingsTestTags.ROW_AUTO_DOWNLOAD_LARGE_FILES)
    composeTestRule.onNodeWithTag(DataAndStorageSettingsTestTags.ROW_AUTO_DOWNLOAD_LARGE_FILES)
      .assertIsEnabled()
      .performClick()

    assertThat(interactionEvents).containsExactly(DataAndStorageSettingsEvent.AutoDownloadLargeFilesToggled(true))
  }

  @Test
  fun `turning off auto download large files emits AutoDownloadLargeFilesToggled`() {
    setContent(
      DataAndStorageSettingsState(
        autoDownload = mapOf(AutoDownloadNetwork.MOBILE to setOf(AutoDownloadMediaType.DOCUMENTS)),
        showAutoDownloadLargeFiles = true,
        autoDownloadLargeFiles = true
      )
    )

    scrollTo(DataAndStorageSettingsTestTags.ROW_AUTO_DOWNLOAD_LARGE_FILES)
    composeTestRule.onNodeWithTag(DataAndStorageSettingsTestTags.ROW_AUTO_DOWNLOAD_LARGE_FILES)
      .assertIsEnabled()
      .performClick()

    assertThat(interactionEvents).containsExactly(DataAndStorageSettingsEvent.AutoDownloadLargeFilesToggled(false))
  }

  @Test
  fun `auto download large files is disabled when no network auto downloads files`() {
    setContent(
      DataAndStorageSettingsState(
        autoDownload = mapOf(AutoDownloadNetwork.WIFI to setOf(AutoDownloadMediaType.IMAGES, AutoDownloadMediaType.VIDEO)),
        showAutoDownloadLargeFiles = true
      )
    )

    scrollTo(DataAndStorageSettingsTestTags.ROW_AUTO_DOWNLOAD_LARGE_FILES)
    composeTestRule.onNodeWithTag(DataAndStorageSettingsTestTags.ROW_AUTO_DOWNLOAD_LARGE_FILES)
      .assertIsNotEnabled()
      .performClick()

    assertThat(interactionEvents).isEmpty()
  }

  @Test
  fun `picking a sent media quality emits SentMediaQualitySelected`() {
    setContent(DataAndStorageSettingsState(sentMediaQuality = SentMediaQuality.STANDARD))

    scrollTo(DataAndStorageSettingsTestTags.ROW_SENT_MEDIA_QUALITY)
    composeTestRule.onNodeWithTag(DataAndStorageSettingsTestTags.ROW_SENT_MEDIA_QUALITY).performClick()
    composeTestRule.onNodeWithText("High").performClick()

    assertThat(interactionEvents).contains(DataAndStorageSettingsEvent.SentMediaQualitySelected(SentMediaQuality.HIGH))
  }

  @Test
  fun `picking when to use less data for calls emits CallDataModeSelected`() {
    setContent(DataAndStorageSettingsState(callDataMode = CallDataMode.HIGH_ALWAYS))

    scrollTo(DataAndStorageSettingsTestTags.ROW_CALL_DATA_MODE)
    composeTestRule.onNodeWithTag(DataAndStorageSettingsTestTags.ROW_CALL_DATA_MODE).performClick()
    composeTestRule.onNodeWithText("WiFi and mobile data").performClick()

    assertThat(interactionEvents).contains(DataAndStorageSettingsEvent.CallDataModeSelected(CallDataMode.LOW_ALWAYS))
  }

  @Test
  fun `toggling stay connected in background emits StayConnectedInBackgroundToggled`() {
    setContent(DataAndStorageSettingsState(stayConnectedInBackground = false))

    scrollTo(DataAndStorageSettingsTestTags.ROW_STAY_CONNECTED)
    composeTestRule.onNodeWithTag(DataAndStorageSettingsTestTags.ROW_STAY_CONNECTED)
      .assertIsEnabled()
      .performClick()

    assertThat(interactionEvents).containsExactly(DataAndStorageSettingsEvent.StayConnectedInBackgroundToggled(true))
  }

  @Test
  fun `turning off stay connected in background emits StayConnectedInBackgroundToggled`() {
    setContent(DataAndStorageSettingsState(stayConnectedInBackground = true))

    scrollTo(DataAndStorageSettingsTestTags.ROW_STAY_CONNECTED)
    composeTestRule.onNodeWithTag(DataAndStorageSettingsTestTags.ROW_STAY_CONNECTED)
      .assertIsEnabled()
      .performClick()

    assertThat(interactionEvents).containsExactly(DataAndStorageSettingsEvent.StayConnectedInBackgroundToggled(false))
  }

  @Test
  fun `clicking use proxy emits UseProxyClicked`() {
    setContent(DataAndStorageSettingsState())

    scrollTo(DataAndStorageSettingsTestTags.ROW_USE_PROXY)
    composeTestRule.onNodeWithTag(DataAndStorageSettingsTestTags.ROW_USE_PROXY).performClick()

    assertThat(interactionEvents).containsExactly(DataAndStorageSettingsEvent.UseProxyClicked)
  }

  @Test
  fun `the confirmation dialog emits confirm and dismiss events`() {
    setContent(DataAndStorageSettingsState(dialog = DataAndStorageSettingsState.Dialog.ConfirmStayConnectedInBackground))

    composeTestRule.onNodeWithText("Enable").performClick()
    composeTestRule.onNodeWithText("Cancel").performClick()

    assertThat(interactionEvents).containsExactly(
      DataAndStorageSettingsEvent.StayConnectedInBackgroundConfirmed,
      DataAndStorageSettingsEvent.DialogDismissed
    )
  }

  @Test
  fun `the disable without push confirmation dialog emits confirm and dismiss events`() {
    setContent(DataAndStorageSettingsState(isPushAvailable = false, dialog = DataAndStorageSettingsState.Dialog.ConfirmDisableStayConnectedWithoutPush))

    composeTestRule.onNodeWithText("Continue").performClick()
    composeTestRule.onNodeWithText("Cancel").performClick()

    assertThat(interactionEvents).containsExactly(
      DataAndStorageSettingsEvent.DisableStayConnectedInBackgroundConfirmed,
      DataAndStorageSettingsEvent.DialogDismissed
    )
  }

  private fun setContent(state: DataAndStorageSettingsState) {
    composeTestRule.setContent {
      DataAndStorageSettingsScreen(
        state = state,
        onEvent = { events += it }
      )
    }
  }

  private fun scrollTo(testTag: String) {
    composeTestRule.onNodeWithTag(DataAndStorageSettingsTestTags.SCROLLER)
      .performScrollToNode(hasTestTag(testTag))
  }
}
