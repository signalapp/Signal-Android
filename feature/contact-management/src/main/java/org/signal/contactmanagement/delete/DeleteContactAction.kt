/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.contactmanagement.delete

/**
 * One-shot side effects carried out by the host.
 *
 * Actions are logged, so be sure `toString()` contains nothing sensitive.
 */
sealed interface DeleteContactAction {

  /** Leave the screen without deleting anything. */
  data object NavigateBack : DeleteContactAction

  /** The contact is gone. [contactName] is captured beforehand, since they now resolve to "Deleted contact". */
  data class ContactDeleted(val contactName: String) : DeleteContactAction {
    override fun toString(): String = "ContactDeleted"
  }
}
