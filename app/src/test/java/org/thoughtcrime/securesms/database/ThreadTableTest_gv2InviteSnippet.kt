/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import android.app.Application
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.recipients.RecipientId
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.storageservice.storage.protos.groups.Member
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.signal.storageservice.storage.protos.groups.local.DecryptedMember
import org.signal.storageservice.storage.protos.groups.local.DecryptedPendingMember
import org.signal.storageservice.storage.protos.groups.local.DecryptedString
import org.thoughtcrime.securesms.database.model.GroupsV2UpdateMessageConverter
import org.thoughtcrime.securesms.database.model.databaseprotos.DecryptedGroupV2Context
import org.thoughtcrime.securesms.database.model.databaseprotos.GV2UpdateDescription
import org.thoughtcrime.securesms.database.model.databaseprotos.groupChange
import org.thoughtcrime.securesms.database.model.databaseprotos.groupContext
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import kotlin.random.Random

@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class ThreadTableTest_gv2InviteSnippet {

  @get:Rule
  val recipients = RecipientTestRule()

  private lateinit var alice: RecipientId
  private lateinit var bob: RecipientId
  private lateinit var aliceAci: ACI
  private lateinit var bobAci: ACI
  private lateinit var masterKey: GroupMasterKey
  private lateinit var groupId: GroupId.V2
  private var threadId: Long = -1

  @Before
  fun setUp() {
    alice = recipients.createRecipient("Alice Android", profileSharing = false)
    bob = recipients.createRecipient("Bob Android", profileSharing = false)
    aliceAci = Recipient.resolved(alice).requireAci()
    bobAci = Recipient.resolved(bob).requireAci()

    masterKey = GroupMasterKey(Random.nextBytes(GroupMasterKey.SIZE))
    val group = DecryptedGroup(
      title = "Test group",
      revision = 3,
      members = listOf(adminMember(aliceAci), adminMember(bobAci)),
      pendingMembers = listOf(DecryptedPendingMember(serviceIdBytes = recipients.selfAci.toByteString(), addedByAci = aliceAci.toByteString()))
    )
    groupId = SignalDatabase.groups.create(masterKey, group, null)!!

    val groupRecipientId = SignalDatabase.recipients.getOrInsertFromGroupId(groupId)
    SignalDatabase.recipients.setProfileSharing(groupRecipientId, false)
    threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(groupRecipientId))
  }

  @Test
  fun `first update message for a group self is invited to is attributed to the inviter`() {
    insertUpdate(
      from = alice,
      context = groupContext(masterKey) {
        groupState = SignalDatabase.groups.requireGroup(groupId).requireV2GroupProperties().decryptedGroup
      }
    )

    SignalDatabase.threads.update(threadId, false)

    val extras = SignalDatabase.threads.getThreadRecord(threadId)!!.snippetExtras!!
    assertThat(extras.isGv2Invite).isTrue()
    assertThat(extras.groupAddedBy).isEqualTo(alice.serialize())
  }

  @Test
  fun `later change by another member while self is still pending is an invite`() {
    insertUpdate(
      from = bob,
      context = groupContext(masterKey) {
        change = groupChange(editor = bobAci) {
          newTitle = DecryptedString(value_ = "New title")
          revision = 4
        }
        groupState = DecryptedGroup(revision = 4)
      }
    )

    SignalDatabase.threads.update(threadId, false)

    val extras = SignalDatabase.threads.getThreadRecord(threadId)!!.snippetExtras!!
    assertThat(extras.isGv2Invite).isTrue()
    assertThat(extras.groupAddedBy).isEqualTo(bob.serialize())
  }

  @Test
  fun `first update message is a generic message request when self is not pending`() {
    SignalDatabase.groups.update(masterKey, SignalDatabase.groups.requireGroup(groupId).requireV2GroupProperties().decryptedGroup.copy(pendingMembers = emptyList(), revision = 4), null)
    insertUpdate(
      from = alice,
      context = groupContext(masterKey) {
        groupState = DecryptedGroup(revision = 4)
      }
    )

    SignalDatabase.threads.update(threadId, false)

    val extras = SignalDatabase.threads.getThreadRecord(threadId)!!.snippetExtras!!
    assertThat(extras.isGv2Invite).isFalse()
    assertThat(extras.isMessageRequestAccepted).isFalse()
  }

  private fun insertUpdate(from: RecipientId, context: DecryptedGroupV2Context) {
    val description = GV2UpdateDescription(
      gv2ChangeDescription = context,
      groupChangeUpdate = GroupsV2UpdateMessageConverter.translateDecryptedChange(SignalStore.account.getServiceIds(), context)
    )

    SignalDatabase.messages.insertMessageInbox(IncomingMessage.groupUpdate(from, 1_000L, groupId, description, isNotifiable = false, serverGuid = null))
  }

  private fun adminMember(aci: ACI): DecryptedMember {
    return DecryptedMember(aciBytes = aci.toByteString(), role = Member.Role.ADMINISTRATOR)
  }
}
