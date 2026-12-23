package org.thoughtcrime.securesms.database

import okio.ByteString.Companion.toByteString
import org.signal.core.models.ServiceId
import org.signal.core.models.recipients.RecipientId
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.storageservice.storage.protos.groups.AccessControl
import org.signal.storageservice.storage.protos.groups.GroupChange
import org.signal.storageservice.storage.protos.groups.Member
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroupChange
import org.signal.storageservice.storage.protos.groups.local.DecryptedMember
import org.signal.storageservice.storage.protos.groups.local.DecryptedPendingMember
import org.signal.storageservice.storage.protos.groups.local.DecryptedRequestingMember
import org.signal.storageservice.storage.protos.groups.local.DecryptedString
import org.signal.storageservice.storage.protos.groups.local.DecryptedTimer
import org.signal.storageservice.storage.protos.groups.local.EnabledState
import org.thoughtcrime.securesms.database.model.GroupRecord
import org.thoughtcrime.securesms.groups.GroupId
import org.whispersystems.signalservice.api.groupsv2.DecryptedGroupChangeLog
import org.whispersystems.signalservice.api.groupsv2.GroupHistoryPage
import org.whispersystems.signalservice.api.groupsv2.GroupsV2Operations
import org.whispersystems.signalservice.api.push.DistributionId
import java.util.Optional

fun DecryptedGroupChange.Builder.setNewDescription(description: String) {
  newDescription = DecryptedString(value_ = description)
}

fun DecryptedGroupChange.Builder.setNewTitle(title: String) {
  newTitle = DecryptedString(value_ = title)
}

class ChangeLog(private val revision: Int) {
  var groupSnapshot: DecryptedGroup? = null
  var groupChange: DecryptedGroupChange? = null

  fun change(init: DecryptedGroupChange.Builder.() -> Unit) {
    val builder = DecryptedGroupChange.Builder().revision(revision)
    builder.init()
    groupChange = builder.build()
  }

  fun fullSnapshot(
    extendGroup: DecryptedGroup? = null,
    title: String = extendGroup?.title ?: "",
    avatar: String = extendGroup?.avatar ?: "",
    description: String = extendGroup?.description ?: "",
    accessControl: AccessControl = extendGroup?.accessControl ?: AccessControl(),
    members: List<DecryptedMember> = extendGroup?.members ?: emptyList(),
    pendingMembers: List<DecryptedPendingMember> = extendGroup?.pendingMembers ?: emptyList(),
    requestingMembers: List<DecryptedRequestingMember> = extendGroup?.requestingMembers ?: emptyList(),
    inviteLinkPassword: ByteArray = extendGroup?.inviteLinkPassword?.toByteArray() ?: ByteArray(0),
    disappearingMessageTimer: DecryptedTimer = extendGroup?.disappearingMessagesTimer ?: DecryptedTimer()
  ) {
    groupSnapshot = decryptedGroup(revision, title, avatar, description, accessControl, members, pendingMembers, requestingMembers, inviteLinkPassword, disappearingMessageTimer)
  }
}

class ChangeSet {
  private val changeSet: MutableList<ChangeLog> = mutableListOf()

  fun changeLog(revision: Int, init: ChangeLog.() -> Unit) {
    val entry = ChangeLog(revision)
    entry.init()
    changeSet += entry
  }

  fun toApiResponse(): GroupHistoryPage {
    return GroupHistoryPage(changeSet.map { DecryptedGroupChangeLog(it.groupSnapshot, it.groupChange) }, null, GroupHistoryPage.PagingData.NONE)
  }
}

class GroupChangeData(private val revision: Int, private val groupOperations: GroupsV2Operations.GroupOperations) {
  private val groupChangeBuilder: GroupChange.Builder = GroupChange.Builder()
  private val actionsBuilder: GroupChange.Actions.Builder = GroupChange.Actions.Builder()
  var changeEpoch: Int = GroupsV2Operations.HIGHEST_KNOWN_EPOCH

