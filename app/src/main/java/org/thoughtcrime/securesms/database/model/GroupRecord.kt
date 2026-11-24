package org.thoughtcrime.securesms.database.model

import androidx.annotation.WorkerThread
import org.signal.core.models.recipients.RecipientId
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.storageservice.storage.protos.groups.AccessControl
import org.signal.storageservice.storage.protos.groups.local.EnabledState
import org.thoughtcrime.securesms.database.GroupTable
import org.thoughtcrime.securesms.database.RecipientTable
import org.thoughtcrime.securesms.groups.GroupAccessControl
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.recipients.Recipient
import org.whispersystems.signalservice.api.groupsv2.DecryptedGroupUtil
import org.whispersystems.signalservice.api.push.DistributionId
import java.util.Optional

class GroupRecord(
  val id: GroupId,
  val recipientId: RecipientId,
  val title: String?,
  serializedMembers: String?,
  serializedUnmigratedV1Members: String?,
  val avatarId: Long,
  val avatarKey: ByteArray?,
  val avatarContentType: String?,
  val isMember: Boolean,
  private val terminatedBy: Long = 0,
  val avatarDigest: ByteArray?,
  val isMms: Boolean,
  groupMasterKeyBytes: ByteArray?,
  groupRevision: Int,
  decryptedGroupBytes: ByteArray?,
  val verifiedNameHash: ByteArray? = null,
  val distributionId: DistributionId?,
  val lastForceUpdateTimestamp: Long,
  val groupSendEndorsementExpiration: Long
) {

  val members: List<RecipientId> by lazy {
    if (serializedMembers.isNullOrEmpty()) {
      emptyList()
    } else {
      RecipientId.fromSerializedList(serializedMembers)
    }
  }

  /** V1 members that were lost during the V1->V2 migration  */
  val unmigratedV1Members: List<RecipientId> by lazy {
    if (serializedUnmigratedV1Members.isNullOrEmpty()) {
      emptyList()
    } else {
      RecipientId.fromSerializedList(serializedUnmigratedV1Members)
    }
  }

  private val v2GroupProperties: GroupTable.V2GroupProperties? by lazy {
    if (groupMasterKeyBytes != null && decryptedGroupBytes != null) {
      val groupMasterKey = GroupMasterKey(groupMasterKeyBytes)
      GroupTable.V2GroupProperties(groupMasterKey, groupRevision, decryptedGroupBytes)
    } else {
      null
    }
  }

  val isTerminated: Boolean
    get() = terminatedBy != 0L

  val terminatedByRecipientId: RecipientId?
    get() = if (terminatedBy > 0) RecipientId.from(terminatedBy) else null

  val isActive: Boolean
    get() = isMember && !isTerminated

  val description: String
    get() = v2GroupProperties?.decryptedGroup?.description ?: ""

  val isAnnouncementGroup: Boolean
    get() = v2GroupProperties?.decryptedGroup?.isAnnouncementGroup == EnabledState.ENABLED

  val isV1Group: Boolean
    get() = !isMms && !isV2Group

  val isV2Group: Boolean
    get() = id.isV2

  val hasV2GroupProperties: Boolean
    get() = v2GroupProperties != null

  /** True once the group's data was deleted. Membership may persist until an in-flight send completes, so hide it from UI. */
  val isDeletedDataTombstone: Boolean
    get() = v2GroupProperties?.decryptedGroup?.isDeletedDataTombstone == true

  @get:WorkerThread
  val admins: List<Recipient>
    get() {
      return if (v2GroupProperties != null) {
        val resolved = members.map { Recipient.resolved(it) }
        v2GroupProperties!!.getAdmins(resolved)
      } else {
        emptyList()
      }
    }

  /** Who is allowed to add to the membership of this group. */
  val membershipAdditionAccessControl: GroupAccessControl
    get() {
      return if (hasV2GroupProperties) {
        if ((requireV2GroupProperties().decryptedGroup.accessControl ?: AccessControl()).members == AccessControl.AccessRequired.MEMBER) {
          GroupAccessControl.ALL_MEMBERS
        } else {
          GroupAccessControl.ONLY_ADMINS
        }
      } else if (isV1Group) {
        GroupAccessControl.NO_ONE
      } else if (id.isV1) {
        GroupAccessControl.ALL_MEMBERS
      } else {
        GroupAccessControl.ONLY_ADMINS
      }
    }

  /** Whether this group's invite link exists and is currently open to anyone holding it. */
  val isGroupLinkEnabled: Boolean
    get() {
      if (!hasV2GroupProperties) {
        return false
      }

      val decryptedGroup = requireV2GroupProperties().decryptedGroup
      if (decryptedGroup.inviteLinkPassword.size == 0) {
        return false
      }

      val addFromInviteLink = decryptedGroup.accessControl?.addFromInviteLink ?: return false
      return addFromInviteLink == AccessControl.AccessRequired.ANY || addFromInviteLink == AccessControl.AccessRequired.ADMINISTRATOR
    }

  /** Who is allowed to modify the attributes of this group, name/avatar/timer etc. */
  val attributesAccessControl: GroupAccessControl
    get() {
      return if (hasV2GroupProperties) {
        if ((requireV2GroupProperties().decryptedGroup.accessControl ?: AccessControl()).attributes == AccessControl.AccessRequired.MEMBER) {
          GroupAccessControl.ALL_MEMBERS
        } else {
          GroupAccessControl.ONLY_ADMINS
        }
      } else if (isV1Group) {
        GroupAccessControl.NO_ONE
      } else {
        GroupAccessControl.ALL_MEMBERS
      }
    }

  /**
   * Who is allowed to add member labels in this group.
   *
   * Defaults to ALL_MEMBERS for groups created before this permission was added.
   */
  val memberLabelAccessControl: GroupAccessControl
    get() {
      if (!hasV2GroupProperties) {
        return GroupAccessControl.ALL_MEMBERS
      }

      return when ((requireV2GroupProperties().decryptedGroup.accessControl ?: AccessControl()).memberLabel) {
        AccessControl.AccessRequired.ADMINISTRATOR -> GroupAccessControl.ONLY_ADMINS

        AccessControl.AccessRequired.MEMBER,
        AccessControl.AccessRequired.UNKNOWN, // groups predating this permission
        AccessControl.AccessRequired.ANY,
        AccessControl.AccessRequired.UNSATISFIABLE -> GroupAccessControl.ALL_MEMBERS
      }
    }

  val actionableRequestingMembersCount: Int by lazy {
    if (hasV2GroupProperties && memberLevel(Recipient.self()) == GroupTable.MemberLevel.ADMINISTRATOR) {
      requireV2GroupProperties()
        .decryptedGroup
        .requestingMembers.size
    } else {
      0
    }
  }

  val gv1MigrationSuggestions: List<RecipientId> by lazy {
    if (!isActive || !hasV2GroupProperties || isPendingMember(Recipient.self())) {
      emptyList()
    } else {
      unmigratedV1Members
        .filterNot { members.contains(it) }
        .map { Recipient.resolved(it) }
        .filter { it.isAutoMigratable() }
        .map { it.id }
    }
  }

  fun hasAvatar(): Boolean {
    return avatarId != 0L
  }

  fun requireV2GroupProperties(): GroupTable.V2GroupProperties {
    return v2GroupProperties ?: throw AssertionError()
  }

  fun isAdmin(recipient: Recipient): Boolean {
    return hasV2GroupProperties && requireV2GroupProperties().isAdmin(recipient)
  }

  fun memberLevel(recipient: Recipient): GroupTable.MemberLevel {
    return if (hasV2GroupProperties) {
      val memberLevel = requireV2GroupProperties().memberLevel(recipient.serviceId)
      if (recipient.isSelf && memberLevel == GroupTable.MemberLevel.NOT_A_MEMBER) {
        requireV2GroupProperties().memberLevel(Optional.ofNullable(SignalStore.account.pni))
      } else {
        memberLevel
      }
    } else if (isMms && recipient.isSelf) {
      GroupTable.MemberLevel.FULL_MEMBER
    } else if (members.contains(recipient.id)) {
      GroupTable.MemberLevel.FULL_MEMBER
    } else {
      GroupTable.MemberLevel.NOT_A_MEMBER
    }
  }

  /**
   * Whether or not the recipient is a pending member.
   */
  fun isPendingMember(recipient: Recipient): Boolean {
    if (hasV2GroupProperties) {
      val serviceId = recipient.serviceId
      if (serviceId.isPresent) {
        return DecryptedGroupUtil.findPendingByServiceId(requireV2GroupProperties().decryptedGroup.pendingMembers, serviceId.get())
          .isPresent
      }
    }
    return false
  }

  companion object {
    /**
     * True if the user meets all the requirements to be auto-migrated, otherwise false.
     */
    private fun Recipient.isAutoMigratable(): Boolean {
      return hasServiceId && registered === RecipientTable.RegisteredState.REGISTERED && profileKey != null
    }
  }
}
