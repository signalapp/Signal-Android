/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

/**
 * Events used in [AutoDownloadLargeFileBottomSheet]
 */
sealed interface AutoDownloadLargeFileEvent {
  data object DontAutoDownloadClicked : AutoDownloadLargeFileEvent
  data object AutoDownloadClicked : AutoDownloadLargeFileEvent
  data object SheetCreated : AutoDownloadLargeFileEvent
}