  val groupChange: GroupChange
    get() {
      return groupChangeBuilder
        .changeEpoch(changeEpoch)
        .actions(actionsBuilder.version(revision).build().encodeByteString())
        .build()
    }

  fun source(serviceId: ServiceId) {
    actionsBuilder.sourceUserId = groupOperations.encryptServiceId(serviceId)
  }

  fun deleteMember(serviceId: ServiceId) {
    actionsBuilder.deleteMembers += GroupChange.Actions.DeleteMemberAction(deletedUserId = groupOperations.encryptServiceId(serviceId))
  }

  fun modifyRole(serviceId: ServiceId, role: Member.Role) {
    actionsBuilder.modifyMemberRoles += GroupChange.Actions.ModifyMemberRoleAction(userId = groupOperations.encryptServiceId(serviceId), role = role)
  }

  fun clearMemberLabel(serviceId: ServiceId) {
    actionsBuilder.modifyMemberLabels += GroupChange.Actions.ModifyMemberLabelAction(
      userId = groupOperations.encryptServiceId(serviceId),
      labelEmoji = okio.ByteString.EMPTY,
      labelString = okio.ByteString.EMPTY
    )
  }

  fun changeMemberLabelAccess(access: AccessControl.AccessRequired) {
    actionsBuilder.modifyMemberLabelAccess = GroupChange.Actions.ModifyMemberLabelAccessControlAction(memberLabelAccess = access)
  }

  fun terminateGroup() {
    actionsBuilder.terminate_group = GroupChange.Actions.TerminateGroupAction()
  }
}

class GroupStateTestData(private val masterKey: GroupMasterKey, private val groupOperations: GroupsV2Operations.GroupOperations? = null) {

  var localState: DecryptedGroup? = null
  var groupRecord: Optional<GroupRecord> = Optional.empty()
  var serverState: DecryptedGroup? = null
  var changeSet: ChangeSet? = null
  var groupChange: GroupChange? = null
  var includeFirst: Boolean = false
  var requestedRevision: Int = 0
  var expectTableCreate: Boolean = false
  var expectTableUpdate: Boolean = false
  var joinedAtRevision: Int? = null

  fun localState(
    active: Boolean = true,
    revision: Int = 0,
    title: String = "",
    avatar: String = "",
    description: String = "",
    accessControl: AccessControl = AccessControl(),
    members: List<DecryptedMember> = emptyList(),
    pendingMembers: List<DecryptedPendingMember> = emptyList(),
    requestingMembers: List<DecryptedRequestingMember> = emptyList(),
    inviteLinkPassword: ByteArray = ByteArray(0),
    disappearingMessageTimer: DecryptedTimer = DecryptedTimer(),
    isPlaceholderGroup: Boolean = false,
    terminated: Boolean = false,
    needsServerSnapshot: Boolean = false,
    isDeletedDataTombstone: Boolean = false
  ) {
    localState = decryptedGroup(revision, title, avatar, description, accessControl, members, pendingMembers, requestingMembers, inviteLinkPassword, disappearingMessageTimer, isPlaceholderGroup, terminated, needsServerSnapshot, isDeletedDataTombstone)
    groupRecord = groupRecord(masterKey, localState!!, active = active)
  }

  fun serverState(
    revision: Int,
    extendGroup: DecryptedGroup? = null,
    title: String = extendGroup?.title ?: "",
    avatar: String = extendGroup?.avatar ?: "",
    description: String = extendGroup?.description ?: "",
    accessControl: AccessControl = extendGroup?.accessControl ?: AccessControl(),
    members: List<DecryptedMember> = extendGroup?.members ?: emptyList(),
    pendingMembers: List<DecryptedPendingMember> = extendGroup?.pendingMembers ?: emptyList(),
    requestingMembers: List<DecryptedRequestingMember> = extendGroup?.requestingMembers ?: emptyList(),
    inviteLinkPassword: ByteArray = extendGroup?.inviteLinkPassword?.toByteArray() ?: ByteArray(0),
    disappearingMessageTimer: DecryptedTimer = extendGroup?.disappearingMessagesTimer ?: DecryptedTimer(),
    terminated: Boolean = extendGroup?.terminated ?: false
  ) {
    serverState = decryptedGroup(revision, title, avatar, description, accessControl, members, pendingMembers, requestingMembers, inviteLinkPassword, disappearingMessageTimer, terminated = terminated)
  }

