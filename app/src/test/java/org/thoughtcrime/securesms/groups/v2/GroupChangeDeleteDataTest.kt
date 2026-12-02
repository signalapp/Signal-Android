package org.thoughtcrime.securesms.groups.v2

import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import org.junit.Test
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.PNI
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroupChange
import org.signal.storageservice.storage.protos.groups.local.DecryptedMember
import org.whispersystems.signalservice.api.push.ServiceIds
import org.whispersystems.signalservice.internal.push.GroupContextV2
import java.util.UUID

class GroupChangeDeleteDataTest {

  private val editor = ACI.from(UUID.randomUUID())
  private val member1 = ACI.from(UUID.randomUUID())
  private val member2 = ACI.from(UUID.randomUUID())
  private val notRemoved = ACI.from(UUID.randomUUID())
  private val selfIds = ServiceIds(ACI.from(UUID.randomUUID()), PNI.from(UUID.randomUUID()))

  private val removalChange = DecryptedGroupChange(
    editorServiceIdBytes = editor.toByteString(),
    deleteMembers = listOf(member1.toByteString(), member2.toByteString())
  )

  private val terminateChange = DecryptedGroupChange(
    editorServiceIdBytes = editor.toByteString(),
    terminateGroup = true
  )

  @Test
  fun `peer delete data from the editor is applied to removed members`() {
    val result = GroupChangeDeleteData.applyFromPeer(removalChange, editor, GroupContextV2.DeleteData(memberAcis = listOf(member1.toByteString())), isCapable = true)

    assertThat(result.deleteMembersDeleteData).isEqualTo(listOf(member1.toByteString()))
    assertThat(result.terminateGroupDeleteData).isFalse()
  }

  @Test
  fun `peer delete data is ignored when not capable`() {
    val removal = GroupChangeDeleteData.applyFromPeer(removalChange, editor, GroupContextV2.DeleteData(memberAcis = listOf(member1.toByteString())), isCapable = false)
    val terminate = GroupChangeDeleteData.applyFromPeer(terminateChange, editor, GroupContextV2.DeleteData(terminate = true), isCapable = false)

    assertThat(removal.deleteMembersDeleteData).isEmpty()
    assertThat(terminate.terminateGroupDeleteData).isFalse()
  }

  @Test
  fun `peer delete data from a sender who is not the editor is ignored`() {
    val result = GroupChangeDeleteData.applyFromPeer(removalChange, member2, GroupContextV2.DeleteData(memberAcis = listOf(member1.toByteString())))

    assertThat(result.deleteMembersDeleteData).isEmpty()
  }

  @Test
  fun `peer delete data without a sender is ignored`() {
    val result = GroupChangeDeleteData.applyFromPeer(terminateChange, null, GroupContextV2.DeleteData(terminate = true))

    assertThat(result.terminateGroupDeleteData).isFalse()
  }

  @Test
  fun `peer terminate delete data from the editor is applied`() {
    val result = GroupChangeDeleteData.applyFromPeer(terminateChange, editor, GroupContextV2.DeleteData(terminate = true), isCapable = true)

    assertThat(result.terminateGroupDeleteData).isTrue()
  }

  @Test
  fun `members not removed by the change are dropped`() {
    val result = GroupChangeDeleteData.apply(removalChange, GroupContextV2.DeleteData(memberAcis = listOf(notRemoved.toByteString(), member2.toByteString())))

    assertThat(result.deleteMembersDeleteData).isEqualTo(listOf(member2.toByteString()))
  }

  @Test
  fun `editor leaving is not marked for delete data`() {
    val leaveChange = DecryptedGroupChange(
      editorServiceIdBytes = editor.toByteString(),
      deleteMembers = listOf(editor.toByteString())
    )

    val result = GroupChangeDeleteData.apply(leaveChange, GroupContextV2.DeleteData(memberAcis = listOf(editor.toByteString())))

    assertThat(result.deleteMembersDeleteData).isEmpty()
  }

