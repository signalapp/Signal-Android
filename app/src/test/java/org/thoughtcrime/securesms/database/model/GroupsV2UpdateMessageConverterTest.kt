package org.thoughtcrime.securesms.database.model

import org.junit.Assert.assertEquals
import org.junit.Test
import org.signal.archive.proto.GroupChangeChatUpdate
import org.signal.archive.proto.GroupMemberRemovedUpdate
import org.signal.archive.proto.GroupTerminateChangeUpdate
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.PNI
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroupChange
import org.whispersystems.signalservice.api.push.ServiceIds
import java.util.UUID

class GroupsV2UpdateMessageConverterTest {

  private val selfIds = ServiceIds(ACI.from(UUID.randomUUID()), PNI.from(UUID.randomUUID()))
  private val editor = ACI.from(UUID.randomUUID())

  @Test
  fun `member removals carry deleteData only for flagged members`() {
    val removedWithData = ACI.from(UUID.randomUUID())
    val removedWithoutData = ACI.from(UUID.randomUUID())

    val change = DecryptedGroupChange(
      editorServiceIdBytes = editor.toByteString(),
      deleteMembers = listOf(removedWithData.toByteString(), removedWithoutData.toByteString()),
      deleteMembersDeleteData = listOf(removedWithData.toByteString())
    )

    val updates = mutableListOf<GroupChangeChatUpdate.Update>()
    GroupsV2UpdateMessageConverter.translateMemberRemovals(selfIds, change, false, updates)

    assertEquals(
      listOf(
        GroupMemberRemovedUpdate(removerAci = editor.toByteString(), removedAci = removedWithData.toByteString(), deleteData = true),
        GroupMemberRemovedUpdate(removerAci = editor.toByteString(), removedAci = removedWithoutData.toByteString(), deleteData = false)
      ),
      updates.map { it.groupMemberRemovedUpdate }
    )
  }

  @Test
  fun `terminate group carries deleteData`() {
    val change = DecryptedGroupChange(
      editorServiceIdBytes = editor.toByteString(),
      terminateGroup = true,
      terminateGroupDeleteData = true
    )

    val updates = mutableListOf<GroupChangeChatUpdate.Update>()
    GroupsV2UpdateMessageConverter.translateTerminateGroup(change, false, updates)

    assertEquals(
      listOf(GroupTerminateChangeUpdate(updaterAci = editor.toByteString(), deleteData = true)),
      updates.map { it.groupTerminateChangeUpdate }
    )
  }

  @Test
  fun `terminate group without deleteData`() {
    val change = DecryptedGroupChange(
      editorServiceIdBytes = editor.toByteString(),
      terminateGroup = true
    )

    val updates = mutableListOf<GroupChangeChatUpdate.Update>()
    GroupsV2UpdateMessageConverter.translateTerminateGroup(change, false, updates)

    assertEquals(
      listOf(GroupTerminateChangeUpdate(updaterAci = editor.toByteString(), deleteData = false)),
      updates.map { it.groupTerminateChangeUpdate }
    )
  }
}
