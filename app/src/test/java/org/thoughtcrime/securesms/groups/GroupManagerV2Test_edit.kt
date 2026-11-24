package org.thoughtcrime.securesms.groups

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.PNI
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.Hex
import org.signal.core.util.ThreadUtil
import org.signal.core.util.logging.Log
import org.signal.libsignal.protocol.logging.SignalProtocolLogger
import org.signal.libsignal.protocol.logging.SignalProtocolLoggerProvider
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.libsignal.zkgroup.groups.GroupSecretParams
import org.signal.remoteconfig.RemoteConfig
import org.signal.storageservice.storage.protos.groups.AccessControl
import org.signal.storageservice.storage.protos.groups.GroupChange
import org.signal.storageservice.storage.protos.groups.GroupChangeResponse
import org.signal.storageservice.storage.protos.groups.Member
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.thoughtcrime.securesms.TestZkGroupServer
import org.thoughtcrime.securesms.database.GroupStateTestData
import org.thoughtcrime.securesms.database.GroupTable
import org.thoughtcrime.securesms.database.RecipientDatabaseTestUtils
import org.thoughtcrime.securesms.database.model.databaseprotos.member
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.groups.v2.GroupCandidateHelper
import org.thoughtcrime.securesms.jobs.DeleteGroupDataAfterSendJob
import org.thoughtcrime.securesms.jobs.DeleteThreadMessagesJob
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.logging.CustomSignalProtocolLogger
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule
import org.thoughtcrime.securesms.testutil.SystemOutLogger
import org.whispersystems.signalservice.api.groupsv2.ClientZkOperations
import org.whispersystems.signalservice.api.groupsv2.GroupsV2Api
import org.whispersystems.signalservice.api.groupsv2.GroupsV2Operations
import org.whispersystems.signalservice.api.push.ServiceIds
import java.util.UUID