  @Test
  fun `terminate delete data is dropped when the change does not terminate`() {
    val result = GroupChangeDeleteData.apply(removalChange, GroupContextV2.DeleteData(terminate = true))

    assertThat(result.terminateGroupDeleteData).isFalse()
  }

  @Test
  fun `missing delete data clears existing local flags`() {
    val flagged = removalChange.copy(deleteMembersDeleteData = listOf(member1.toByteString()), terminateGroupDeleteData = true)

    val result = GroupChangeDeleteData.apply(flagged, null)

    assertThat(result.deleteMembersDeleteData).isEmpty()
    assertThat(result.terminateGroupDeleteData).isFalse()
  }

  @Test
  fun `duplicate requested members are only marked once`() {
    val result = GroupChangeDeleteData.apply(removalChange, GroupContextV2.DeleteData(memberAcis = listOf(member1.toByteString(), member1.toByteString())))

    assertThat(result.deleteMembersDeleteData).isEqualTo(listOf(member1.toByteString()))
  }

  @Test
  fun `toDeleteData is null when nothing is flagged`() {
    assertThat(GroupChangeDeleteData.toDeleteData(removalChange)).isNull()
    assertThat(GroupChangeDeleteData.toDeleteData(null)).isNull()
  }

  @Test
  fun `toDeleteData carries flagged members and terminate`() {
    val flagged = removalChange.copy(deleteMembersDeleteData = listOf(member1.toByteString()), terminateGroup = true, terminateGroupDeleteData = true)

    assertThat(GroupChangeDeleteData.toDeleteData(flagged)).isEqualTo(GroupContextV2.DeleteData(memberAcis = listOf(member1.toByteString()), terminate = true))
  }

  @Test
  fun `shouldDeleteSelfData is true for a terminate with delete data`() {
    val change = terminateChange.copy(terminateGroupDeleteData = true)

    assertThat(GroupChangeDeleteData.shouldDeleteSelfData(change, DecryptedGroup(terminated = true), selfIds)).isTrue()
  }

  @Test
  fun `shouldDeleteSelfData is false for a terminate with delete data that did not terminate the group`() {
    val change = terminateChange.copy(terminateGroupDeleteData = true)

    assertThat(GroupChangeDeleteData.shouldDeleteSelfData(change, DecryptedGroup(terminated = false), selfIds)).isFalse()
  }

  @Test
  fun `shouldDeleteSelfData is true when self is removed with delete data`() {
    val change = DecryptedGroupChange(
      editorServiceIdBytes = editor.toByteString(),
      deleteMembers = listOf(selfIds.aci.toByteString()),
      deleteMembersDeleteData = listOf(selfIds.aci.toByteString())
    )

    assertThat(GroupChangeDeleteData.shouldDeleteSelfData(change, DecryptedGroup(members = listOf(DecryptedMember(aciBytes = editor.toByteString()))), selfIds)).isTrue()
  }

  @Test
  fun `shouldDeleteSelfData is false when self is still a member`() {
    val change = DecryptedGroupChange(
      editorServiceIdBytes = editor.toByteString(),
      deleteMembers = listOf(selfIds.aci.toByteString()),
      deleteMembersDeleteData = listOf(selfIds.aci.toByteString())
    )

    assertThat(GroupChangeDeleteData.shouldDeleteSelfData(change, DecryptedGroup(members = listOf(DecryptedMember(aciBytes = selfIds.aci.toByteString()))), selfIds)).isFalse()
  }

  @Test
  fun `shouldDeleteSelfData is false when another member is removed with delete data`() {
    val change = removalChange.copy(deleteMembersDeleteData = listOf(member1.toByteString()))

    assertThat(GroupChangeDeleteData.shouldDeleteSelfData(change, DecryptedGroup(), selfIds)).isFalse()
  }
}
