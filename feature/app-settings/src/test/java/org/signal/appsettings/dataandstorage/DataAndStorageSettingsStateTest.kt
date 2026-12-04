/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.appsettings.dataandstorage

import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Test

class DataAndStorageSettingsStateTest {

  @Test
  fun `large files cannot be toggled when nothing auto downloads`() {
    assertThat(DataAndStorageSettingsState().canToggleAutoDownloadLargeFiles).isFalse()
  }

  @Test
  fun `large files cannot be toggled when no network auto downloads files`() {
    val state = DataAndStorageSettingsState(
      autoDownload = mapOf(
        AutoDownloadNetwork.MOBILE to setOf(AutoDownloadMediaType.IMAGES),
        AutoDownloadNetwork.WIFI to setOf(AutoDownloadMediaType.IMAGES, AutoDownloadMediaType.AUDIO, AutoDownloadMediaType.VIDEO),
        AutoDownloadNetwork.ROAMING to emptySet()
      )
    )

    assertThat(state.canToggleAutoDownloadLargeFiles).isFalse()
  }

  @Test
  fun `large files can be toggled when any network auto downloads files`() {
    AutoDownloadNetwork.entries.forEach { network ->
      val state = DataAndStorageSettingsState(autoDownload = mapOf(network to setOf(AutoDownloadMediaType.DOCUMENTS)))

      assertThat(state.canToggleAutoDownloadLargeFiles).isTrue()
    }
  }
}
