/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms

import okio.ByteString
import org.signal.core.models.ServiceId
import org.signal.core.models.recipients.RecipientId
import org.signal.spinner.PluginResult
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.GroupRecord
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.groups.GroupManager
import org.thoughtcrime.securesms.groups.v2.GroupInviteLinkUrl
import org.thoughtcrime.securesms.groups.v2.processing.GroupsV2StateProcessor
import org.thoughtcrime.securesms.recipients.Recipient

/**
 * Performs real GV2 operations against the server through [GroupManager], for multi-device group testing without driving the UI.
 */
object GroupApis {

  private val groupParams = listOf(
    Param("groupId", "", placeholder = "__signal_group__v2__!..."),
    Param("recipientId", "", placeholder = "group recipient id, instead of groupId")
  )

  val apis: Map<String, ApiSpec> = mapOf(
    "groupState" to ApiSpec(::groupState, groupParams + Param("fromServer", "false", placeholder = "true = update to the latest server revision first")),
    "groupCreate" to ApiSpec(
      ::groupCreate,
      listOf(
        Param("title", "Test Group"),
        Param("memberIds", "", placeholder = "comma-separated recipient ids"),
        Param("memberAcis", "", placeholder = "comma-separated ACIs")
      )
    ),
    "groupSetTitle" to ApiSpec(
      ::groupSetTitle,
      groupParams + listOf(
        Param("title", ""),
        Param("times", "1", placeholder = "repeat N times to bump the revision N times, appending r1..rN")
      )
    ),
    "groupAddMembers" to ApiSpec(::groupAddMembers, groupParams + listOf(Param("memberIds", ""), Param("memberAcis", ""))),
    "groupRemoveMembers" to ApiSpec(
      ::groupRemoveMembers,
      groupParams + listOf(
        Param("memberIds", ""),
        Param("memberAcis", ""),
        Param("deleteData", "false", placeholder = "true = also ask members to delete the removed member's data")
      )
    ),
    "groupGetLink" to ApiSpec(::groupGetLink, groupParams + Param("reset", "false", placeholder = "true = cycle the link password first")),
    "groupSetLink" to ApiSpec(::groupSetLink, groupParams + Param("state", "enabled", placeholder = "disabled|enabled|approval")),
    "groupRequests" to ApiSpec(
      ::groupRequests,
      groupParams + listOf(
        Param("action", "approve", placeholder = "approve|deny"),
        Param("memberIds", "", placeholder = "blank = every requesting member")
      )
    ),
    "groupJoin" to ApiSpec(::groupJoin, listOf(Param("url", "", placeholder = "https://signal.group/#..."))),
    "groupLeave" to ApiSpec(::groupLeave, groupParams),
    "groupForceUpdate" to ApiSpec(::groupForceUpdate, groupParams)
  )

  private fun groupState(params: ApiParams): PluginResult = guarded("groupState") {
    var group = when (val lookup = lookupGroup(params)) {
      is GroupLookup.Found -> lookup.group
      is GroupLookup.Failed -> return lookup.error
    }
    if (params.bool("fromServer", false)) {
      GroupManager.updateGroupFromServer(AppDependencies.application, group.requireV2GroupProperties().groupMasterKey, GroupsV2StateProcessor.LATEST, System.currentTimeMillis())
      group = reload(group)
    }
    jsonResult(describe(group))
  }

  private fun groupCreate(params: ApiParams): PluginResult = guarded("groupCreate") {
    val members = memberIds(params).toSet()
    val result = GroupManager.createGroup(AppDependencies.application, members, null, params.string("title") ?: "Test Group", 0)
    val group = SignalDatabase.groups.getGroup(result.groupRecipient.id).get()
    jsonResult(describe(group) + ("threadId" to result.threadId))
  }

  private fun groupSetTitle(params: ApiParams): PluginResult = guarded("groupSetTitle") {
    val group = when (val lookup = lookupGroup(params)) {
      is GroupLookup.Found -> lookup.group
      is GroupLookup.Failed -> return lookup.error
    }
    val title = params.string("title") ?: return errorResult("Missing 'title'")
    val times = params.int("times") ?: 1

    for (i in 1..times) {
      val next = if (times == 1) title else "$title r$i"
      GroupManager.updateGroupDetails(AppDependencies.application, group.id, null, false, next, true, group.description, false)
    }

    jsonResult(describe(reload(group)))
  }

