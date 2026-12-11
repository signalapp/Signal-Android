/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.appsettings.dataandstorage

import org.signal.core.models.calls.CallDataMode
import org.signal.core.models.media.SentMediaQuality

/**
 * Everything [DataAndStorageSettingsScreen] needs to render.
 */
data class DataAndStorageSettingsState(
  val totalStorageUseBytes: Long? = null,
  val autoDownload: Map<AutoDownloadNetwork, Set<AutoDownloadMediaType>> = emptyMap(),
  val showAutoDownloadLargeFiles: Boolean = false,
  val autoDownloadLargeFiles: Boolean = false,
  val autoDownloadLargeFilesBytes: Long = 0,
  val alwaysAutoDownloadedBytes: Long = 0,
  val sentMediaQuality: SentMediaQuality = SentMediaQuality.STANDARD,
  val callDataMode: CallDataMode = CallDataMode.HIGH_ALWAYS,
  val stayConnectedInBackground: Boolean = false,
  val isPushAvailable: Boolean = true,
  val isProxyEnabled: Boolean = false,
  val dialog: Dialog = Dialog.None
) {

  fun autoDownloadFor(network: AutoDownloadNetwork): Set<AutoDownloadMediaType> = autoDownload[network].orEmpty()

  val canToggleAutoDownloadLargeFiles: Boolean
    get() = AutoDownloadNetwork.entries.any { network -> AutoDownloadMediaType.DOCUMENTS in autoDownloadFor(network) }

  /** Whichever dialog the screen is showing, if any. */
  sealed interface Dialog {
    data object None : Dialog

    /** Warns that staying connected in the background uses more battery. */
    data object ConfirmStayConnectedInBackground : Dialog

    /** Warns that without push, turning off staying connected means no messages arrive in the background. */
    data object ConfirmDisableStayConnectedWithoutPush : Dialog
  }
}

/** The kinds of network media can be automatically downloaded on. */
enum class AutoDownloadNetwork {
  MOBILE,
  WIFI,
  ROAMING
}

/** The kinds of media that can be automatically downloaded. */
enum class AutoDownloadMediaType {
  IMAGES,
  AUDIO,
  VIDEO,
  DOCUMENTS
}
