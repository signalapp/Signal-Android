/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import org.signal.core.ui.compose.EventDrivenViewModel
import org.signal.core.util.ByteSize
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.util.AttachmentUtil

/**
 * View model for [AutoDownloadLargeFileBottomSheet]
 */
class AutoDownloadLargeFileViewModel : EventDrivenViewModel<AutoDownloadLargeFileEvent>(TAG, shouldLogEvents = true) {

  companion object {
    private val TAG = Log.tag(AutoDownloadLargeFileViewModel::class)
  }

  private val _state = MutableStateFlow(AutoDownloadState())
  val state: StateFlow<AutoDownloadState> = _state.asStateFlow()

  private val _actions: Channel<AutoDownloadLargeFileAction> = Channel(Channel.BUFFERED)
  val actions: Flow<AutoDownloadLargeFileAction> = _actions.receiveAsFlow()

  override suspend fun processEvent(event: AutoDownloadLargeFileEvent) {
    when (event) {
      AutoDownloadLargeFileEvent.AutoDownloadClicked -> {
        SignalStore.settings.autoDownloadLargeFiles = true
        _actions.send(AutoDownloadLargeFileAction.AutoDownloadEnabled)
      }
      AutoDownloadLargeFileEvent.DontAutoDownloadClicked -> {
        SignalStore.settings.autoDownloadLargeFiles = false
        _actions.send(AutoDownloadLargeFileAction.AutoDownloadDisabled)
      }
      AutoDownloadLargeFileEvent.SheetCreated -> {
        SignalStore.uiHints.hasSeenAutoDownloadLargeFileSheet = true
      }
    }
  }

  data class AutoDownloadState(
    val autoDownloadMaxBytes: ByteSize = AttachmentUtil.MAX_AUTO_DOWNLOAD_SIZE
  )

  sealed interface AutoDownloadLargeFileAction {
    data object AutoDownloadEnabled : AutoDownloadLargeFileAction
    data object AutoDownloadDisabled : AutoDownloadLargeFileAction
  }
}