  private fun groupAddMembers(params: ApiParams): PluginResult = guarded("groupAddMembers") {
    val group = when (val lookup = lookupGroup(params)) {
      is GroupLookup.Found -> lookup.group
      is GroupLookup.Failed -> return lookup.error
    }
    val members = memberIds(params)
    if (members.isEmpty()) return errorResult("Need memberIds or memberAcis")

    val result = GroupManager.addMembers(AppDependencies.application, group.id.requirePush(), members)
    jsonResult(describe(reload(group)) + mapOf("added" to result.addedMemberCount, "invited" to result.invitedMembers.map { it.toLong() }))
  }

  private fun groupRemoveMembers(params: ApiParams): PluginResult = guarded("groupRemoveMembers") {
    val group = when (val lookup = lookupGroup(params)) {
      is GroupLookup.Found -> lookup.group
      is GroupLookup.Failed -> return lookup.error
    }
    val members = memberIds(params)
    if (members.isEmpty()) return errorResult("Need memberIds or memberAcis")
    val deleteData = params.bool("deleteData", false)

    for (member in members) {
      GroupManager.ejectAndBanFromGroup(AppDependencies.application, group.id.requireV2(), Recipient.resolved(member), deleteData)
    }

    jsonResult(describe(reload(group)) + ("removed" to members.map { it.toLong() }))
  }

  private fun groupGetLink(params: ApiParams): PluginResult = guarded("groupGetLink") {
    var group = when (val lookup = lookupGroup(params)) {
      is GroupLookup.Found -> lookup.group
      is GroupLookup.Failed -> return lookup.error
    }
    if (params.bool("reset", false)) {
      GroupManager.cycleGroupLinkPassword(AppDependencies.application, group.id.requireV2())
      group = reload(group)
    }

    val properties = group.requireV2GroupProperties()
    val decrypted = properties.decryptedGroup
    val url = if (decrypted.inviteLinkPassword.size > 0) GroupInviteLinkUrl.forGroup(properties.groupMasterKey, decrypted).url else null
    jsonResult(mapOf("url" to url, "linkAccess" to decrypted.accessControl?.addFromInviteLink?.name, "localRevision" to properties.groupRevision))
  }

  private fun groupSetLink(params: ApiParams): PluginResult = guarded("groupSetLink") {
    val group = when (val lookup = lookupGroup(params)) {
      is GroupLookup.Found -> lookup.group
      is GroupLookup.Failed -> return lookup.error
    }
    val state = when (params.string("state") ?: "enabled") {
      "disabled" -> GroupManager.GroupLinkState.DISABLED
      "enabled" -> GroupManager.GroupLinkState.ENABLED
      "approval" -> GroupManager.GroupLinkState.ENABLED_WITH_APPROVAL
      else -> return errorResult("state must be disabled, enabled or approval")
    }

    val url = GroupManager.setGroupLinkEnabledState(AppDependencies.application, group.id.requireV2(), state)
    jsonResult(describe(reload(group)) + ("url" to url?.url))
  }

  private fun groupRequests(params: ApiParams): PluginResult = guarded("groupRequests") {
    val group = when (val lookup = lookupGroup(params)) {
      is GroupLookup.Found -> lookup.group
      is GroupLookup.Failed -> return lookup.error
    }
    val requested = memberIds(params).ifEmpty {
      group.requireV2GroupProperties().decryptedGroup.requestingMembers.mapNotNull { recipientIdFor(it.aciBytes) }
    }
    if (requested.isEmpty()) return errorResult("No requesting members")

    when (params.string("action") ?: "approve") {
      "approve" -> GroupManager.approveRequests(AppDependencies.application, group.id.requireV2(), requested)
      "deny" -> GroupManager.denyRequests(AppDependencies.application, group.id.requireV2(), requested)
      else -> return errorResult("action must be approve or deny")
    }

    jsonResult(describe(reload(group)))
  }

  private fun groupJoin(params: ApiParams): PluginResult = guarded("groupJoin") {
    val url = params.string("url") ?: return errorResult("Missing 'url'")
    val link = GroupInviteLinkUrl.fromUri(url) ?: return errorResult("Not a group link: $url")
    val context = AppDependencies.application

    val joinInfo = GroupManager.getGroupJoinInfoFromServer(context, link.groupMasterKey, link.password)
    val result = GroupManager.joinGroup(context, link.groupMasterKey, link.password, joinInfo, null)
    jsonResult(mapOf("recipientId" to result.groupRecipient.id.toLong(), "threadId" to result.threadId, "pendingApproval" to joinInfo.pendingAdminApproval))
  }

