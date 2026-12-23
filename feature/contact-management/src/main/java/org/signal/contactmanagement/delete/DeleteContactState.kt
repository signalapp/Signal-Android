/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.contactmanagement.delete

import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.censor

/**
 * Everything [DeleteContactScreen] needs to render.
 */
data class DeleteContactState(
  val recipientId: RecipientId = RecipientId.UNKNOWN,
  val contactName: String = "",
  val groups: List<Group> = emptyList(),
  val isLoading: Boolean = true,
  val dialog: Dialog = Dialog.None
) {

  val canDelete: Boolean
    get() = !isLoading && dialog == Dialog.None

  override fun toString(): String {
    return "DeleteContactState(recipientId=$recipientId, contactName=${contactName.censor()}, groups=${groups.size}, isLoading=$isLoading, dialog=$dialog)"
  }

  /** A group we're still in with the contact, which we'll leave as part of deleting them. Its avatar is drawn by the host. */
  data class Group(val recipientId: RecipientId, val title: String) {
    override fun toString(): String = "Group(recipientId=$recipientId)"
  }

  sealed interface Dialog {
    data object None : Dialog

    /** Asks the user to confirm before anything is deleted. */
    data object ConfirmDelete : Dialog

    /** Blocks the screen while [stage] runs. */
    data class Progress(val stage: Stage) : Dialog

    /** We couldn't leave any of the shared groups, which is almost always a network problem. */
    data object NetworkError : Dialog

    /** We left some of the shared groups, but are still in [remainingCount] of them. */
    data class GroupsRemain(val remainingCount: Int) : Dialog
  }

  enum class Stage {
    LEAVING_GROUPS,
    DELETING_MESSAGES
  }
}
