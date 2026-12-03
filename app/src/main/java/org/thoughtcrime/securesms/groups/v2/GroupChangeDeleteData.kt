/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.groups.v2

import org.signal.core.models.ServiceId
import org.signal.core.util.logging.Log
import org.signal.storageservice.storage.protos.groups.Member
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroupChange
import org.thoughtcrime.securesms.util.Environment
import org.whispersystems.signalservice.api.push.ServiceIds
import org.whispersystems.signalservice.internal.push.GroupContextV2

/**
 * [GroupContextV2.DeleteData] is not covered by the server signature, so it is only trusted from the change's editor.
 */
object GroupChangeDeleteData {

  private val TAG = Log.tag(GroupChangeDeleteData::class)

  /**
   * Applies [deleteData] received alongside a peer's group change. Drops it unless [sender] is the editor of [change].
   */
  @JvmStatic
  fun applyFromPeer(
    change: DecryptedGroupChange,
    sender: ServiceId?,
    deleteData: GroupContextV2.DeleteData?,
    isCapable: Boolean = Environment.isInternal()
  ): DecryptedGroupChange {
    if (deleteData != null && !isCapable) {
      Log.w(TAG, "Ignoring delete data, not capable")
      return apply(change, null)
    }

    if (deleteData != null && (sender == null || ServiceId.parseOrNull(change.editorServiceIdBytes) != sender)) {
      Log.w(TAG, "Ignoring delete data from a sender that is not the editor of the change")
      return apply(change, null)
    }

    return apply(change, deleteData)
  }

  /**
   * Sets the local delete data fields on [change], keeping only removals and a terminate that are actually in the change.
   * A member removing themselves is a leave, which never carries delete data.
   */
  @JvmStatic
  fun apply(change: DecryptedGroupChange, deleteData: GroupContextV2.DeleteData?): DecryptedGroupChange {
    val requestedAcis = deleteData?.memberAcis?.toSet() ?: emptySet()

    return change.copy(
      deleteMembersDeleteData = change.deleteMembers.filter { it in requestedAcis && it != change.editorServiceIdBytes }.distinct(),
      terminateGroupDeleteData = change.terminateGroup && deleteData?.terminate == true
    )
  }

  /**
   * True when [change], already resulting in [updatedGroupState], terminated the group or removed self with delete data.
   */
  @JvmStatic
  fun shouldDeleteSelfData(change: DecryptedGroupChange, updatedGroupState: DecryptedGroup, serviceIds: ServiceIds): Boolean {
    if (change.terminateGroupDeleteData && updatedGroupState.terminated) {
      return true
    }

    val selfRemovedWithDeleteData = change.deleteMembersDeleteData.any { serviceIds.matches(it) }
    val selfStillMember = updatedGroupState.members.any { serviceIds.matches(it.aciBytes) }

    return selfRemovedWithDeleteData && !selfStillMember
  }

  /**
   * True when self is an admin in [groupState].
   */
  @JvmStatic
  fun isSelfAdmin(groupState: DecryptedGroup?, serviceIds: ServiceIds): Boolean {
    return groupState?.members?.any { it.role == Member.Role.ADMINISTRATOR && serviceIds.matches(it.aciBytes) } == true
  }

  /**
   * Builds the [GroupContextV2.DeleteData] to send with [change], or null when nothing in it requests deleting data.
   */
  @JvmStatic
  fun toDeleteData(change: DecryptedGroupChange?): GroupContextV2.DeleteData? {
    if (change == null || (change.deleteMembersDeleteData.isEmpty() && !change.terminateGroupDeleteData)) {
      return null
    }

    return GroupContextV2.DeleteData(
      memberAcis = change.deleteMembersDeleteData,
      terminate = if (change.terminateGroupDeleteData) true else null
    )
  }
}
