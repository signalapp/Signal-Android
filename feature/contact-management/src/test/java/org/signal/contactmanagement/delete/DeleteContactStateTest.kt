/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.contactmanagement.delete

import assertk.assertThat
import assertk.assertions.doesNotContain
import org.junit.Test
import org.signal.core.models.recipients.RecipientId

class DeleteContactStateTest {

  @Test
  fun `state toString does not include the contact name or group titles`() {
    val state = DeleteContactState(
      recipientId = RecipientId.from(1),
      contactName = "Katie Hall",
      groups = listOf(DeleteContactState.Group(recipientId = RecipientId.from(2), title = "Parkdale Run Club"))
    )

    assertThat(state.toString()).doesNotContain("Katie Hall")
    assertThat(state.toString()).doesNotContain("Parkdale Run Club")
  }

  @Test
  fun `ContactDeleted toString does not include the contact name`() {
    assertThat(DeleteContactAction.ContactDeleted("Katie Hall").toString()).doesNotContain("Katie Hall")
  }
}
