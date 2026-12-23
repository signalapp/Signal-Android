/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.contactmanagement.delete

import androidx.compose.runtime.Composable
import org.junit.Test
import org.signal.contactmanagement.delete.DeleteContactState.Dialog
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.SignalLayoutStressTest

class DeleteContactLayoutTest : SignalLayoutStressTest() {

  private val populated = DeleteContactState(
    recipientId = RecipientId.from(1),
    contactName = "Alexandria Montgomery-Fitzgerald the Third",
    groups = listOf(
      DeleteContactState.Group(RecipientId.from(10), "Parkdale Neighbourhood Association Weekend Run Club"),
      DeleteContactState.Group(RecipientId.from(11), "Sarah's Birthday"),
      DeleteContactState.Group(RecipientId.from(12), "Photography"),
      DeleteContactState.Group(RecipientId.from(13), "NYC Rock Climbers")
    ),
    isLoading = false
  )

  @Test
  fun `loading`() = assertPassesLayoutChecks {
    Screen(DeleteContactState(contactName = "Katie Hall"))
  }

  @Test
  fun `no shared groups`() = assertPassesLayoutChecks {
    Screen(populated.copy(groups = emptyList()))
  }

  @Test
  fun `shared groups`() = assertPassesLayoutChecks {
    Screen(populated)
  }

  @Test
  fun `confirming`() = assertPassesLayoutChecks {
    Screen(populated.copy(dialog = Dialog.ConfirmDelete))
  }

  @Test
  fun `in progress`() = assertPassesLayoutChecks {
    Screen(populated.copy(dialog = Dialog.Progress(DeleteContactState.Stage.LEAVING_GROUPS)))
  }

  @Test
  fun `network error`() = assertPassesLayoutChecks {
    Screen(populated.copy(dialog = Dialog.NetworkError))
  }

  @Test
  fun `groups remain`() = assertPassesLayoutChecks {
    Screen(populated.copy(dialog = Dialog.GroupsRemain(2)))
  }

  @Composable
  private fun Screen(state: DeleteContactState) {
    DeleteContactScreen(state = state, onEvent = {})
  }
}
