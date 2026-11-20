/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.groups

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import okio.ByteString.Companion.toByteString
import org.junit.Test
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.PNI
import org.signal.core.util.Hex
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.storageservice.storage.protos.groups.AccessControl
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.signal.storageservice.storage.protos.groups.local.DecryptedTimer
import org.thoughtcrime.securesms.database.model.databaseprotos.GV2UpdateDescription
import org.thoughtcrime.securesms.database.model.databaseprotos.MessageExtras
import org.thoughtcrime.securesms.database.model.databaseprotos.ProfileChangeDetails
import org.thoughtcrime.securesms.database.model.databaseprotos.addMember
import org.thoughtcrime.securesms.database.model.databaseprotos.groupChange
import org.thoughtcrime.securesms.database.model.databaseprotos.groupContext
import org.thoughtcrime.securesms.database.model.databaseprotos.member
import org.thoughtcrime.securesms.database.model.databaseprotos.pendingMember
import org.thoughtcrime.securesms.database.model.databaseprotos.requestingMember
import java.util.UUID

class DecryptedGroupV2ContextStorageTest {

  companion object {
    private val alice = ACI.from(UUID.randomUUID())
    private val bob = ACI.from(UUID.randomUUID())
    private val dave = ACI.from(UUID.randomUUID())
    private val carolPni = PNI.from(UUID.randomUUID())
    private val masterKey = GroupMasterKey(Hex.fromStringCondensed("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"))
  }

  @Test
  fun `strips full group state down to revision and terminated`() {
    val context = fullContext()

    val stripped = context.stripGroupStateForStorage()

    assertThat(stripped.groupState).isEqualTo(DecryptedGroup(revision = 5, terminated = true))
    assertThat(stripped.previousGroupState).isEqualTo(DecryptedGroup(revision = 4))
  }

  @Test
  fun `keeps signed context and change`() {
    val context = fullContext()

    val stripped = context.stripGroupStateForStorage()

    assertThat(stripped.context).isEqualTo(context.context)
    assertThat(stripped.change).isEqualTo(context.change)
  }

  @Test
  fun `leaves missing previous group state missing`() {
    val context = fullContext().copy(previousGroupState = null)

    assertThat(context.stripGroupStateForStorage().previousGroupState).isNull()
  }

  @Test
  fun `strips group state inside message extras and keeps translated update`() {
    val context = fullContext()
    val extras = MessageExtras(gv2UpdateDescription = GV2UpdateDescription(gv2ChangeDescription = context))

    val stripped = extras.stripGroupStateForStorage()

    assertThat(stripped.gv2UpdateDescription?.gv2ChangeDescription).isEqualTo(context.stripGroupStateForStorage())
    assertThat(stripped.gv2UpdateDescription?.groupChangeUpdate).isEqualTo(extras.gv2UpdateDescription?.groupChangeUpdate)
  }

  @Test
  fun `returns message extras without a group update unchanged`() {
    val extras = MessageExtras(profileChangeDetails = ProfileChangeDetails())

    assertThat(extras.stripGroupStateForStorage()).isSameInstanceAs(extras)
  }

  private fun fullContext() = groupContext(masterKey) {
    change = groupChange(editor = alice) {
      addMember(bob)
    }
    groupState = fullGroup(revision = 5).copy(terminated = true)
    previousGroupState = fullGroup(revision = 4)
  }

  private fun fullGroup(revision: Int): DecryptedGroup {
    return DecryptedGroup(
      title = "Secret club",
      revision = revision,
      avatar = "avatar-cdn-key",
      description = "Members only",
      inviteLinkPassword = byteArrayOf(1, 2, 3).toByteString(),
      accessControl = AccessControl(addFromInviteLink = AccessControl.AccessRequired.ANY),
      disappearingMessagesTimer = DecryptedTimer(duration = 60),
      members = listOf(member(alice).copy(profileKey = byteArrayOf(9, 9).toByteString()), member(bob)),
      pendingMembers = listOf(pendingMember(carolPni)),
      requestingMembers = listOf(requestingMember(dave))
    )
  }
}
