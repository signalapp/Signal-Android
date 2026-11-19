/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.appsettings.hiddencontacts

import org.signal.core.models.recipients.RecipientId

/**
 * Everything [HiddenContactsScreen] needs to render.
 */
data class HiddenContactsState(
  val contacts: List<Contact> = emptyList(),
  val isLoading: Boolean = true,
  /** True while the user is choosing another contact to hide, which replaces the list with a contact picker. */
  val isPickingContact: Boolean = false,
  val dialog: Dialog = Dialog.None,
  /** The snackbar to show, or [Snackbar.None]. */
  val snackbar: Snackbar = Snackbar.None
) {

  val showEmptyState: Boolean
    get() = !isLoading && contacts.isEmpty()

  override fun toString(): String = "HiddenContactsState(contacts=${contacts.size} contacts, isLoading=$isLoading, isPickingContact=$isPickingContact, dialog=$dialog, snackbar=$snackbar)"

  /**
   * A person the user has hidden, or is about to. Their avatar is drawn by the host.
   *
   * @param hiddenDate The day they were hidden, already formatted for display. Null if it isn't known.
   */
  data class Contact(val id: RecipientId, val name: String, val hiddenDate: String? = null) {
    override fun toString(): String = "Contact(id=$id)"
  }

  /** Whichever dialog the screen is showing, if any. */
  sealed interface Dialog {
    data object None : Dialog

    /** Confirms that [contact] should be hidden. */
    data class ConfirmHide(val contact: Contact) : Dialog

    /** Confirms that [contact] should go back to being a regular contact. */
    data class ConfirmUnhide(val contact: Contact) : Dialog
  }

  /** Whichever snackbar the screen is showing, if any. */
  sealed interface Snackbar {
    data object None : Snackbar

    /** The person called [name] was just hidden. */
    data class Hidden(val name: String) : Snackbar {
      override fun toString(): String = "Hidden"
    }

    /** The person called [name] was just unhidden. */
    data class Unhidden(val name: String) : Snackbar {
      override fun toString(): String = "Unhidden"
    }
  }
}