  fun changeSet(init: ChangeSet.() -> Unit) {
    val changeSet = ChangeSet()
    changeSet.init()
    this.changeSet = changeSet
  }

  fun apiCallParameters(requestedRevision: Int, includeFirst: Boolean) {
    this.requestedRevision = requestedRevision
    this.includeFirst = includeFirst
  }

  fun groupChange(revision: Int, init: GroupChangeData.() -> Unit) {
    val groupChangeData = GroupChangeData(revision, groupOperations!!)
    groupChangeData.init()
    this.groupChange = groupChangeData.groupChange
  }
}

fun groupRecord(
  masterKey: GroupMasterKey,
  decryptedGroup: DecryptedGroup,
  id: GroupId = GroupId.v2(masterKey),
  recipientId: RecipientId = RecipientId.from(100),
  members: String = "1",
  unmigratedV1Members: String? = null,
  avatarId: Long = 1,
  avatarKey: ByteArray = ByteArray(0),
  avatarContentType: String = "",
  active: Boolean = true,
  avatarDigest: ByteArray = ByteArray(0),
  mms: Boolean = false,
  distributionId: DistributionId? = null
): Optional<GroupRecord> {
  return Optional.of(
    GroupRecord(
      id = id,
      recipientId = recipientId,
      title = decryptedGroup.title,
      serializedMembers = members,
      serializedUnmigratedV1Members = unmigratedV1Members,
      avatarId = avatarId,
      avatarKey = avatarKey,
      avatarContentType = avatarContentType,
      isMember = active,
      terminatedBy = if (decryptedGroup.terminated) -1L else 0L,
      avatarDigest = avatarDigest,
      isMms = mms,
      groupMasterKeyBytes = masterKey.serialize(),
      groupRevision = decryptedGroup.revision,
      decryptedGroupBytes = decryptedGroup.encode(),
      distributionId = distributionId,
      lastForceUpdateTimestamp = System.currentTimeMillis(),
      groupSendEndorsementExpiration = 0
    )
  )
}

fun decryptedGroup(
  revision: Int = 0,
  title: String = "",
  avatar: String = "",
  description: String = "",
  accessControl: AccessControl = AccessControl(),
  members: List<DecryptedMember> = emptyList(),
  pendingMembers: List<DecryptedPendingMember> = emptyList(),
  requestingMembers: List<DecryptedRequestingMember> = emptyList(),
  inviteLinkPassword: ByteArray = ByteArray(0),
  disappearingMessageTimer: DecryptedTimer = DecryptedTimer(),
  isPlaceholderGroup: Boolean = false,
  terminated: Boolean = false,
  needsServerSnapshot: Boolean = false,
  isDeletedDataTombstone: Boolean = false
): DecryptedGroup {
  return DecryptedGroup(
    accessControl = accessControl,
    avatar = avatar,
    description = description,
    disappearingMessagesTimer = disappearingMessageTimer,
    inviteLinkPassword = inviteLinkPassword.toByteString(),
    isAnnouncementGroup = EnabledState.DISABLED,
    title = title,
    revision = revision,
    members = members,
    pendingMembers = pendingMembers,
    requestingMembers = requestingMembers,
    isPlaceholderGroup = isPlaceholderGroup,
    terminated = terminated,
    needsServerSnapshot = needsServerSnapshot,
    isDeletedDataTombstone = isDeletedDataTombstone
  )
}
