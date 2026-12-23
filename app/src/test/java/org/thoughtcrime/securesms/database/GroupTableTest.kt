/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import android.app.Application
import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEmpty
import assertk.assertions.isNotEmpty
import com.bumptech.glide.Glide
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.database.SqlUtil
import org.signal.core.database.deleteAll
import org.signal.core.database.update
import org.signal.core.database.withinTransaction
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.readToList
import org.signal.core.util.requireLong
import org.signal.libsignal.zkgroup.ServerSecretParams
import org.signal.libsignal.zkgroup.groups.ClientZkGroupCipher
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.libsignal.zkgroup.groups.GroupSecretParams
import org.signal.libsignal.zkgroup.groupsend.GroupSendDerivedKeyPair
import org.signal.libsignal.zkgroup.groupsend.GroupSendEndorsementsResponse
import org.signal.storageservice.storage.protos.groups.Member
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.signal.storageservice.storage.protos.groups.local.DecryptedMember
import org.thoughtcrime.securesms.crypto.SenderKeyUtil
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.CoroutineDispatcherRule
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.whispersystems.signalservice.api.groupsv2.ReceivedGroupSendEndorsements
import org.whispersystems.signalservice.api.profiles.SignalServiceProfile
import java.security.SecureRandom
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class GroupTableTest {

  @get:Rule
  val recipients = RecipientTestRule()

  @get:Rule
  val coroutineDispatcherRule = CoroutineDispatcherRule(UnconfinedTestDispatcher())

  private lateinit var groupTable: GroupTable
  private lateinit var threadTable: ThreadTable
  private lateinit var alice: RecipientId
  private lateinit var bob: RecipientId

  @Before
  fun setUp() {
    groupTable = SignalDatabase.groups
    threadTable = SignalDatabase.threads

    groupTable.writableDatabase.deleteAll(GroupTable.TABLE_NAME)
    groupTable.writableDatabase.deleteAll(GroupTable.MembershipTable.TABLE_NAME)

    threadTable.writableDatabase.deleteAll(ThreadTable.TABLE_NAME)

    alice = recipients.createRecipient("Buddy #0")
    bob = recipients.createRecipient("Buddy #1")
  }

  @Test
  fun whenICreateGroupV2_thenIExpectMemberRowsPopulated() {
    val groupId = insertPushGroup()

    //language=sql
    val members: List<RecipientId> = groupTable.writableDatabase.query(
      """
      SELECT ${GroupTable.MembershipTable.RECIPIENT_ID}
      FROM ${GroupTable.MembershipTable.TABLE_NAME}
      WHERE ${GroupTable.MembershipTable.GROUP_ID} = "${groupId.serialize()}"
      """.trimIndent()
    ).readToList {
      RecipientId.from(it.requireLong(GroupTable.RECIPIENT_ID))
    }

    assertEquals(2, members.size)
  }

  @Test
  fun givenALeftGroup_whenIDeleteGroup_thenIExpectGroupDeleted() {
    val groupId = insertPushGroup()
    val threadId = insertThread(groupId)

    groupTable.setMember(groupId, false)

    threadTable.deleteConversation(threadId)
    groupTable.clearGroupIfLeftAndDeleted(groupId)

    assertFalse(groupTable.getGroup(groupId).isPresent)
  }

  @Test
  fun givenATerminatedGroup_whenIDeleteGroup_thenIExpectGroupDeleted() {
    val groupId = insertPushGroup()
    val threadId = insertThread(groupId)

    groupTable.setMember(groupId, true)
    groupTable.setTerminatedBy(groupId, alice)
    threadTable.deleteConversation(threadId)

    groupTable.clearGroupIfLeftAndDeleted(groupId)

    assertFalse(groupTable.getGroup(groupId).isPresent)
  }

  @Test
  fun givenALeftGroup_whenIDeleteGroup_thenIExpectMembershipDeleted() {
    val groupId = insertPushGroup()
    val threadId = insertThread(groupId)

    groupTable.setMember(groupId, false)
    threadTable.deleteConversation(threadId)

    groupTable.clearGroupIfLeftAndDeleted(groupId)

    val remainingMembers = groupTable.getGroupMembers(groupId, GroupTable.MemberSet.FULL_MEMBERS_INCLUDING_SELF)

    assertTrue(remainingMembers.isEmpty())
  }

  @Test
  fun givenAGroupWeAreStillAMemberOf_whenIDeleteGroup_thenIExpectGroupRetained() {
    val groupId = insertPushGroup()
    val threadId = insertThread(groupId)

    threadTable.deleteConversation(threadId)
    groupTable.clearGroupIfLeftAndDeleted(groupId)

    assertTrue(groupTable.getGroup(groupId).isPresent)
  }

  @Test
  fun givenAGroup_whenILeave_thenIExpectGroupRetained() {
    val groupId = insertPushGroup()
    val threadId = insertThread(groupId)
    SignalDatabase.threads.markAsActiveEarly(threadId)
    groupTable.setMember(groupId, false)

    groupTable.clearGroupIfLeftAndDeleted(groupId)

    assertTrue(groupTable.getGroup(groupId).isPresent)
  }

  @Test
  fun givenALeftGroup_whenIBlockAndDelete_thenIExpectGroupIdRetained() {
    val groupId = insertPushGroup()
    val threadId = insertThread(groupId)
    val recipientId = SignalDatabase.recipients.getByGroupId(groupId).get()

    groupTable.setMember(groupId, false)
    SignalDatabase.recipients.setBlocked(recipientId, true, 0)
    SignalDatabase.threads.deleteConversation(threadId)

    groupTable.clearGroupIfLeftAndDeleted(groupId)

    assertEquals(groupId, groupTable.getGroup(groupId).get().id)
    assertFalse(groupTable.getGroup(groupId).get().hasV2GroupProperties)
  }

  @Test
  fun givenALeftGroupOnAMultiDeviceAccount_whenIDelete_thenIExpectGroupStubRetainedWithoutProperties() {
    val groupId = insertPushGroup()
    val threadId = insertThread(groupId)

    every { recipients.signalStore.account.isMultiDevice } returns true
    groupTable.setMember(groupId, false)
    threadTable.deleteConversation(threadId)

    groupTable.clearGroupIfLeftAndDeleted(groupId)

    val record = groupTable.getGroup(groupId)
    assertTrue(record.isPresent)
    assertFalse(record.get().hasV2GroupProperties)
    assertTrue(SignalDatabase.recipients.getByGroupId(groupId).isPresent)
  }

  @Test
  fun givenALeftGroupOnASingleDevice_whenIDelete_thenIExpectRecipientRowAlsoDeleted() {
    val groupId = insertPushGroup()
    val threadId = insertThread(groupId)

    groupTable.setMember(groupId, false)
    threadTable.deleteConversation(threadId)

    groupTable.clearGroupIfLeftAndDeleted(groupId)

    assertFalse(groupTable.getGroup(groupId).isPresent)
    assertFalse(SignalDatabase.recipients.getByGroupId(groupId).isPresent)
  }

  @Test
  fun givenAMemberWithADeletedThread_whenILeaveLater_thenIExpectClearOnlyAfterTheSecondEvent() {
    val groupId = insertPushGroup()
    val threadId = insertThread(groupId)

    threadTable.deleteConversation(threadId)
    groupTable.clearGroupIfLeftAndDeleted(groupId)
    assertTrue("Still a member, so the deleted thread alone must not clear the group", groupTable.getGroup(groupId).isPresent)

    groupTable.setMember(groupId, false)
    groupTable.clearGroupIfLeftAndDeleted(groupId)
    assertFalse("Leaving after the thread was deleted should trigger the clear", groupTable.getGroup(groupId).isPresent)
  }

  @Test
  fun givenALeftGroup_whenIClearByRecipientId_thenIExpectGroupDeleted() {
    val groupId = insertPushGroup()
    val threadId = insertThread(groupId)
    val recipientId = SignalDatabase.recipients.getByGroupId(groupId).get()

    groupTable.setMember(groupId, false)
    threadTable.deleteConversation(threadId)

    groupTable.clearGroupIfLeftAndDeleted(recipientId)

    assertFalse(groupTable.getGroup(groupId).isPresent)
  }

  @Test
  fun givenAGroupV2_whenIGetGroupsContainingMember_thenIExpectGroup() {
    val groupId = insertPushGroup()
    insertThread(groupId)

    val groups = groupTable.getGroupsContainingMember(alice, false)

    assertEquals(1, groups.size)
    assertEquals(groupId, groups[0].id)
  }

  @Test
  fun givenAnMmsGroup_whenIGetMembers_thenIExpectAllMembers() {
    val groupId = insertMmsGroup()

    val groups = groupTable.getGroupMemberIds(groupId, GroupTable.MemberSet.FULL_MEMBERS_INCLUDING_SELF)

    assertEquals(2, groups.size)
  }

  @Test
  fun givenGroups_whenIGetGroups_thenIExpectBothGroups() {
    insertPushGroup()
    insertMmsGroup(members = listOf(bob))

    val groups = groupTable.getGroups()

    assertEquals(2, groups.cursor?.count)
  }

  @Test
  fun givenAGroup_whenIGetGroup_thenIExpectGroup() {
    val v2Group = insertPushGroup()
    insertThread(v2Group)

    val groupRecord = groupTable.getGroup(v2Group).get()
    assertEquals(setOf(recipients.self, alice), groupRecord.members.toSet())
  }

  @Test
  fun givenAGroupAndARemap_whenIGetGroup_thenIExpectRemap() {
    val v2Group = insertPushGroup()
    insertThread(v2Group)

    groupTable.writableDatabase.withinTransaction {
      RemappedRecords.getInstance().addRecipient(alice, bob)
    }

    val groupRecord = groupTable.getGroup(v2Group).get()
    assertEquals(setOf(recipients.self, bob), groupRecord.members.toSet())
  }

  @Test
  fun givenAGroup_whenIRemapRecipientsThatHaveAConflict_thenIExpectDeletion() {
    val v2Group = insertPushGroupWithSelfAndOthers(listOf(alice, bob))

    insertThread(v2Group)

    groupTable.remapRecipient(alice, bob)

    val groupRecord = groupTable.getGroup(v2Group).get()

    assertEquals(setOf(recipients.self, bob), groupRecord.members.toSet())
  }

  @Test
  fun givenAGroup_whenIRemapRecipients_thenIExpectRemap() {
    val v2Group = insertPushGroup()
    insertThread(v2Group)

    groupTable.remapRecipient(alice, bob)

    val groupRecord = groupTable.getGroup(v2Group).get()

    assertEquals(setOf(recipients.self, bob), groupRecord.members.toSet())
  }

  @Test
  fun givenAGroupAndMember_whenIIsCurrentMember_thenIExpectTrue() {
    val v2Group = insertPushGroup()

    val actual = groupTable.isCurrentMember(v2Group.requirePush(), alice)

    assertTrue(actual)
  }

  @Test
  fun givenAGroupAndMember_whenIRemove_thenIExpectNotAMember() {
    val v2Group = insertPushGroup()

    groupTable.remove(v2Group, alice)
    val actual = groupTable.isCurrentMember(v2Group.requirePush(), alice)

    assertFalse(actual)
  }

  @Test
  fun givenAGroupAndNonMember_whenIIsCurrentMember_thenIExpectFalse() {
    val v2Group = insertPushGroup()

    val actual = groupTable.isCurrentMember(v2Group.requirePush(), bob)

    assertFalse(actual)
  }

  @Test
  fun givenTwoGroupsWithoutMembers_whenIQueryThem_thenIExpectEach() {
    val g1 = insertPushGroup(members = emptyList())
    val g2 = insertPushGroup(members = emptyList())

    val gr1 = groupTable.getGroup(g1)
    val gr2 = groupTable.getGroup(g2)

    assertEquals(g1, gr1.get().id)
    assertEquals(g2, gr2.get().id)
  }

  @Test
  fun givenASharedActiveGroupWithoutAThread_whenISearchForRecipientsWithGroupsInCommon_thenIExpectThatGroup() {
    val groupInCommon = insertPushGroup()
    val expected = Recipient.resolved(alice)

    SignalDatabase.recipients.setProfileSharing(expected.id, false)

    SignalDatabase.recipients.queryGroupMemberContacts("Buddy")!!.use {
      assertTrue(it.moveToFirst())
      assertEquals(1, it.count)
      assertEquals(expected.id.toLong(), it.requireLong(RecipientTable.ID))
    }

    val groups = groupTable.getPushGroupsContainingMember(expected.id)
    assertEquals(1, groups.size)
    assertEquals(groups[0].id, groupInCommon)
  }

  @Test
  fun givenTwoGroupsWithANameThatSharesAToken_whenISearchForTheSharedToken_thenIExpectBothGroups() {
    insertPushGroup("Group Alice")
    insertPushGroup("Group Bob")

    SignalDatabase.groups.queryGroupsByTitle(
      inputQuery = "Group",
      includeInactive = false,
      excludeV1 = false,
      excludeMms = false
    ).use {
      assertEquals(2, it.cursor?.count)

      val firstGroup = it.getNext()
      val secondGroup = it.getNext()

      assertEquals("Group Alice", firstGroup?.title)
      assertEquals("Group Bob", secondGroup?.title)
    }
  }

  @Test
  fun givenTwoGroupsWithANameThatSharesAToken_whenISearchForAnUnsharedToken_thenIExpectOneGroup() {
    insertPushGroup("Group Alice")
    insertPushGroup("Group Bob")

    SignalDatabase.groups.queryGroupsByTitle(
      inputQuery = "Alice",
      includeInactive = false,
      excludeV1 = false,
      excludeMms = false
    ).use {
      assertEquals(1, it.cursor?.count)

      val firstGroup = it.getNext()

      assertEquals("Group Alice", firstGroup?.title)
    }
  }

  @Test
  fun givenAGroupWithThreeTokens_whenISearchForTheFirstAndLastToken_thenIExpectThatGroup() {
    insertPushGroup("Group & Alice")

    SignalDatabase.groups.queryGroupsByTitle(
      inputQuery = "Group Alice",
      includeInactive = false,
      excludeV1 = false,
      excludeMms = false
    ).use {
      assertEquals(1, it.cursor?.count)

      val firstGroup = it.getNext()

      assertEquals("Group & Alice", firstGroup?.title)
    }
  }

  @Test
  fun givenTwoGroupsWithSharedTokens_whenISearchForAnExactMatch_thenIExpectThatGroupFirst() {
    insertPushGroup("Group Alice Bob")
    insertPushGroup("Group Bob")

    SignalDatabase.groups.queryGroupsByTitle(
      inputQuery = "Group Bob",
      includeInactive = false,
      excludeV1 = false,
      excludeMms = false
    ).use {
      assertEquals(2, it.cursor?.count)

      val firstGroup = it.getNext()
      val second = it.getNext()

      assertEquals("Group Bob", firstGroup?.title)
      assertEquals("Group Alice Bob", second?.title)
    }
  }

  @Test
  fun givenGroupsWithThreads_whenIGetV2GroupsForRefresh_thenIExpectPinnedThenMostRecentFirst() {
    val older = insertPushGroup()
    val newer = insertPushGroup()
    val pinned = insertPushGroup()
    setThreadDate(insertThread(older), 1000)
    setThreadDate(insertThread(newer), 2000)
    val pinnedThreadId = insertThread(pinned)
    setThreadDate(pinnedThreadId, 500)
    threadTable.pinConversations(listOf(pinnedThreadId))

    assertEquals(listOf(pinned, newer, older), groupTable.getV2GroupsForRefresh(includeInactive = true).map { it.id })
  }

  @Test
  fun givenAGroupWithoutAThread_whenIGetV2GroupsForRefresh_thenIExpectItAfterGroupsWithThreads() {
    val noThread = insertPushGroup()
    val withThread = insertPushGroup()
    setThreadDate(insertThread(withThread), 1000)

    assertEquals(listOf(withThread, noThread), groupTable.getV2GroupsForRefresh(includeInactive = true).map { it.id })
  }

  @Test
  fun givenALeftGroup_whenIGetV2GroupsForRefresh_thenIExpectItAfterActiveGroups() {
    val left = insertPushGroup()
    val active = insertPushGroup()
    setThreadDate(insertThread(left), 2000)
    setThreadDate(insertThread(active), 1000)
    groupTable.setMember(left, false)

    assertEquals(listOf(active, left), groupTable.getV2GroupsForRefresh(includeInactive = true).map { it.id })
  }

  @Test
  fun givenALeftGroup_whenIGetV2GroupsForRefreshExcludingInactive_thenIExpectItExcluded() {
    val left = insertPushGroup()
    val active = insertPushGroup()
    groupTable.setMember(left, false)

    assertEquals(listOf(active), groupTable.getV2GroupsForRefresh(includeInactive = false).map { it.id })
  }

  @Test
  fun givenALimit_whenIGetV2GroupsForRefresh_thenIExpectOnlyTheMostRecentGroups() {
    val oldest = insertPushGroup()
    val middle = insertPushGroup()
    val newest = insertPushGroup()
    setThreadDate(insertThread(oldest), 1000)
    setThreadDate(insertThread(middle), 2000)
    setThreadDate(insertThread(newest), 3000)

    assertEquals(listOf(newest, middle), groupTable.getV2GroupsForRefresh(includeInactive = true, limit = 2).map { it.id })
  }

  @Test
  fun givenTerminatedAndMmsGroups_whenIGetV2GroupsForRefresh_thenIExpectThemExcluded() {
    val active = insertPushGroup()
    val terminated = insertPushGroup()
    groupTable.setTerminatedBy(terminated, alice)
    insertMmsGroup()

    assertEquals(listOf(active), groupTable.getV2GroupsForRefresh(includeInactive = true).map { it.id })
  }

  @Test
  fun `deleting group data keeps only identity and title`() {
    val groupId = insertPushGroup(title = "Keep Me").requireV2()
    val threadId = insertThread(groupId)
    groupTable.getOrCreateDistributionId(groupId)

    val terminatedState = groupTable.requireGroup(groupId).requireV2GroupProperties().decryptedGroup.newBuilder()
      .revision(3)
      .description("Remove me")
      .avatar("avatar-key")
      .terminated(true)
      .build()
    groupTable.update(groupId, terminatedState, null, alice)
    SignalDatabase.drafts.replaceDrafts(threadId, listOf(DraftTable.Draft(DraftTable.Draft.TEXT, "draft")))

    val glide = mockk<Glide>(relaxed = true)
    mockkStatic(Glide::class)
    every { Glide.get(any()) } returns glide

    groupTable.deleteGroupData(groupId)
    unmockkStatic(Glide::class)

    verify { glide.clearDiskCache() }

    val record = groupTable.requireGroup(groupId)
    assertEquals("Keep Me", record.title)
    assertEquals(alice, record.terminatedByRecipientId)
    assertEquals(DecryptedGroup(title = "Keep Me", revision = 3, terminated = true, isDeletedDataTombstone = true), record.requireV2GroupProperties().decryptedGroup)
    assertEquals(null, record.distributionId)
    assertFalse(record.isActive)
    assertThat(groupTable.getGroupMembers(groupId, GroupTable.MemberSet.FULL_MEMBERS_INCLUDING_SELF)).isEmpty()
    assertEquals(threadId, threadTable.getThreadIdFor(record.recipientId))
    assertThat(SignalDatabase.drafts.getDrafts(threadId)).isEmpty()
  }

  @Test
  fun `deleting group display data keeps membership and distribution id for an in flight send`() {
    val groupId = insertPushGroup(title = "Keep Me").requireV2()
    val threadId = insertThread(groupId)
    val distributionId = groupTable.getOrCreateDistributionId(groupId)
    val membersBefore = groupTable.requireGroup(groupId).members
    SignalDatabase.drafts.replaceDrafts(threadId, listOf(DraftTable.Draft(DraftTable.Draft.TEXT, "draft")))

    mockkStatic(Glide::class)
    every { Glide.get(any()) } returns mockk(relaxed = true)

    groupTable.deleteGroupDisplayData(groupId)
    unmockkStatic(Glide::class)

    val record = groupTable.requireGroup(groupId)
    assertEquals(true, record.isDeletedDataTombstone)
    assertEquals(distributionId, record.distributionId)
    assertTrue(record.isActive)
    assertThat(membersBefore).isNotEmpty()
    assertEquals(membersBefore, record.members)
    assertThat(SignalDatabase.drafts.getDrafts(threadId)).isEmpty()
  }

  @Test
  fun `deleting group display data with a thread marks its messages for delete`() {
    val groupId = insertPushGroup(title = "Keep Me").requireV2()
    val threadId = insertThread(groupId)

    mockkStatic(Glide::class)
    every { Glide.get(any()) } returns mockk(relaxed = true)

    groupTable.deleteGroupDisplayData(groupId, threadId, 500)
    unmockkStatic(Glide::class)

    assertEquals(true, groupTable.requireGroup(groupId).isDeletedDataTombstone)
    assertEquals(500L, threadTable.getPendingMessageDelete(threadId))
  }

  @Test
  fun `deleting group send data after display data matches a full delete`() {
    val groupId = insertPushGroup(title = "Keep Me").requireV2()
    groupTable.getOrCreateDistributionId(groupId)

    mockkStatic(Glide::class)
    every { Glide.get(any()) } returns mockk(relaxed = true)

    groupTable.deleteGroupDisplayData(groupId)
    groupTable.deleteGroupSendData(groupId)
    unmockkStatic(Glide::class)

    val record = groupTable.requireGroup(groupId)
    assertEquals(DecryptedGroup(title = "Keep Me", isDeletedDataTombstone = true), record.requireV2GroupProperties().decryptedGroup)
    assertEquals(null, record.distributionId)
    assertFalse(record.isActive)
    assertThat(record.members).isEmpty()
  }

  @Test
  fun `no members lack a capability when everyone supports it`() {
    val group = recipients.createGroup(recipients.createRecipient("Alice"), recipients.createRecipient("Bob"))

    assertThat(groupTable.getMembersWithoutCapability(group.groupId, RecipientTable.Capabilities.ADMIN_REMOVE_AND_DELETE)).isEmpty()
  }

  @Test
  fun `members without a capability or with an unknown capability are returned, excluding self`() {
    val supported = recipients.createRecipient("Alice")
    val notSupported = recipients.createRecipient("Bob")
    val unknown = recipients.createRecipient("Carol")
    SignalDatabase.recipients.setCapabilities(
      notSupported,
      SignalServiceProfile.Capabilities(storage = true, storageServiceEncryptionV2 = true, usernameSyncMessages = true, optionalPhoneNumber = false, adminRemoveAndDelete = false)
    )
    SignalDatabase.recipients.writableDatabase
      .update(RecipientTable.TABLE_NAME)
      .values(RecipientTable.CAPABILITIES to 0)
      .where("${RecipientTable.ID} = ?", unknown)
      .run()

    val group = recipients.createGroup(supported, notSupported, unknown)

    assertThat(groupTable.getMembersWithoutCapability(group.groupId, RecipientTable.Capabilities.ADMIN_REMOVE_AND_DELETE)).containsExactlyInAnyOrder(notSupported, unknown)
  }

  @Test
  fun `deleted group data values account for every column`() {
    val keptColumns = setOf(
      GroupTable.ID,
      GroupTable.RECIPIENT_ID,
      GroupTable.GROUP_ID,
      GroupTable.V2_MASTER_KEY,
      GroupTable.TITLE,
      GroupTable.V2_VERIFIED_NAME_HASH,
      GroupTable.V2_REVISION,
      GroupTable.TIMESTAMP,
      GroupTable.TERMINATED_BY,
      GroupTable.MMS,
      GroupTable.SHOW_AS_STORY_STATE,
      GroupTable.LAST_FORCE_UPDATE_TIMESTAMP
    )

    val resetColumns = groupTable.buildDeletedDisplayDataValues(DecryptedGroup()).keySet() + groupTable.buildDeletedSendDataValues().keySet()
    val allColumns = SqlUtil.getAllColumns(groupTable.writableDatabase, GroupTable.TABLE_NAME)
    val uncategorized = allColumns - resetColumns - keptColumns

    assertThat(allColumns).isNotEmpty()
    assertThat(uncategorized).isEmpty()
  }

  @Test
  fun `when we leave a group without new endorsements, then remaining members keep their endorsements`() {
    mockkStatic(SenderKeyUtil::class)
    every { SenderKeyUtil.rotateOurKey(any()) } just Runs

    val groupMasterKey = GroupMasterKey(Random.nextBytes(GroupMasterKey.SIZE))
    val expiration = endorsementExpiration()
    val group = decryptedGroup(listOf(recipients.selfAci, aliceAci(), bobAci()), revision = 0)
    val groupId = groupTable.create(groupMasterKey, group, issueEndorsements(groupMasterKey, listOf(recipients.selfAci, aliceAci(), bobAci()), expiration))!!

    groupTable.update(groupMasterKey, decryptedGroup(listOf(aliceAci(), bobAci()), revision = 1), null)

    val endorsements = groupTable.getGroupSendEndorsements(groupId)
    assertEquals(expiration.toEpochMilli(), groupTable.getGroupSendEndorsementsExpiration(groupId))
    assertThat(endorsements.endorsements.keys).containsExactlyInAnyOrder(alice, bob)
    assertFalse(endorsements.isMissingAnyEndorsements())
    assertFalse(groupTable.getGroup(groupId).get().isActive)

    unmockkStatic(SenderKeyUtil::class)
  }

  @Test
  fun `when another member is removed without new endorsements, then endorsements are cleared`() {
    mockkStatic(SenderKeyUtil::class)
    every { SenderKeyUtil.rotateOurKey(any()) } just Runs

    val groupMasterKey = GroupMasterKey(Random.nextBytes(GroupMasterKey.SIZE))
    val group = decryptedGroup(listOf(recipients.selfAci, aliceAci(), bobAci()), revision = 0)
    val groupId = groupTable.create(groupMasterKey, group, issueEndorsements(groupMasterKey, listOf(recipients.selfAci, aliceAci(), bobAci()), endorsementExpiration()))!!

    groupTable.update(groupMasterKey, decryptedGroup(listOf(recipients.selfAci, aliceAci()), revision = 1), null)

    assertEquals(0L, groupTable.getGroupSendEndorsementsExpiration(groupId))
    assertTrue(groupTable.getGroupSendEndorsements(groupId).endorsements.values.all { it == null })

    unmockkStatic(SenderKeyUtil::class)
  }

  private fun aliceAci(): ACI = Recipient.resolved(alice).requireAci()

  private fun bobAci(): ACI = Recipient.resolved(bob).requireAci()

  private fun decryptedGroup(members: List<ACI>, revision: Int): DecryptedGroup {
    return DecryptedGroup.Builder()
      .title("Test Group")
      .members(
        members.map { aci ->
          DecryptedMember.Builder()
            .aciBytes(aci.toByteString())
            .joinedAtRevision(0)
            .role(Member.Role.DEFAULT)
            .build()
        }
      )
      .revision(revision)
      .build()
  }

  private fun endorsementExpiration(): Instant {
    val dayStart = TimeUnit.DAYS.toSeconds(TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis()))
    return Instant.ofEpochSecond(dayStart + TimeUnit.DAYS.toSeconds(2))
  }

  private fun issueEndorsements(groupMasterKey: GroupMasterKey, members: List<ACI>, expiration: Instant): ReceivedGroupSendEndorsements {
    val serverSecretParams = ServerSecretParams.generate()
    val groupSecretParams = GroupSecretParams.deriveFromMasterKey(groupMasterKey)
    val cipher = ClientZkGroupCipher(groupSecretParams)
    val response = GroupSendEndorsementsResponse.issue(
      members.map { cipher.encrypt(it.libSignalAci) },
      GroupSendDerivedKeyPair.forExpiration(expiration, serverSecretParams)
    )
    val received = response.receive(
      members.map { it.libSignalAci },
      recipients.selfAci.libSignalAci,
      Instant.now(),
      groupSecretParams,
      serverSecretParams.publicParams
    )
    return ReceivedGroupSendEndorsements(expiration, members, received)
  }

  private fun setThreadDate(threadId: Long, date: Long) {
    threadTable.writableDatabase
      .update(ThreadTable.TABLE_NAME)
      .values(ThreadTable.DATE to date)
      .where("${ThreadTable.ID} = ?", threadId)
      .run()
  }

  private fun insertThread(groupId: GroupId): Long {
    val groupRecipient = SignalDatabase.recipients.getByGroupId(groupId).get()
    return SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(groupRecipient))
  }

  private fun insertMmsGroup(members: List<RecipientId> = listOf(recipients.self, alice)): GroupId {
    val id = GroupId.createMms(SecureRandom())
    groupTable.create(id, null, members)
    return id
  }

  private fun insertPushGroup(
    title: String = "Test Group",
    members: List<DecryptedMember> = listOf(
      DecryptedMember.Builder()
        .aciBytes(recipients.selfAci.toByteString())
        .joinedAtRevision(0)
        .role(Member.Role.DEFAULT)
        .build(),
      DecryptedMember.Builder()
        .aciBytes(Recipient.resolved(alice).requireAci().toByteString())
        .joinedAtRevision(0)
        .role(Member.Role.DEFAULT)
        .build()
    )
  ): GroupId {
    val groupMasterKey = GroupMasterKey(Random.nextBytes(GroupMasterKey.SIZE))
    val decryptedGroupState = DecryptedGroup.Builder()
      .title(title)
      .members(members)
      .revision(0)
      .build()

    return groupTable.create(groupMasterKey, decryptedGroupState, null)!!
  }

  private fun insertPushGroupWithSelfAndOthers(others: List<RecipientId>): GroupId {
    val groupMasterKey = GroupMasterKey(Random.nextBytes(GroupMasterKey.SIZE))

    val selfMember: DecryptedMember = DecryptedMember.Builder()
      .aciBytes(recipients.selfAci.toByteString())
      .joinedAtRevision(0)
      .role(Member.Role.DEFAULT)
      .build()

    val otherMembers: List<DecryptedMember> = others.map { id ->
      DecryptedMember.Builder()
        .aciBytes(Recipient.resolved(id).requireAci().toByteString())
        .joinedAtRevision(0)
        .role(Member.Role.DEFAULT)
        .build()
    }

    val decryptedGroupState = DecryptedGroup.Builder()
      .members(listOf(selfMember) + otherMembers)
      .revision(0)
      .build()

    return groupTable.create(groupMasterKey, decryptedGroupState, null)!!
  }

  /**
   * Guards [GroupTable.clearGroupRecipient]: every group column must be either blanked by [GroupTable.buildClearedGroupValues]
   * or explicitly listed here as intentionally preserved. Adding a column without categorizing it fails this test so we don't silently leak it.
   */
  @Test
  fun buildClearedGroupValues_accountsForEveryColumn() {
    val keptColumns = setOf(
      GroupTable.ID,
      GroupTable.RECIPIENT_ID,
      GroupTable.GROUP_ID,
      GroupTable.V2_MASTER_KEY
    )

    val clearedColumns = groupTable.buildClearedGroupValues().keySet()
    val allColumns = SqlUtil.getAllColumns(groupTable.writableDatabase, GroupTable.TABLE_NAME)
    val uncategorized = allColumns - clearedColumns - keptColumns

    assertThat(allColumns).isNotEmpty()
    assertThat(uncategorized).isEmpty()
  }
}
