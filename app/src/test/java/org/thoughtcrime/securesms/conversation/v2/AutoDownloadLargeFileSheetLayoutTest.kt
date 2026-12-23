/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import org.junit.Test
import org.signal.core.ui.SignalLayoutStressTest
import org.signal.core.util.gibiBytes
import org.signal.core.util.mebiBytes

class AutoDownloadLargeFileSheetLayoutTest : SignalLayoutStressTest() {

  @Test
  fun `default`() = assertPassesLayoutChecks {
    AutoDownloadLargeFileSheet(state = AutoDownloadLargeFileViewModel.AutoDownloadState(autoDownloadMaxBytes = 200.mebiBytes), onEvent = {})
  }

  @Test
  fun `long size label`() = assertPassesLayoutChecks {
    AutoDownloadLargeFileSheet(state = AutoDownloadLargeFileViewModel.AutoDownloadState(autoDownloadMaxBytes = 1023.gibiBytes), onEvent = {})
  }
}
