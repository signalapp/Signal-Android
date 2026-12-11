/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.data

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import org.signal.appsettings.dataandstorage.AutoDownloadNetwork
import org.signal.appsettings.dataandstorage.DataAndStorageSettingsEvent
import org.signal.appsettings.dataandstorage.DataAndStorageSettingsState
import org.signal.appsettings.routes.AppSettingsNavigationEvent
import org.signal.appsettings.routes.AppSettingsRoute
import org.signal.appsettings.routes.navigateBack
import org.signal.appsettings.routes.navigateTo
import org.signal.core.ui.compose.EventDrivenViewModel
import org.signal.core.util.logging.Log

/**
 * Drives [org.signal.appsettings.dataandstorage.DataAndStorageSettingsScreen].
 */
class DataAndStorageSettingsViewModel(
  private val parentEventEmitter: (AppSettingsNavigationEvent) -> Unit
) : EventDrivenViewModel<DataAndStorageSettingsEvent>(TAG) {

  companion object {
    private val TAG = Log.tag(DataAndStorageSettingsViewModel::class)
  }

  private val _state = MutableStateFlow(DataAndStorageSettingsState())

  val state: StateFlow<DataAndStorageSettingsState> = _state.asStateFlow()

  init {
    refresh()

    DataAndStorageSettingsRepository.totalStorageUseBytes()
      .onEach { total -> _state.update { it.copy(totalStorageUseBytes = total) } }
      .launchIn(viewModelScope)
  }

  override suspend fun processEvent(event: DataAndStorageSettingsEvent) {
    when (event) {
      DataAndStorageSettingsEvent.ScreenResumed -> {
        refresh()
        DataAndStorageSettingsRepository.refreshStorageUsage()
      }

      DataAndStorageSettingsEvent.NavigateBackClicked -> parentEventEmitter.navigateBack()

      DataAndStorageSettingsEvent.ManageStorageClicked -> parentEventEmitter.navigateTo(AppSettingsRoute.DataAndStorageRoute.Storage)

      is DataAndStorageSettingsEvent.AutoDownloadChanged -> {
        DataAndStorageSettingsRepository.setAutoDownload(event.network, event.mediaTypes)
        refresh()
      }

      is DataAndStorageSettingsEvent.SentMediaQualitySelected -> {
        DataAndStorageSettingsRepository.setSentMediaQuality(event.quality)
        refresh()
      }

      is DataAndStorageSettingsEvent.CallDataModeSelected -> {
        DataAndStorageSettingsRepository.setCallDataMode(event.mode)
        refresh()
      }

      is DataAndStorageSettingsEvent.StayConnectedInBackgroundToggled -> {
        if (event.enabled) {
          _state.update { it.copy(dialog = DataAndStorageSettingsState.Dialog.ConfirmStayConnectedInBackground) }
        } else if (!_state.value.isPushAvailable) {
          _state.update { it.copy(dialog = DataAndStorageSettingsState.Dialog.ConfirmDisableStayConnectedWithoutPush) }
        } else {
          DataAndStorageSettingsRepository.setStayConnectedInBackgroundEnabled(false)
          refresh()
        }
      }

      is DataAndStorageSettingsEvent.AutoDownloadLargeFilesToggled -> {
        DataAndStorageSettingsRepository.setAutoDownloadLargeFiles(event.enabled)
        refresh()
      }

      DataAndStorageSettingsEvent.StayConnectedInBackgroundConfirmed -> {
        if (_state.value.dialog != DataAndStorageSettingsState.Dialog.ConfirmStayConnectedInBackground) return
        _state.update { it.copy(dialog = DataAndStorageSettingsState.Dialog.None) }
        DataAndStorageSettingsRepository.setStayConnectedInBackgroundEnabled(true)
        refresh()
      }

      DataAndStorageSettingsEvent.DisableStayConnectedInBackgroundConfirmed -> {
        if (_state.value.dialog != DataAndStorageSettingsState.Dialog.ConfirmDisableStayConnectedWithoutPush) return
        _state.update { it.copy(dialog = DataAndStorageSettingsState.Dialog.None) }
        DataAndStorageSettingsRepository.setStayConnectedInBackgroundEnabled(false)
        refresh()
      }

      DataAndStorageSettingsEvent.UseProxyClicked -> parentEventEmitter.navigateTo(AppSettingsRoute.DataAndStorageRoute.Proxy)

      DataAndStorageSettingsEvent.DialogDismissed -> _state.update { it.copy(dialog = DataAndStorageSettingsState.Dialog.None) }
    }
  }

  private fun refresh() {
    _state.update {
      it.copy(
        autoDownload = AutoDownloadNetwork.entries.associateWith { network -> DataAndStorageSettingsRepository.getAutoDownload(network) },
        alwaysAutoDownloadedBytes = DataAndStorageSettingsRepository.getAlwaysAutoDownloadedBytes(),
        showAutoDownloadLargeFiles = DataAndStorageSettingsRepository.isAutoDownloadLargeFilesAvailable(),
        autoDownloadLargeFiles = DataAndStorageSettingsRepository.isAutoDownloadLargeFilesEnabled(),
        autoDownloadLargeFilesBytes = DataAndStorageSettingsRepository.getAutoDownloadLargeFilesBytes(),
        sentMediaQuality = DataAndStorageSettingsRepository.getSentMediaQuality(),
        callDataMode = DataAndStorageSettingsRepository.getCallDataMode(),
        stayConnectedInBackground = DataAndStorageSettingsRepository.isStayConnectedInBackgroundEnabled(),
        isPushAvailable = DataAndStorageSettingsRepository.isPushAvailable(),
        isProxyEnabled = DataAndStorageSettingsRepository.isProxyEnabled()
      )
    }
  }
}
