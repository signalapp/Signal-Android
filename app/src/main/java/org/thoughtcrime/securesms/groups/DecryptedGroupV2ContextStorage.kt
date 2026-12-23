/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.groups

import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.thoughtcrime.securesms.database.model.databaseprotos.DecryptedGroupV2Context
import org.thoughtcrime.securesms.database.model.databaseprotos.MessageExtras

/**
 * Reduces both group snapshots to revision and terminated state before persisting on an update message.
 */
fun DecryptedGroupV2Context.stripGroupStateForStorage(): DecryptedGroupV2Context {
  return this.copy(
    groupState = this.groupState?.toStorageStub(),
    previousGroupState = this.previousGroupState?.toStorageStub()
  )
}

fun MessageExtras.stripGroupStateForStorage(): MessageExtras {
  val description = this.gv2UpdateDescription ?: return this
  val context = description.gv2ChangeDescription ?: return this

  return this.copy(gv2UpdateDescription = description.copy(gv2ChangeDescription = context.stripGroupStateForStorage()))
}

private fun DecryptedGroup.toStorageStub(): DecryptedGroup {
  return DecryptedGroup(revision = this.revision, terminated = this.terminated)
}
