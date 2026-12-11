/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.data

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.signal.appsettings.dataandstorage.AutoDownloadMediaType
import org.signal.appsettings.dataandstorage.AutoDownloadNetwork
import org.signal.appsettings.dataandstorage.DataAndStorageSettingsEvent
import org.signal.appsettings.dataandstorage.DataAndStorageSettingsState
import org.signal.appsettings.dataandstorage.DataAndStorageSettingsState.Dialog
import org.signal.appsettings.routes.AppSettingsNavigationEvent
import org.signal.appsettings.routes.AppSettingsRoute
import org.signal.core.models.calls.CallDataMode
import org.signal.core.models.media.SentMediaQuality
import org.thoughtcrime.securesms.testing.CoroutineDispatcherRule

@OptIn(ExperimentalCoroutinesApi::class)
class DataAndStorageSettingsViewModelTest {

  private val testDispatcher = UnconfinedTestDispatcher()
  private val navigationEvents = mutableListOf<AppSettingsNavigationEvent>()

  @get:Rule
  val dispatcherRule = CoroutineDispatcherRule(testDispatcher)

  private val storageUse = MutableStateFlow<Long?>(null)
  private val autoDownload = mutableMapOf<AutoDownloadNetwork, Set<AutoDownloadMediaType>>()
  private var sentMediaQuality = SentMediaQuality.STANDARD
  private var callDataMode = CallDataMode.HIGH_ALWAYS
  private var stayConnected = false
  private var pushAvailable = true
  private var autoDownloadLargeFiles = false

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
    mockkObject(DataAndStorageSettingsRepository)