@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class GroupManagerV2Test_edit {
  companion object {
    val server: TestZkGroupServer = TestZkGroupServer()
    val masterKey: GroupMasterKey = GroupMasterKey(Hex.fromStringCondensed("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"))
    val groupSecretParams: GroupSecretParams = GroupSecretParams.deriveFromMasterKey(masterKey)
    val groupId: GroupId.V2 = GroupId.v2(masterKey)

    val selfAci: ACI = ACI.from(UUID.randomUUID())
    val selfPni: PNI = PNI.from(UUID.randomUUID())
    val serviceIds: ServiceIds = ServiceIds(selfAci, selfPni)
    val otherAci: ACI = ACI.from(UUID.randomUUID())
    val otherAci2: ACI = ACI.from(UUID.randomUUID())
  }

  @get:Rule
  val appDependencies = MockAppDependenciesRule()

  private lateinit var groupTable: GroupTable
  private lateinit var groupsV2API: GroupsV2Api
  private lateinit var groupsV2Operations: GroupsV2Operations
  private lateinit var groupsV2Authorization: GroupsV2Authorization
  private lateinit var groupCandidateHelper: GroupCandidateHelper
  private lateinit var sendGroupUpdateHelper: GroupManagerV2.SendGroupUpdateHelper
  private lateinit var groupOperations: GroupsV2Operations.GroupOperations

  private lateinit var manager: GroupManagerV2

  @Suppress("UsePropertyAccessSyntax")
  @Before
  fun setUp() {
    mockkObject(RemoteConfig)
    mockkStatic(RemoteConfig::class)
    mockkObject(SignalStore)
    mockkObject(Recipient)
    mockkStatic(Recipient::class)
    every { RemoteConfig.internalUser } returns false

    ThreadUtil.enforceAssertions = false
    Log.initialize(SystemOutLogger())
    SignalProtocolLoggerProvider.setProvider(CustomSignalProtocolLogger())
    SignalProtocolLoggerProvider.initializeLogging(SignalProtocolLogger.INFO)

    val clientZkOperations = ClientZkOperations(server.getServerPublicParams())

    groupTable = mockk()
    groupsV2API = mockk()
    groupsV2Operations = GroupsV2Operations(clientZkOperations, 1000)
    groupsV2Authorization = mockk(relaxed = true)
    groupCandidateHelper = mockk()
    sendGroupUpdateHelper = mockk()
    groupOperations = groupsV2Operations.forGroup(groupSecretParams)

    manager = GroupManagerV2(
      ApplicationProvider.getApplicationContext(),
      groupTable,
      groupsV2API,
      groupsV2Operations,
      groupsV2Authorization,
      serviceIds,
      groupCandidateHelper,
      sendGroupUpdateHelper
    )
  }

  @After
  fun tearDown() {
    unmockkAll()
  }

  private fun given(init: GroupStateTestData.() -> Unit) {
    val data = GroupStateTestData(masterKey, groupOperations)
    data.init()

    every { groupTable.getGroup(groupId) } returns data.groupRecord
    every { groupTable.requireGroup(groupId) } returns data.groupRecord.get()
    every { groupTable.update(any<GroupId.V2>(), any(), any(), anyNullable()) } returns Unit
    justRun { groupTable.deleteGroupDisplayData(any(), any(), any()) }
    every { Recipient.self() } returns RecipientDatabaseTestUtils.createRecipient(isSelf = true, recipientId = RecipientId.from(1L))
    every { sendGroupUpdateHelper.sendGroupUpdate(masterKey, any(), any(), any()) } returns GroupManagerV2.RecipientAndThread(Recipient.UNKNOWN, 1)
    every { groupsV2API.patchGroup(any(), any(), any()) } returns GroupChangeResponse(group_change = data.groupChange!!)
    every { Recipient.externalGroupExact(groupId) } returns RecipientDatabaseTestUtils.createRecipient(resolved = true)
  }

  private fun editGroup(perform: GroupManagerV2.GroupEditor.() -> Unit) {
    manager.edit(groupId).use { it.perform() }
  }

  private fun thenSentMutation(then: (GroupMutation) -> Unit) {
    val mutationArg = slot<GroupMutation>()
    verify { sendGroupUpdateHelper.sendGroupUpdate(masterKey, capture(mutationArg), any(), any()) }
    then(mutationArg.captured)
  }

  private fun thenPatched(then: (GroupChange.Actions) -> Unit) {
    val actionsArg = slot<GroupChange.Actions>()
    verify { groupsV2API.patchGroup(capture(actionsArg), any(), any()) }
    then(actionsArg.captured)
  }

  private fun then(then: (DecryptedGroup) -> Unit) {
    val decryptedGroupArg = slot<DecryptedGroup>()
    verify { groupTable.update(groupId, capture(decryptedGroupArg), any(), anyNullable()) }
    then(decryptedGroupArg.captured)
  }

  @Test
  fun `when you are the only admin, and then leave the group, server upgrades all other members to administrators and lets you leave`() {
    given {
      localState(
        revision = 5,
        members = listOf(
          member(selfAci, role = Member.Role.ADMINISTRATOR),
          member(otherAci)
        )
      )
      groupChange(6) {
        source(selfAci)
        deleteMember(selfAci)
        modifyRole(otherAci, Member.Role.ADMINISTRATOR)
      }
    }

    editGroup {
      leaveGroup(true)
    }

    then { patchedGroup ->
      assertThat(patchedGroup.revision, "Revision updated by one").isEqualTo(6)
      assertThat(patchedGroup.members.find { it.aciBytes == selfAci.toByteString() }, "Self is no longer in the group").isNull()
      assertThat(patchedGroup.members.find { it.aciBytes == otherAci.toByteString() }?.role, "Other is now an admin in the group").isEqualTo(Member.Role.ADMINISTRATOR)
    }
  }

  @Test
  fun `demoting an admin who has a label clears the label when label access is restricted to only admins`() {
    val otherRecipientId = RecipientId.from(200)
    val otherRecipient = RecipientDatabaseTestUtils.createRecipient(recipientId = otherRecipientId, serviceId = otherAci, resolved = true)

    every { Recipient.resolved(otherRecipientId) } returns otherRecipient

    given {
      localState(
        revision = 5,
        accessControl = AccessControl(memberLabel = AccessControl.AccessRequired.ADMINISTRATOR),
        members = listOf(
          member(selfAci, role = Member.Role.ADMINISTRATOR),
          member(otherAci, role = Member.Role.ADMINISTRATOR, labelString = "Team Lead")
        )
      )

      groupChange(6) {
        source(selfAci)
        modifyRole(otherAci, Member.Role.DEFAULT)
        clearMemberLabel(otherAci)
      }
    }

    editGroup {
      setMemberAdmin(otherRecipientId, false)
    }

    then { patchedGroup ->
      val other = patchedGroup.members.find { it.aciBytes == otherAci.toByteString() }!!
      assertThat(other.role, "Other is demoted to default").isEqualTo(Member.Role.DEFAULT)
      assertThat(other.labelString, "Label text is cleared").isEqualTo("")
      assertThat(other.labelEmoji, "Label emoji is cleared").isEqualTo("")
    }
  }

  @Test
  fun `demoting an admin who has a label does not clear the label when label access is open to all members`() {
    val otherRecipientId = RecipientId.from(201)
    val otherRecipient = RecipientDatabaseTestUtils.createRecipient(recipientId = otherRecipientId, serviceId = otherAci, resolved = true)

    every { Recipient.resolved(otherRecipientId) } returns otherRecipient

    given {
      localState(
        revision = 5,
        accessControl = AccessControl(memberLabel = AccessControl.AccessRequired.MEMBER),
        members = listOf(
          member(selfAci, role = Member.Role.ADMINISTRATOR),
          member(otherAci, role = Member.Role.ADMINISTRATOR, labelString = "Team Lead")
        )
      )

      groupChange(6) {
        source(selfAci)
        modifyRole(otherAci, Member.Role.DEFAULT)
      }
    }

    editGroup {
      setMemberAdmin(otherRecipientId, false)
    }

    then { patchedGroup ->
      val other = patchedGroup.members.find { it.aciBytes == otherAci.toByteString() }!!
      assertThat(other.role, "Other is demoted to default").isEqualTo(Member.Role.DEFAULT)
      assertThat(other.labelString, "Label text is preserved").isEqualTo("Team Lead")
    }
  }

  @Test
  fun `restricting label access to admins only clears non-admins that have labels set`() {
    given {
      localState(
        revision = 5,
        accessControl = AccessControl(memberLabel = AccessControl.AccessRequired.MEMBER),
        members = listOf(
          member(selfAci, role = Member.Role.ADMINISTRATOR),
          member(otherAci, role = Member.Role.DEFAULT, labelString = "Foo"),
          member(otherAci2, role = Member.Role.DEFAULT, labelString = "Bar")
        )
      )

      groupChange(6) {
        source(selfAci)
        changeMemberLabelAccess(AccessControl.AccessRequired.ADMINISTRATOR)
        clearMemberLabel(otherAci)
        clearMemberLabel(otherAci2)
      }
    }

    editGroup {
      updateMemberLabelRights(GroupAccessControl.ONLY_ADMINS)
    }

    then { patchedGroup ->
      val other = patchedGroup.members.find { it.aciBytes == otherAci.toByteString() }!!
      assertThat(other.labelString, "Other's label text is cleared").isEqualTo("")
      assertThat(other.labelEmoji, "Other's label emoji is cleared").isEqualTo("")

      val other2 = patchedGroup.members.find { it.aciBytes == otherAci2.toByteString() }!!
      assertThat(other2.labelString, "Other2's label text is cleared").isEqualTo("")
      assertThat(other2.labelEmoji, "Other2's label emoji is cleared").isEqualTo("")
    }
  }

  @Test
  fun `restricting label access to admins only does not modify labels of admins that have labels set`() {
    given {
      localState(
        revision = 5,
        accessControl = AccessControl(memberLabel = AccessControl.AccessRequired.MEMBER),
        members = listOf(
          member(selfAci, role = Member.Role.ADMINISTRATOR),
          member(otherAci, role = Member.Role.ADMINISTRATOR, labelString = "Foo"),
          member(otherAci2, role = Member.Role.ADMINISTRATOR, labelString = "Bar")
        )
      )

      groupChange(6) {
        source(selfAci)
        changeMemberLabelAccess(AccessControl.AccessRequired.ADMINISTRATOR)
      }
    }

    editGroup {
      updateMemberLabelRights(GroupAccessControl.ONLY_ADMINS)
    }

    then { patchedGroup ->
      val other = patchedGroup.members.find { it.aciBytes == otherAci.toByteString() }!!
      assertThat(other.labelString, "Other's label text is preserved").isEqualTo("Foo")

      val other2 = patchedGroup.members.find { it.aciBytes == otherAci2.toByteString() }!!
      assertThat(other2.labelString, "Other2's label text is preserved").isEqualTo("Bar")
    }
  }

  @Test
  fun `when admin terminates group, the group state is updated with terminated flag`() {
    given {
      localState(
        revision = 5,
        members = listOf(
          member(selfAci, role = Member.Role.ADMINISTRATOR),
          member(otherAci)
        )
      )
      groupChange(6) {
        source(selfAci)
        terminateGroup()
      }
    }

    editGroup {
      terminateGroup(false)
    }

    then { patchedGroup ->
      assertThat(patchedGroup.revision, "Revision updated by one").isEqualTo(6)
      assertThat(patchedGroup.terminated, "Group is terminated").isEqualTo(true)
    }
  }

  @Test
  fun `removing a member with delete data marks that member in the sent change`() {
    given {
      localState(
        revision = 5,
        members = listOf(
          member(selfAci, role = Member.Role.ADMINISTRATOR),
          member(otherAci)
        )
      )
      groupChange(6) {
        source(selfAci)
        deleteMember(otherAci)
      }
    }

    editGroup {
      ejectMember(otherAci, false, false, true, true)
    }

    thenSentMutation { mutation ->
      assertThat(mutation.groupChange!!.deleteMembersDeleteData).isEqualTo(listOf(otherAci.toByteString()))
      assertThat(mutation.groupChange!!.terminateGroupDeleteData).isFalse()
    }
  }

  @Test
  fun `removing a member without delete data leaves the sent change unmarked`() {
    given {
      localState(
        revision = 5,
        members = listOf(
          member(selfAci, role = Member.Role.ADMINISTRATOR),
          member(otherAci)
        )
      )
      groupChange(6) {
        source(selfAci)
        deleteMember(otherAci)
      }
    }

    editGroup {
      ejectMember(otherAci, false, false, true, false)
    }

    thenSentMutation { mutation ->
      assertThat(mutation.groupChange!!.deleteMembersDeleteData).isEmpty()
    }
  }

  @Test
  fun `terminating with delete data marks the sent change`() {
    given {
      localState(
        revision = 5,
        members = listOf(
          member(selfAci, role = Member.Role.ADMINISTRATOR),
          member(otherAci)
        )
      )
      groupChange(6) {
        source(selfAci)
        terminateGroup()
      }
    }

    editGroup {
      terminateGroup(true)
    }

    thenSentMutation { mutation ->
      assertThat(mutation.groupChange!!.terminateGroupDeleteData).isTrue()
      assertThat(mutation.groupChange!!.deleteMembersDeleteData).isEmpty()
    }
  }

  @Test
  fun `terminating with delete data asks the server to clear membership`() {
    givenTerminate()

    editGroup {
      terminateGroup(true)
    }

    thenPatched { actions ->
      assertThat(actions.terminate_group!!.clearMembership).isTrue()
    }
  }

  @Test
  fun `terminating without delete data does not ask the server to clear membership`() {
    givenTerminate()

    editGroup {
      terminateGroup(false)
    }

    thenPatched { actions ->
      assertThat(actions.terminate_group!!.clearMembership).isFalse()
    }
  }

  @Test
  fun `terminating with delete data deletes display data and messages now and send data after send`() {
    givenTerminate()

    editGroup {
      terminateGroup(true)
    }

    verify(exactly = 1) { groupTable.deleteGroupDisplayData(groupId, any(), any()) }
    verify(exactly = 1) { AppDependencies.jobManager.add(ofType<DeleteThreadMessagesJob>()) }
    verify(exactly = 1) { AppDependencies.jobManager.add(ofType<DeleteGroupDataAfterSendJob>()) }
  }

  @Test
  fun `terminating without delete data does not delete our own group data`() {
    givenTerminate()

    editGroup {
      terminateGroup(false)
    }

    verify(exactly = 0) { AppDependencies.jobManager.add(ofType<DeleteGroupDataAfterSendJob>()) }
  }

  @Test
  fun `removing a member with delete data does not delete our own group data`() {
    given {
      localState(
        revision = 5,
        members = listOf(
          member(selfAci, role = Member.Role.ADMINISTRATOR),
          member(otherAci)
        )
      )
      groupChange(6) {
        source(selfAci)
        deleteMember(otherAci)
      }
    }

    editGroup {
      ejectMember(otherAci, false, false, true, true)
    }

    verify(exactly = 0) { AppDependencies.jobManager.add(ofType<DeleteGroupDataAfterSendJob>()) }
  }

  @Test
  fun `delete data intent for a removal the server did not apply is dropped`() {
    given {
      localState(
        revision = 5,
        members = listOf(
          member(selfAci, role = Member.Role.ADMINISTRATOR),
          member(otherAci),
          member(otherAci2)
        )
      )
      groupChange(6) {
        source(selfAci)
        deleteMember(otherAci2)
      }
    }

    editGroup {
      ejectMember(otherAci, false, false, true, true)
    }

    thenSentMutation { mutation ->
      assertThat(mutation.groupChange!!.deleteMembersDeleteData).isEmpty()
    }
  }

  private fun givenTerminate() {
    given {
      localState(
        revision = 5,
        members = listOf(
          member(selfAci, role = Member.Role.ADMINISTRATOR),
          member(otherAci)
        )
      )
      groupChange(6) {
        source(selfAci)
        terminateGroup()
      }
    }
  }
}
