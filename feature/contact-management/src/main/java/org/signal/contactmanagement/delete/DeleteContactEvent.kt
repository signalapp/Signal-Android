/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.contactmanagement.delete

/**
 * Reminder that these events are logged, so don't include anything sensitive in the toString.
 */
sealed interface DeleteContactEvent {

  /** The user tapped the navigation (back) icon or pressed back. */
  data object NavigateBackClicked : DeleteContactEvent

  /** The user tapped the delete button at the bottom of the screen. */
  data object DeleteClicked : DeleteContactEvent

  /** The user confirmed the delete in the confirmation dialog. */
  data object DeleteConfirmed : DeleteContactEvent

  /** The user asked to try again after a failure. */
  data object RetryClicked : DeleteContactEvent

  /** The user dismissed whatever is in [DeleteContactState.dialog]. */
  data object DialogDismissed : DeleteContactEvent
}