    every { DataAndStorageSettingsRepository.totalStorageUseBytes() } returns storageUse
    every { DataAndStorageSettingsRepository.refreshStorageUsage() } just Runs
    every { DataAndStorageSettingsRepository.getAutoDownload(any()) } answers { autoDownload[firstArg()].orEmpty() }
    every { DataAndStorageSettingsRepository.setAutoDownload(any(), any()) } answers { autoDownload[firstArg()] = secondArg() }
    every { DataAndStorageSettingsRepository.getAlwaysAutoDownloadedBytes() } returns 102_400
    every { DataAndStorageSettingsRepository.getAutoDownloadLargeFilesBytes() } returns 209_715_200
    every { DataAndStorageSettingsRepository.getSentMediaQuality() } answers { sentMediaQuality }
    every { DataAndStorageSettingsRepository.setSentMediaQuality(any()) } answers { sentMediaQuality = firstArg() }
    every { DataAndStorageSettingsRepository.getCallDataMode() } answers { callDataMode }
    every { DataAndStorageSettingsRepository.setCallDataMode(any()) } answers { callDataMode = firstArg() }
    every { DataAndStorageSettingsRepository.isStayConnectedInBackgroundEnabled() } answers { stayConnected }
    coEvery { DataAndStorageSettingsRepository.setStayConnectedInBackgroundEnabled(any()) } answers { stayConnected = firstArg() }
    every { DataAndStorageSettingsRepository.isPushAvailable() } answers { pushAvailable }
    every { DataAndStorageSettingsRepository.isProxyEnabled() } returns false
    every { DataAndStorageSettingsRepository.isAutoDownloadLargeFilesAvailable() } returns true
    every { DataAndStorageSettingsRepository.isAutoDownloadLargeFilesEnabled() } answers { autoDownloadLargeFiles }
    every { DataAndStorageSettingsRepository.setAutoDownloadLargeFiles(any()) } answers { autoDownloadLargeFiles = firstArg() }
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
    unmockkObject(DataAndStorageSettingsRepository)
  }

  @Test
  fun `initial state is read out of the repository`() = runTest(testDispatcher) {
    autoDownload[AutoDownloadNetwork.WIFI] = setOf(AutoDownloadMediaType.IMAGES, AutoDownloadMediaType.VIDEO)
    sentMediaQuality = SentMediaQuality.HIGH
    callDataMode = CallDataMode.LOW_ALWAYS
    stayConnected = true
    autoDownloadLargeFiles = true
    every { DataAndStorageSettingsRepository.isProxyEnabled() } returns true

    val viewModel = DataAndStorageSettingsViewModel(parentEventEmitter = { navigationEvents += it })

    assertThat(viewModel.state.value).isEqualTo(
      DataAndStorageSettingsState(
        autoDownload = mapOf(
          AutoDownloadNetwork.MOBILE to emptySet(),
          AutoDownloadNetwork.WIFI to setOf(AutoDownloadMediaType.IMAGES, AutoDownloadMediaType.VIDEO),
          AutoDownloadNetwork.ROAMING to emptySet()
        ),
        showAutoDownloadLargeFiles = true,
        autoDownloadLargeFiles = true,
        autoDownloadLargeFilesBytes = 209_715_200,
        alwaysAutoDownloadedBytes = 102_400,
        sentMediaQuality = SentMediaQuality.HIGH,
        callDataMode = CallDataMode.LOW_ALWAYS,
        stayConnectedInBackground = true,
        isProxyEnabled = true
      )
    )
  }

  @Test
  fun `storage usage is collected as it is calculated`() = runTest(testDispatcher) {
    val viewModel = DataAndStorageSettingsViewModel(parentEventEmitter = { navigationEvents += it })

    storageUse.value = 1_000

    assertThat(viewModel.state.value.totalStorageUseBytes).isEqualTo(1_000L)
  }

  @Test
  fun `ScreenResumed re-reads settings and recalculates storage usage`() = runTest(testDispatcher) {
    val viewModel = DataAndStorageSettingsViewModel(parentEventEmitter = { navigationEvents += it })
    every { DataAndStorageSettingsRepository.isProxyEnabled() } returns true

    viewModel.onEvent(DataAndStorageSettingsEvent.ScreenResumed)

    assertThat(viewModel.state.value.isProxyEnabled).isTrue()
    verify { DataAndStorageSettingsRepository.refreshStorageUsage() }
  }

  @Test
  fun `navigation events navigate to the matching screens`() = runTest(testDispatcher) {
    val viewModel = DataAndStorageSettingsViewModel(parentEventEmitter = { navigationEvents += it })

    viewModel.onEvent(DataAndStorageSettingsEvent.NavigateBackClicked)
    viewModel.onEvent(DataAndStorageSettingsEvent.ManageStorageClicked)
    viewModel.onEvent(DataAndStorageSettingsEvent.UseProxyClicked)

    assertThat(navigationEvents).containsExactly(
      AppSettingsNavigationEvent.NavigateBack(),
      AppSettingsNavigationEvent.NavigateToScreen(AppSettingsRoute.DataAndStorageRoute.Storage),
      AppSettingsNavigationEvent.NavigateToScreen(AppSettingsRoute.DataAndStorageRoute.Proxy)
    )
  }

  @Test
  fun `AutoDownloadChanged stores the selection for that network only`() = runTest(testDispatcher) {
    val viewModel = DataAndStorageSettingsViewModel(parentEventEmitter = { navigationEvents += it })

    viewModel.onEvent(DataAndStorageSettingsEvent.AutoDownloadChanged(AutoDownloadNetwork.ROAMING, setOf(AutoDownloadMediaType.AUDIO)))

    verify { DataAndStorageSettingsRepository.setAutoDownload(AutoDownloadNetwork.ROAMING, setOf(AutoDownloadMediaType.AUDIO)) }
    assertThat(viewModel.state.value.autoDownloadFor(AutoDownloadNetwork.ROAMING)).isEqualTo(setOf(AutoDownloadMediaType.AUDIO))
    assertThat(viewModel.state.value.autoDownloadFor(AutoDownloadNetwork.WIFI)).isEqualTo(emptySet())
  }

  @Test
  fun `turning on auto download large files stores the setting`() = runTest(testDispatcher) {
    val viewModel = DataAndStorageSettingsViewModel(parentEventEmitter = { navigationEvents += it })

    viewModel.onEvent(DataAndStorageSettingsEvent.AutoDownloadLargeFilesToggled(true))

    verify { DataAndStorageSettingsRepository.setAutoDownloadLargeFiles(true) }
    assertThat(viewModel.state.value.autoDownloadLargeFiles).isTrue()
  }

  @Test
  fun `turning off auto download large files stores the setting`() = runTest(testDispatcher) {
    autoDownloadLargeFiles = true
    val viewModel = DataAndStorageSettingsViewModel(parentEventEmitter = { navigationEvents += it })

    viewModel.onEvent(DataAndStorageSettingsEvent.AutoDownloadLargeFilesToggled(false))

    verify { DataAndStorageSettingsRepository.setAutoDownloadLargeFiles(false) }
    assertThat(viewModel.state.value.autoDownloadLargeFiles).isFalse()
  }

  @Test
  fun `SentMediaQualitySelected stores the quality`() = runTest(testDispatcher) {
    val viewModel = DataAndStorageSettingsViewModel(parentEventEmitter = { navigationEvents += it })

    viewModel.onEvent(DataAndStorageSettingsEvent.SentMediaQualitySelected(SentMediaQuality.HIGH))

    verify { DataAndStorageSettingsRepository.setSentMediaQuality(SentMediaQuality.HIGH) }
    assertThat(viewModel.state.value.sentMediaQuality).isEqualTo(SentMediaQuality.HIGH)
  }

  @Test
  fun `CallDataModeSelected stores the mode`() = runTest(testDispatcher) {
    val viewModel = DataAndStorageSettingsViewModel(parentEventEmitter = { navigationEvents += it })

    viewModel.onEvent(DataAndStorageSettingsEvent.CallDataModeSelected(CallDataMode.HIGH_ON_WIFI))

    verify { DataAndStorageSettingsRepository.setCallDataMode(CallDataMode.HIGH_ON_WIFI) }
    assertThat(viewModel.state.value.callDataMode).isEqualTo(CallDataMode.HIGH_ON_WIFI)
  }

  @Test
  fun `turning on stay connected in background asks for confirmation first`() = runTest(testDispatcher) {
    val viewModel = DataAndStorageSettingsViewModel(parentEventEmitter = { navigationEvents += it })

    viewModel.onEvent(DataAndStorageSettingsEvent.StayConnectedInBackgroundToggled(true))

    assertThat(viewModel.state.value.dialog).isEqualTo(Dialog.ConfirmStayConnectedInBackground)
    coVerify(exactly = 0) { DataAndStorageSettingsRepository.setStayConnectedInBackgroundEnabled(any()) }
  }

  @Test
  fun `confirming stay connected in background enables it and closes the dialog`() = runTest(testDispatcher) {
    val viewModel = DataAndStorageSettingsViewModel(parentEventEmitter = { navigationEvents += it })

    viewModel.onEvent(DataAndStorageSettingsEvent.StayConnectedInBackgroundToggled(true))
    viewModel.onEvent(DataAndStorageSettingsEvent.StayConnectedInBackgroundConfirmed)

    coVerify { DataAndStorageSettingsRepository.setStayConnectedInBackgroundEnabled(true) }
    assertThat(viewModel.state.value.stayConnectedInBackground).isTrue()
    assertThat(viewModel.state.value.dialog).isEqualTo(Dialog.None)
  }

  @Test
  fun `StayConnectedInBackgroundConfirmed is ignored without the confirmation dialog`() = runTest(testDispatcher) {
    val viewModel = DataAndStorageSettingsViewModel(parentEventEmitter = { navigationEvents += it })

    viewModel.onEvent(DataAndStorageSettingsEvent.StayConnectedInBackgroundConfirmed)

    coVerify(exactly = 0) { DataAndStorageSettingsRepository.setStayConnectedInBackgroundEnabled(any()) }
  }

  @Test
  fun `turning off stay connected in background disables it without asking`() = runTest(testDispatcher) {
    stayConnected = true
    val viewModel = DataAndStorageSettingsViewModel(parentEventEmitter = { navigationEvents += it })

    viewModel.onEvent(DataAndStorageSettingsEvent.StayConnectedInBackgroundToggled(false))

    coVerify { DataAndStorageSettingsRepository.setStayConnectedInBackgroundEnabled(false) }
    assertThat(viewModel.state.value.stayConnectedInBackground).isFalse()
    assertThat(viewModel.state.value.dialog).isEqualTo(Dialog.None)
  }

  @Test
  fun `turning off stay connected in background without push asks for confirmation first`() = runTest(testDispatcher) {
    stayConnected = true
    pushAvailable = false
    val viewModel = DataAndStorageSettingsViewModel(parentEventEmitter = { navigationEvents += it })

    viewModel.onEvent(DataAndStorageSettingsEvent.StayConnectedInBackgroundToggled(false))

    assertThat(viewModel.state.value.dialog).isEqualTo(Dialog.ConfirmDisableStayConnectedWithoutPush)
    coVerify(exactly = 0) { DataAndStorageSettingsRepository.setStayConnectedInBackgroundEnabled(any()) }
  }

  @Test
  fun `confirming disable without push disables it and closes the dialog`() = runTest(testDispatcher) {
    stayConnected = true
    pushAvailable = false
    val viewModel = DataAndStorageSettingsViewModel(parentEventEmitter = { navigationEvents += it })

    viewModel.onEvent(DataAndStorageSettingsEvent.StayConnectedInBackgroundToggled(false))
    viewModel.onEvent(DataAndStorageSettingsEvent.DisableStayConnectedInBackgroundConfirmed)

    coVerify { DataAndStorageSettingsRepository.setStayConnectedInBackgroundEnabled(false) }
    assertThat(viewModel.state.value.stayConnectedInBackground).isFalse()
    assertThat(viewModel.state.value.dialog).isEqualTo(Dialog.None)
  }

  @Test
  fun `DisableStayConnectedInBackgroundConfirmed is ignored without the confirmation dialog`() = runTest(testDispatcher) {
    val viewModel = DataAndStorageSettingsViewModel(parentEventEmitter = { navigationEvents += it })

    viewModel.onEvent(DataAndStorageSettingsEvent.DisableStayConnectedInBackgroundConfirmed)

    coVerify(exactly = 0) { DataAndStorageSettingsRepository.setStayConnectedInBackgroundEnabled(any()) }
  }

  @Test
  fun `DialogDismissed closes the dialog without changing anything`() = runTest(testDispatcher) {
    val viewModel = DataAndStorageSettingsViewModel(parentEventEmitter = { navigationEvents += it })

    viewModel.onEvent(DataAndStorageSettingsEvent.StayConnectedInBackgroundToggled(true))
    viewModel.onEvent(DataAndStorageSettingsEvent.DialogDismissed)

    assertThat(viewModel.state.value.dialog).isEqualTo(Dialog.None)
    coVerify(exactly = 0) { DataAndStorageSettingsRepository.setStayConnectedInBackgroundEnabled(any()) }
  }
}