  private fun groupLeave(params: ApiParams): PluginResult = guarded("groupLeave") {
    val group = when (val lookup = lookupGroup(params)) {
      is GroupLookup.Found -> lookup.group
      is GroupLookup.Failed -> return lookup.error
    }
    GroupManager.leaveGroup(AppDependencies.application, group.id.requirePush(), true)
    jsonResult(describe(reload(group)))
  }

  private fun groupForceUpdate(params: ApiParams): PluginResult = guarded("groupForceUpdate") {
    val group = when (val lookup = lookupGroup(params)) {
      is GroupLookup.Found -> lookup.group
      is GroupLookup.Failed -> return lookup.error
    }
    GroupManager.forceSanityUpdateFromServer(AppDependencies.application, group.requireV2GroupProperties().groupMasterKey, System.currentTimeMillis())
    jsonResult(describe(reload(group)))
  }

  private sealed interface GroupLookup {
    data class Found(val group: GroupRecord) : GroupLookup
    data class Failed(val error: PluginResult.ErrorResult) : GroupLookup
  }

  private fun lookupGroup(params: ApiParams): GroupLookup {
    val encodedGroupId = params.string("groupId")
    val recipientId = params.long("recipientId")

    val record = when {
      encodedGroupId != null -> {
        val groupId = parseGroupId(encodedGroupId) ?: return GroupLookup.Failed(errorResult("Malformed groupId '$encodedGroupId'"))
        SignalDatabase.groups.getGroup(groupId)
      }
      recipientId != null -> SignalDatabase.groups.getGroup(RecipientId.from(recipientId))
      else -> return GroupLookup.Failed(errorResult("Need 'groupId' or 'recipientId'"))
    }

    val group = record.orElse(null) ?: return GroupLookup.Failed(errorResult("Group not found"))
    if (!group.isV2Group) return GroupLookup.Failed(errorResult("Only GV2 groups are supported"))
    return GroupLookup.Found(group)
  }

  private fun reload(group: GroupRecord): GroupRecord = SignalDatabase.groups.getGroup(group.id).get()

  private fun memberIds(params: ApiParams): List<RecipientId> {
    val byId = params.list("memberIds").map { RecipientId.from(it.toLong()) }
    val byAci = params.list("memberAcis").map { SignalDatabase.recipients.getOrInsertFromServiceId(ServiceId.ACI.parseOrThrow(it)) }
    return byId + byAci
  }

  private fun recipientIdFor(serviceIdBytes: ByteString): RecipientId? {
    val serviceId = ServiceId.parseOrNull(serviceIdBytes) ?: return null
    return SignalDatabase.recipients.getByServiceId(serviceId).orElse(null)
  }

  private fun memberSummary(serviceIdBytes: ByteString): Map<String, Any?> {
    val recipientId = recipientIdFor(serviceIdBytes)
    return mapOf(
      "serviceId" to ServiceId.parseOrNull(serviceIdBytes)?.toString(),
      "recipientId" to recipientId?.toLong(),
      "name" to recipientId?.let { Recipient.resolved(it).getDisplayName(AppDependencies.application) }
    )
  }

  private fun describe(group: GroupRecord): Map<String, Any?> {
    val properties = group.requireV2GroupProperties()
    val decrypted = properties.decryptedGroup
    val link = if (decrypted.inviteLinkPassword.size > 0) GroupInviteLinkUrl.forGroup(properties.groupMasterKey, decrypted).url else null

    return linkedMapOf(
      "groupId" to group.id.toString(),
      "recipientId" to group.recipientId.toLong(),
      "title" to group.title,
      "active" to group.isActive,
      "localRevision" to properties.groupRevision,
      "linkAccess" to decrypted.accessControl?.addFromInviteLink?.name,
      "link" to link,
      "members" to decrypted.members.map { memberSummary(it.aciBytes) + ("role" to it.role.name) },
      "pending" to decrypted.pendingMembers.map { memberSummary(it.serviceIdBytes) },
      "requesting" to decrypted.requestingMembers.map { memberSummary(it.aciBytes) },
      "banned" to decrypted.bannedMembers.size
    )
  }
}
