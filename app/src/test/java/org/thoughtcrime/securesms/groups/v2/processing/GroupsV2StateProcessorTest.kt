package org.thoughtcrime.securesms.groups.v2.processing

import android.annotation.SuppressLint
import android.app.Application
import android.net.Uri
import assertk.assertThat
import assertk.assertions.any
import assertk.assertions.contains
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isTrue
import assertk.fail
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.unmockkStatic
import io.mockk.verify
import io.mockk.verifyOrder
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
import org.signal.core.util.Hex.fromStringCondensed
import org.signal.core.util.groups.GroupNotAMemberException
import org.signal.core.util.logging.Log
import org.signal.libsignal.protocol.logging.SignalProtocolLoggerProvider
import org.signal.libsignal.zkgroup.VerificationFailedException
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.libsignal.zkgroup.groups.GroupSecretParams
import org.signal.network.NetworkResult
import org.signal.network.exceptions.NonSuccessfulResponseCodeException
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroupChange
import org.signal.storageservice.storage.protos.groups.local.DecryptedMember
import org.signal.storageservice.storage.protos.groups.local.DecryptedPendingMember
import org.signal.storageservice.storage.protos.groups.local.DecryptedString
import org.signal.storageservice.storage.protos.groups.local.DecryptedTimer
import org.thoughtcrime.securesms.database.GroupStateTestData
import org.thoughtcrime.securesms.database.GroupTable
import org.thoughtcrime.securesms.database.RecipientTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.ThreadTable
import org.thoughtcrime.securesms.database.groupRecord
import org.thoughtcrime.securesms.database.model.GroupRecord
import org.thoughtcrime.securesms.database.model.databaseprotos.DecryptedGroupV2Context
import org.thoughtcrime.securesms.database.model.databaseprotos.member
import org.thoughtcrime.securesms.database.model.databaseprotos.pendingMember
import org.thoughtcrime.securesms.database.model.databaseprotos.requestingMember
import org.thoughtcrime.securesms.database.setNewDescription
import org.thoughtcrime.securesms.database.setNewTitle
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.groups.GroupsV2Authorization
import org.thoughtcrime.securesms.groups.v2.ProfileKeySet
import org.thoughtcrime.securesms.groups.v2.processing.GroupsV2StateProcessor.ProfileAndMessageHelper
import org.thoughtcrime.securesms.jobmanager.JobManager
import org.thoughtcrime.securesms.jobs.ConversationShortcutUpdateJob
import org.thoughtcrime.securesms.jobs.DirectoryRefreshJob
import org.thoughtcrime.securesms.jobs.RequestGroupV2InfoJob
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.logging.CustomSignalProtocolLogger
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.storage.StorageSyncHelper
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule
import org.thoughtcrime.securesms.testutil.SystemOutLogger
import org.whispersystems.signalservice.api.groupsv2.DecryptedGroupResponse
import org.whispersystems.signalservice.api.groupsv2.DecryptedGroupUtil
import org.whispersystems.signalservice.api.groupsv2.GroupsV2Api
import org.whispersystems.signalservice.api.groupsv2.GroupsV2Operations
import org.whispersystems.signalservice.api.groupsv2.NotAbleToApplyGroupV2ChangeException
import org.whispersystems.signalservice.api.groupsv2.ReceivedGroupSendEndorsements
import org.whispersystems.signalservice.api.push.ServiceIds
import org.whispersystems.signalservice.internal.push.GroupContextV2
import org.whispersystems.signalservice.internal.push.exceptions.GroupNotFoundException
import org.whispersystems.signalservice.internal.push.exceptions.NotInGroupException
import java.io.IOException
import java.util.Optional
import java.util.UUID

@Suppress("UsePropertyAccessSyntax")
@SuppressLint("CheckResult")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class GroupsV2StateProcessorTest {

  companion object {
    private val masterKey = GroupMasterKey(fromStringCondensed("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"))
    private val secretParams = GroupSecretParams.deriveFromMasterKey(masterKey)
    private val groupId = GroupId.v2(masterKey)
    private val selfAci: ACI = ACI.from(UUID.randomUUID())
    private val serviceIds: ServiceIds = ServiceIds(selfAci, PNI.from(UUID.randomUUID()))
    private val otherAci: ACI = ACI.from(UUID.randomUUID())
    private val selfAndOthers: List<DecryptedMember> = listOf(member(selfAci), member(otherAci))
    private val others: List<DecryptedMember> = listOf(member(otherAci))
  }

  @get:Rule
  val appDependencies = MockAppDependenciesRule()

  private lateinit var groupTable: GroupTable
  private lateinit var recipientTable: RecipientTable
  private lateinit var threadTable: ThreadTable
  private lateinit var groupsV2API: GroupsV2Api
  private lateinit var groupsV2Authorization: GroupsV2Authorization
  private lateinit var groupsV2Operations: GroupsV2Operations
  private lateinit var profileAndMessageHelper: ProfileAndMessageHelper
  private lateinit var jobManager: JobManager

  private lateinit var processor: GroupsV2StateProcessor

  @Before
  fun setUp() {
    mockkObject(SignalStore)
    every { SignalStore.internal.gv2IgnoreP2PChanges } returns false

    Log.initialize(SystemOutLogger())
    SignalProtocolLoggerProvider.setProvider(CustomSignalProtocolLogger())

    groupTable = mockk()
    recipientTable = mockk()
    threadTable = mockk()
    groupsV2API = mockk()
    groupsV2Operations = mockk()
    groupsV2Authorization = mockk()
    profileAndMessageHelper = spyk(ProfileAndMessageHelper(serviceIds.aci, masterKey, groupId))
    jobManager = mockk()

    mockkStatic(AppDependencies::class)
    every { AppDependencies.jobManager } returns jobManager
    every { AppDependencies.signalServiceAccountManager.getGroupsV2Api() } returns groupsV2API
    every { AppDependencies.groupsV2Authorization } returns groupsV2Authorization
    every { AppDependencies.groupsV2Operations } returns groupsV2Operations

    mockkObject(SignalDatabase)
    every { SignalDatabase.groups } returns groupTable
    every { SignalDatabase.recipients } returns recipientTable
    every { SignalDatabase.threads } returns threadTable

    mockkObject(ProfileAndMessageHelper)
    every { ProfileAndMessageHelper.create(any(), any(), any()) } returns profileAndMessageHelper

    every { recipientTable.isProfileSharing(groupId) } answers { false }

    every { groupsV2Operations.forGroup(secretParams) } answers { callOriginal() }

    processor = GroupsV2StateProcessor.forGroup(serviceIds, masterKey, secretParams)
  }

  @After
  fun tearDown() {
    unmockkAll()
  }

  private fun given(init: GroupStateTestData.() -> Unit) {
    val data = givenData(init)

    every { groupTable.getGroup(any<GroupId.V2>()) } returns data.groupRecord
    every { groupTable.isUnknownGroup(any<GroupId>()) } returns !data.groupRecord.isPresent
    every { groupTable.isUnknownGroup(any<Optional<GroupRecord>>()) } returns !data.groupRecord.isPresent
    every { groupTable.isActive(groupId) } returns data.groupRecord.map { it.isActive }.orElse(false)

    every { groupsV2Authorization.getAuthorizationForToday(serviceIds, secretParams) } returns null

    if (data.expectTableUpdate) {
      justRun { groupTable.update(any<GroupMasterKey>(), any<DecryptedGroup>(), anyNullable<ReceivedGroupSendEndorsements>(), anyNullable<RecipientId>()) }
    }

    if (data.expectTableCreate) {
      every { groupTable.create(any<GroupMasterKey>(), any<DecryptedGroup>(), any<ReceivedGroupSendEndorsements>()) } returns groupId
    }

    if (data.expectTableUpdate || data.expectTableCreate) {
      justRun { profileAndMessageHelper.storeMessage(any(), any(), any()) }
      justRun { profileAndMessageHelper.persistLearnedProfileKeys(any<ProfileKeySet>()) }
      justRun { profileAndMessageHelper.stopAllTypingForGroup() }
    }

    data.serverState?.let { serverState ->
      every { groupsV2API.getGroup(any(), any()) } returns DecryptedGroupResponse(serverState, null)
    }

    data.changeSet?.let { changeSet ->
      every { groupsV2API.getGroupHistoryPage(any(), data.requestedRevision, any(), data.includeFirst, 0) } returns changeSet.toApiResponse()
    }

    every { groupsV2API.getGroupAsResult(any(), any()) } answers { callOriginal() }

    data.joinedAtRevision?.let { joinedAt ->
      every { groupsV2API.getGroupJoinedAt(any()) } returns NetworkResult.Success(joinedAt)
    }
  }

  private fun givenExistingRecordOnCreate() {
    every { groupTable.create(any<GroupMasterKey>(), any<DecryptedGroup>(), anyNullable<ReceivedGroupSendEndorsements>(), anyNullable<ByteArray>()) } returns null
    justRun { groupTable.update(any<GroupMasterKey>(), any<DecryptedGroup>(), anyNullable<ReceivedGroupSendEndorsements>(), anyNullable<RecipientId>(), any<Boolean>()) }
    every { profileAndMessageHelper.insertUpdateMessages(any(), anyNullable(), any(), anyNullable(), anyNullable()) } returns 0L
  }

  private fun givenData(init: GroupStateTestData.() -> Unit): GroupStateTestData {
    val data = GroupStateTestData(masterKey)
    data.init()
    return data
  }

  @Test
  fun `when local revision matches server revision, then request logs from the next revision and return consistent or ahead`() {
    given {
      localState(
        revision = 5,
        members = selfAndOthers
      )
      changeSet {
      }
      apiCallParameters(requestedRevision = 6, includeFirst = false)
      joinedAtRevision = 0
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local and server match revisions")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_CONSISTENT_OR_AHEAD)

    verify { groupsV2API.getGroupHistoryPage(any(), 6, any(), false, 0) }
  }

  @Test
  fun `when local revision matches requested revision, then return consistent or ahead`() {
    given {
      localState(
        revision = 5,
        members = selfAndOthers
      )
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = 5,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local and server match revisions")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_CONSISTENT_OR_AHEAD)
  }

  @Test
  fun `when local revision is one less than latest server version, then update from server with group change only`() {
    given {
      localState(
        revision = 5,
        title = "Fdsa",
        members = selfAndOthers
      )
      changeSet {
        changeLog(6) {
          change {
            setNewTitle("Asdf")
          }
        }
      }
      apiCallParameters(requestedRevision = 6, includeFirst = false)
      joinedAtRevision = 0
      expectTableUpdate = true
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.title, "title changed to match server").isEqualTo("Asdf")
      }

    verify { groupTable.update(masterKey, result.latestServer!!, null) }
  }

  @Test
  fun `when local revision is two less than server revision, then update from server with full group state and change`() {
    given {
      localState(
        revision = 5,
        title = "Fdsa",
        members = selfAndOthers
      )
      changeSet {
        changeLog(6) {
          fullSnapshot(extendGroup = localState, title = "Asdf")
          change {
            setNewTitle("Asdf")
          }
        }
        changeLog(7) {
          change {
            setNewTitle("Asdf!")
          }
        }
      }
      apiCallParameters(requestedRevision = 6, includeFirst = false)
      joinedAtRevision = 0
      expectTableUpdate = true
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.revision, "revision matches server").isEqualTo(7)
        assertThat(it.title, "title changed on server to final result").isEqualTo("Asdf!")
      }

    verify { groupTable.update(masterKey, result.latestServer!!, null) }
  }

  @Test
  fun `when change log returns a group state more than one higher than our local state, then still update to server state`() {
    given {
      localState(
        revision = 100,
        title = "To infinity",
        members = selfAndOthers
      )
      serverState(
        revision = 111,
        title = "And beyond",
        description = "Description"
      )
      changeSet {
        changeLog(110) {
          fullSnapshot(
            extendGroup = localState,
            title = "And beyond"
          )
        }
        changeLog(111) {
          change {
            setNewDescription("Description")
          }
        }
      }
      apiCallParameters(requestedRevision = 101, includeFirst = false)
      joinedAtRevision = 0
      expectTableUpdate = true
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.revision, "revision matches server").isEqualTo(111)
        assertThat(it.title, "title changed on server to final result").isEqualTo("And beyond")
        assertThat(it.description, "Description updated in change after full snapshot").isEqualTo("Description")
      }

    verify { groupTable.update(masterKey, result.latestServer!!, null) }
  }

  @Test
  fun `when receiving peer change for next revision, then apply change without server call`() {
    given {
      localState(
        revision = 5,
        disappearingMessageTimer = DecryptedTimer(1000)
      )
      expectTableUpdate = true
    }

    val signedChange = DecryptedGroupChange(
      revision = 6,
      newTimer = DecryptedTimer(duration = 5000)
    )

    val result = processor.updateLocalGroupToRevision(
      targetRevision = 6,
      timestamp = 0,
      signedGroupChange = signedChange,
      triggeringMessage = TriggeringMessage(serverGuid = UUID.randomUUID().toString(), receivedTime = null, sentBySelf = false)
    )

    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.revision, "revision matches peer change").isEqualTo(6)
        assertThat(it.disappearingMessagesTimer)
          .isNotNull()
          .transform { timer ->
            assertThat(timer.duration, "timer changed by peer change").isEqualTo(5000)
          }
      }

    verify { groupTable.update(masterKey, result.latestServer!!, null) }
  }

  @Test
  fun applyP2PPromotePendingPni() {
    given {
      localState(
        revision = 5,
        members = others,
        pendingMembers = listOf(pendingMember(serviceIds.pni))
      )
      expectTableUpdate = true
    }

    val signedChange = DecryptedGroupChange(
      revision = 6,
      promotePendingPniAciMembers = listOf(member(selfAci).copy(pniBytes = serviceIds.pni.toByteString()))
    )

    justRun { jobManager.add(any()) }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = 6,
      timestamp = 0,
      signedGroupChange = signedChange,
      triggeringMessage = TriggeringMessage(serverGuid = UUID.randomUUID().toString(), receivedTime = null, sentBySelf = false)
    )

    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.revision, "revision matches peer change").isEqualTo(6)
        val memberBytes = it.members.map { member -> member.aciBytes }
        assertThat(memberBytes, "member promoted by peer change").contains(selfAci.toByteString())
      }

    verify { jobManager.add(ofType(DirectoryRefreshJob::class)) }
    verify { groupTable.update(masterKey, result.latestServer!!, null) }
  }

  @Test
  fun updateFromServerIfUnableToApplyP2PChange() {
    given {
      localState(
        revision = 1,
        members = selfAndOthers
      )
      serverState(
        revision = 2,
        title = "Breaking Signal for Science",
        members = selfAndOthers
      )
      changeSet {
        changeLog(2) {
          fullSnapshot(serverState)
        }
      }
      apiCallParameters(2, false)
      joinedAtRevision = 0
      expectTableUpdate = true
    }

    mockkStatic(DecryptedGroupUtil::class)
    every { DecryptedGroupUtil.apply(any(), any()) } throws NotAbleToApplyGroupV2ChangeException()

    val signedChange = DecryptedGroupChange(
      revision = 2,
      newTitle = DecryptedString("Breaking Signal for Science")
    )

    val result = processor.updateLocalGroupToRevision(
      targetRevision = 2,
      timestamp = 0,
      signedGroupChange = signedChange,
      triggeringMessage = TriggeringMessage(serverGuid = UUID.randomUUID().toString(), receivedTime = null, sentBySelf = false)
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.revision, "revision matches server").isEqualTo(2)
      }

    verify { groupsV2API.getGroupHistoryPage(secretParams, 2, any(), false, 0) }

    unmockkStatic(DecryptedGroupUtil::class)
  }

  @Test(expected = GroupNotAMemberException::class)
  fun skipP2PChangeForGroupNotIn() {
    given {
      localState(
        revision = 1,
        members = others,
        active = false
      )
    }

    every { groupsV2API.getGroupJoinedAt(any()) } returns NetworkResult.StatusCodeError(NotInGroupException())
    every { groupsV2API.getGroupAsResult(any(), any()) } returns NetworkResult.StatusCodeError(NotInGroupException())
    mockkStatic(Recipient::class)
    every { Recipient.externalGroupExact(groupId) } returns Recipient()
    every { threadTable.getThreadIdFor(any()) } returns null

    val signedChange = DecryptedGroupChange(
      revision = 2,
      newTitle = DecryptedString("Breaking Signal for Science"),
      newDescription = DecryptedString("We break stuff, because we must.")
    )

    processor.updateLocalGroupToRevision(
      targetRevision = 2,
      timestamp = 0,
      signedGroupChange = signedChange,
      triggeringMessage = TriggeringMessage(serverGuid = UUID.randomUUID().toString(), receivedTime = null, sentBySelf = false)
    )
  }

  @Test
  fun applyP2PChangeForGroupWeThinkAreIn() {
    given {
      localState(
        revision = 1,
        members = others,
        active = false
      )
      expectTableUpdate = true
    }

    every { groupsV2API.getGroupJoinedAt(any()) } returns NetworkResult.StatusCodeError(NotInGroupException())
    every { groupsV2API.getGroupAsResult(any(), any()) } returns NetworkResult.StatusCodeError(NotInGroupException())
    justRun { jobManager.add(any()) }

    val signedChange = DecryptedGroupChange(
      revision = 3,
      newMembers = listOf(member(selfAci))
    )

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0,
      signedGroupChange = signedChange,
      triggeringMessage = TriggeringMessage(serverGuid = UUID.randomUUID().toString(), receivedTime = null, sentBySelf = false)
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.revision, "revision matches server").isEqualTo(3)
        assertThat(it.needsServerSnapshot, "forced state needs server snapshot").isTrue()
        assertThat(it.isPlaceholderGroup, "forced state is not a placeholder").isFalse()
      }

    verify { groupTable.update(masterKey, result.latestServer!!, null) }
    verify { jobManager.add(ofType(RequestGroupV2InfoJob::class)) }
  }

  @Test
  fun `when freshly added to a group, with no group changes after being added, then update from server at the revision we were added`() {
    given {
      changeSet {
        changeLog(2) {
          fullSnapshot(
            title = "Breaking Signal for Science",
            description = "We break stuff, because we must.",
            members = listOf(member(otherAci), member(selfAci, joinedAt = 2))
          )
        }
      }
      apiCallParameters(2, true)
      joinedAtRevision = 2
      expectTableCreate = true
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = 2,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.revision, "revision matches server").isEqualTo(2)
      }

    verify { groupTable.create(masterKey, result.latestServer!!, null) }
    verify { groupsV2API.getGroupJoinedAt(any()) }
  }

  @Test
  fun `when local state is a join-via-link placeholder containing only self, then fetch full first state including other members`() {
    given {
      localState(
        revision = 1,
        members = listOf(member(selfAci)),
        isPlaceholderGroup = true
      )
      changeSet {
        changeLog(2) {
          fullSnapshot(
            title = "Breaking Signal for Science",
            members = listOf(member(otherAci), member(selfAci, joinedAt = 2))
          )
        }
      }
      apiCallParameters(requestedRevision = 2, includeFirst = true)
      joinedAtRevision = 2
      expectTableUpdate = true
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform { it.members }
      .contains(member(otherAci))
    assertThat(result.latestServer!!.isPlaceholderGroup, "placeholder replaced by server state").isFalse()

    verify { groupTable.update(masterKey, result.latestServer!!, null) }
  }

  @Test
  fun `when a join-via-link placeholder is replaced by the full server state, then the next update pages from the following revision`() {
    given {
      localState(
        revision = 1,
        members = listOf(member(selfAci)),
        isPlaceholderGroup = true
      )
      changeSet {
        changeLog(2) {
          fullSnapshot(
            title = "Breaking Signal for Science",
            members = listOf(member(otherAci), member(selfAci, joinedAt = 2))
          )
        }
      }
      apiCallParameters(requestedRevision = 2, includeFirst = true)
      joinedAtRevision = 2
      expectTableUpdate = true
    }

    val firstResult = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    val savedState = firstResult.latestServer!!

    given {
      localState = savedState
      groupRecord = groupRecord(masterKey, savedState)
      changeSet {
        changeLog(3) {
          change {
            setNewTitle("Science for Breaking Signal")
          }
        }
      }
      apiCallParameters(requestedRevision = 3, includeFirst = false)
      expectTableUpdate = true
    }

    val secondResult = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(secondResult.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(secondResult.latestServer?.title).isEqualTo("Science for Breaking Signal")

    verifyOrder {
      groupsV2API.getGroupHistoryPage(secretParams, 2, any(), true, 0)
      groupsV2API.getGroupHistoryPage(secretParams, 3, any(), false, 0)
    }
    verify(exactly = 1) { groupsV2API.getGroupJoinedAt(any()) }
  }

  @Test
  fun `when freshly added to a group, with additional group changes after being added, then only update from server at the revision we were added, and then schedule pulling additional changes later`() {
    given {
      changeSet {
        changeLog(2) {
          fullSnapshot(
            title = "Baking Signal for Science",
            description = "We break stuff, because we must.",
            members = listOf(member(otherAci), member(selfAci, joinedAt = 2))
          )
        }
        changeLog(3) {
          change {
            setNewTitle("Breaking Signal for Science")
          }
        }
      }
      apiCallParameters(2, true)
      joinedAtRevision = 2
      expectTableCreate = true
    }

    every { groupTable.isUnknownGroup(any<GroupId>()) } returns true
    justRun { jobManager.add(any()) }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = 2,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to revision added")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .given {
        assertThat(it.revision, "revision matches peer revision added").isEqualTo(2)
        assertThat(it.title, "title matches that as it was in revision added").isEqualTo("Baking Signal for Science")
      }

    verify { jobManager.add(ofType(RequestGroupV2InfoJob::class)) }
    verify { groupTable.create(masterKey, result.latestServer!!, null) }
  }

  @Test
  fun `when learning of a group via storage service, then update from server to latest revision`() {
    given {
      localState(
        revision = GroupsV2StateProcessor.RESTORE_PLACEHOLDER_REVISION
      )
      serverState(
        revision = 10,
        title = "Stargate Fan Club",
        description = "Indeed.",
        members = selfAndOthers
      )
      expectTableUpdate = true
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.revision, "revision matches latest server").isEqualTo(10)
      }

    verify { groupTable.update(masterKey, result.latestServer!!, null) }
  }

  @Test
  fun `when request to join group is approved, with no group changes after approved, then update from server to revision we were added`() {
    given {
      localState(
        revision = 0,
        title = "Beam me up",
        requestingMembers = listOf(requestingMember(selfAci)),
        isPlaceholderGroup = true
      )

      changeSet {
        changeLog(3) {
          fullSnapshot(
            title = "Beam me up",
            members = listOf(member(otherAci), member(selfAci, joinedAt = 3))
          )
          change {
            newMembers += member(selfAci, joinedAt = 3)
          }
        }
      }
      apiCallParameters(requestedRevision = 3, includeFirst = true)
      joinedAtRevision = 3
      expectTableUpdate = true
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = 3,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.revision, "revision matches server").isEqualTo(3)
      }

    verify { groupTable.update(masterKey, result.latestServer!!, null) }
  }

  @Test
  fun `when request to join group is approved, with group changes occurring after approved, then update from server to revision we were added, and then schedule pulling additional changes later`() {
    given {
      localState(
        revision = 0,
        title = "Beam me up",
        requestingMembers = listOf(requestingMember(selfAci)),
        isPlaceholderGroup = true
      )
      changeSet {
        changeLog(3) {
          fullSnapshot(
            title = "Beam me up",
            members = listOf(member(otherAci), member(selfAci, joinedAt = 3))
          )
          change {
            newMembers += member(selfAci, joinedAt = 3)
          }
        }
        changeLog(4) {
          change {
            setNewTitle("May the force be with you")
          }
        }
        changeLog(5) {
          change {
            setNewTitle("Beam me up!")
          }
        }
      }
      apiCallParameters(requestedRevision = 3, includeFirst = true)
      joinedAtRevision = 3
      expectTableUpdate = true
    }

    justRun { jobManager.add(any()) }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = 3,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.revision, "revision matches revision approved at").isEqualTo(3)
        assertThat(it.title, "title matches revision approved at").isEqualTo("Beam me up")
      }

    verify { jobManager.add(ofType(RequestGroupV2InfoJob::class)) }
    verify { groupTable.update(masterKey, result.latestServer!!, null) }
  }

  @Test
  fun `when local state for same revision does not match server, then successfully update from server to latest revision`() {
    val randomMembers = listOf(member(UUID.randomUUID()), member(UUID.randomUUID()))

    given {
      localState(
        revision = 100,
        title = "Title",
        members = others
      )
      changeSet {
        changeLog(100) {
          fullSnapshot(
            extendGroup = localState,
            members = selfAndOthers + randomMembers[0] + randomMembers[1]
          )
          change {
            newMembers += member(selfAci, joinedAt = 100)
          }
        }
        changeLog(101) {
          change {
            deleteMembers += randomMembers[1].aciBytes
            modifiedProfileKeys += randomMembers[0]
          }
        }
      }
      apiCallParameters(100, true)
      joinedAtRevision = 100
      expectTableUpdate = true
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.revision, "revision matches latest revision on server").isEqualTo(101)
      }

    verify { groupTable.update(masterKey, result.latestServer!!, null) }
  }

  /**
   * If for some reason we missed a member being added in our local state, and then we preform a multi-revision update,
   * we should now know about the member and add update messages to the chat.
   */
  @Test
  fun missedMemberAddResolvesWithMultipleRevisionUpdate() {
    val secondOther = member(ACI.from(UUID.randomUUID()))

    given {
      localState(
        revision = 8,
        title = "Whatever",
        members = selfAndOthers
      )
      changeSet {
        changeLog(9) {
          change {
            setNewTitle("Mid-Change")
          }
          fullSnapshot(
            title = "Mid-Change",
            members = selfAndOthers + secondOther
          )
        }
        changeLog(10) {
          change {
            setNewTitle("Changed")
          }
        }
      }
      apiCallParameters(requestedRevision = 9, includeFirst = false)
      joinedAtRevision = 0
      expectTableUpdate = true
    }

    val updateMessageContextArgs = mutableListOf<DecryptedGroupV2Context>()
    every { profileAndMessageHelper.storeMessage(capture(updateMessageContextArgs), any(), any()) } returns Unit

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.members, "members contains second other").contains(secondOther)
      }

    val newMembers = updateMessageContextArgs.mapNotNull { it.change?.newMembers }
    assertThat(newMembers, "group update messages contains new member add")
      .any { it.contains(secondOther) }

    verify { groupTable.update(masterKey, result.latestServer!!, null) }
  }

  /**
   * If for some reason we missed a member being added in our local state, and then we preform a forced sanity update,
   * we should now know about the member and any other changes, and add update messages to the chat.
   */
  @Test
  fun missedMemberAddResolvesWithForcedUpdate() {
    val secondOther = member(ACI.from(UUID.randomUUID()))

    given {
      localState(
        revision = 10,
        title = "Title",
        members = selfAndOthers
      )
      serverState(
        revision = 10,
        title = "Changed",
        members = selfAndOthers + secondOther
      )
      expectTableUpdate = true
    }

    val updateMessageContextArgs = mutableListOf<DecryptedGroupV2Context>()
    every { profileAndMessageHelper.insertUpdateMessages(any(), any(), any(), any()) } answers { callOriginal() }
    every { profileAndMessageHelper.storeMessage(capture(updateMessageContextArgs), any(), any()) } returns Unit

    val result = processor.forceSanityUpdateFromServer(0)
    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.members, "members contains second other").contains(secondOther)
        assertThat(it.title, "title should be updated").isEqualTo("Changed")
      }

    val newMembers = updateMessageContextArgs.mapNotNull { it.change?.newMembers }
    assertThat(newMembers, "group update messages contains new member add").any { it.contains(secondOther) }

    val newTitles = updateMessageContextArgs.mapNotNull { it.change?.newTitle?.value_ }
    assertThat(newTitles, "group update messages contains title change").contains("Changed")

    verify { groupTable.update(masterKey, result.latestServer!!, null) }
  }

  /**
   * If we preform a forced sanity update, with no differences between local and server, then it should be no-op.
   */
  @Test
  fun noDifferencesNoOpsWithForcedUpdate() {
    given {
      localState(
        revision = 10,
        title = "Title",
        members = selfAndOthers
      )
      serverState(
        revision = 10,
        title = "Title",
        members = selfAndOthers
      )
    }

    val result = processor.forceSanityUpdateFromServer(0)
    assertThat(result.updateStatus, "local should be unchanged")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_CONSISTENT_OR_AHEAD)
  }

  /** No local group state fails gracefully during force update */
  @Test
  fun missingLocalGroupStateForForcedUpdate() {
    given { }

    val result = processor.forceSanityUpdateFromServer(0)
    assertThat(result.updateStatus, "local should be unchanged")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_CONSISTENT_OR_AHEAD)
  }

  @Test(expected = GroupNotAMemberException::class)
  fun serverNotInGroupFailsForForcedUpdate() {
    given {
      localState(
        revision = 5,
        members = selfAndOthers
      )
    }

    every { groupsV2API.getGroup(any(), any()) } throws NotInGroupException()

    processor.forceSanityUpdateFromServer(0)
  }

  @Test(expected = IOException::class)
  fun serverVerificationFailedFailsForForcedUpdate() {
    given {
      localState(
        revision = 5,
        members = selfAndOthers
      )
    }

    every { groupsV2API.getGroup(any(), any()) } throws VerificationFailedException()

    processor.forceSanityUpdateFromServer(0)
  }

  @Test
  fun restoreFromPlaceholderForcedUpdate() {
    given {
      localState(
        revision = GroupsV2StateProcessor.RESTORE_PLACEHOLDER_REVISION
      )
      serverState(
        revision = 10,
        members = selfAndOthers,
        title = "Asdf!"
      )
      expectTableUpdate = true
    }

    val result = processor.forceSanityUpdateFromServer(0)

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.revision, "revision matches server").isEqualTo(10)
        assertThat(it.title, "title changed on server to final result").isEqualTo("Asdf!")
      }

    verify { groupTable.update(masterKey, result.latestServer!!, null) }
  }

  /**
   * If we think a group is not active locally, but the server returns state for us indicating it thinks we are active,
   * apply the state regardless of revision.
   */
  @Test
  fun localInactiveButActiveOnServer() {
    given {
      localState(
        active = false,
        revision = 5,
        members = selfAndOthers
      )
      changeSet {
      }
      apiCallParameters(requestedRevision = 6, includeFirst = false)
      joinedAtRevision = 0
      expectTableUpdate = true
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(result.updateStatus, "inactive local is still updated with same revision").isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
  }

  /**
   * If we think a group is not active locally, but the server returns state for us indicating it thinks we are active,
   * apply the state regardless of revision.
   */
  @Test
  fun forceUpdateLocalInactiveButActiveOnServer() {
    given {
      localState(
        active = false,
        revision = 5,
        members = selfAndOthers
      )
      serverState(
        revision = 5,
        members = selfAndOthers
      )
      apiCallParameters(requestedRevision = 6, includeFirst = false)
      joinedAtRevision = 0
      expectTableUpdate = true
    }

    val result = processor.forceSanityUpdateFromServer(
      timestamp = 0
    )

    assertThat(result.updateStatus, "inactive local is still updated given same revision from server").isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
  }

  @Test
  fun `when P2P change terminates group with known editor, then update is called with terminator recipient id`() {
    val adminAci: ACI = ACI.from(UUID.randomUUID())
    val adminRecipientId = RecipientId.from(200)

    given {
      localState(
        revision = 5,
        members = selfAndOthers
      )
      expectTableUpdate = true
    }

    every { recipientTable.getAndPossiblyMerge(adminAci, null) } returns adminRecipientId
    justRun { jobManager.add(any()) }

    val signedChange = DecryptedGroupChange(
      revision = 6,
      editorServiceIdBytes = adminAci.toByteString(),
      terminateGroup = true
    )

    val result = processor.updateLocalGroupToRevision(
      targetRevision = 6,
      timestamp = 0,
      signedGroupChange = signedChange,
      triggeringMessage = TriggeringMessage(serverGuid = UUID.randomUUID().toString(), receivedTime = null, sentBySelf = false)
    )

    assertThat(result.updateStatus).isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.terminated, "group should be terminated").isEqualTo(true)
      }

    verify { groupTable.update(masterKey, match { it.terminated }, null, adminRecipientId) }
    verify { jobManager.add(ofType(ConversationShortcutUpdateJob::class)) }
  }

  private fun givenTerminateWithDeleteData(): DecryptedGroupChange {
    given {
      localState(
        revision = 5,
        members = selfAndOthers
      )
      expectTableUpdate = true
    }

    every { recipientTable.getAndPossiblyMerge(otherAci, null) } returns RecipientId.from(200)
    justRun { jobManager.add(any()) }
    justRun { groupTable.deleteGroupData(groupId) }

    return DecryptedGroupChange(
      revision = 6,
      editorServiceIdBytes = otherAci.toByteString(),
      terminateGroup = true
    )
  }

  @Test
  fun `when P2P change terminates group with delete data from the editor, then group data is deleted`() {
    val signedChange = givenTerminateWithDeleteData()

    processor.updateLocalGroupToRevision(
      targetRevision = 6,
      timestamp = 0,
      signedGroupChange = signedChange,
      triggeringMessage = TriggeringMessage(serverGuid = null, receivedTime = null, sentBySelf = false, sender = otherAci, deleteData = GroupContextV2.DeleteData(terminate = true))
    )

    verify { groupTable.update(masterKey, match { it.terminated }, null, any()) }
    verify { groupTable.deleteGroupData(groupId) }
  }

  @Test
  fun `when P2P change terminates group with delete data from a sender that is not the editor, then group data is kept`() {
    val signedChange = givenTerminateWithDeleteData()

    processor.updateLocalGroupToRevision(
      targetRevision = 6,
      timestamp = 0,
      signedGroupChange = signedChange,
      triggeringMessage = TriggeringMessage(serverGuid = null, receivedTime = null, sentBySelf = false, sender = ACI.from(UUID.randomUUID()), deleteData = GroupContextV2.DeleteData(terminate = true))
    )

    verify { groupTable.update(masterKey, match { it.terminated }, null, any()) }
    verify(exactly = 0) { groupTable.deleteGroupData(any()) }
  }

  @Test
  fun `when P2P change terminates group without delete data, then group data is kept`() {
    val signedChange = givenTerminateWithDeleteData()

    processor.updateLocalGroupToRevision(
      targetRevision = 6,
      timestamp = 0,
      signedGroupChange = signedChange,
      triggeringMessage = TriggeringMessage(serverGuid = null, receivedTime = null, sentBySelf = false, sender = otherAci)
    )

    verify(exactly = 0) { groupTable.deleteGroupData(any()) }
  }

  @Test
  fun `when P2P change removes self with delete data, then group data is deleted`() {
    given {
      localState(
        revision = 5,
        members = selfAndOthers,
        active = true
      )
      expectTableUpdate = true
    }

    justRun { groupTable.deleteGroupData(groupId) }

    val signedChange = DecryptedGroupChange(
      revision = 6,
      editorServiceIdBytes = otherAci.toByteString(),
      deleteMembers = listOf(selfAci.toByteString())
    )

    processor.updateLocalGroupToRevision(
      targetRevision = 6,
      timestamp = 0,
      signedGroupChange = signedChange,
      triggeringMessage = TriggeringMessage(serverGuid = null, receivedTime = null, sentBySelf = false, sender = otherAci, deleteData = GroupContextV2.DeleteData(memberAcis = listOf(selfAci.toByteString())))
    )

    verify { groupTable.update(masterKey, match { state -> state.members.none { it.aciBytes == selfAci.toByteString() } }, null) }
    verify { groupTable.deleteGroupData(groupId) }
  }

  @Test
  fun `when P2P change removes another member with delete data, then group data is kept`() {
    val removedAci = ACI.from(UUID.randomUUID())

    given {
      localState(
        revision = 5,
        members = selfAndOthers + member(removedAci),
        active = true
      )
      expectTableUpdate = true
    }

    val signedChange = DecryptedGroupChange(
      revision = 6,
      editorServiceIdBytes = otherAci.toByteString(),
      deleteMembers = listOf(removedAci.toByteString())
    )

    processor.updateLocalGroupToRevision(
      targetRevision = 6,
      timestamp = 0,
      signedGroupChange = signedChange,
      triggeringMessage = TriggeringMessage(serverGuid = null, receivedTime = null, sentBySelf = false, sender = otherAci, deleteData = GroupContextV2.DeleteData(memberAcis = listOf(removedAci.toByteString())))
    )

    verify { groupTable.update(masterKey, any<DecryptedGroup>(), null) }
    verify(exactly = 0) { groupTable.deleteGroupData(any()) }
  }

  @Test
  fun `when P2P change that removes self with delete data is force applied after server not a member, then group data is deleted`() {
    given {
      localState(
        revision = 1,
        members = selfAndOthers,
        active = true
      )
      expectTableUpdate = true
    }

    every { groupsV2API.getGroupHistoryPage(any(), 2, any(), false, 0) } throws NotInGroupException()
    every { groupsV2API.getGroupJoinedAt(any()) } returns NetworkResult.StatusCodeError(NotInGroupException())
    every { groupsV2API.getGroupAsResult(any(), any()) } returns NetworkResult.StatusCodeError(NotInGroupException())
    justRun { groupTable.deleteGroupData(groupId) }

    val signedChange = DecryptedGroupChange(
      revision = 3,
      editorServiceIdBytes = otherAci.toByteString(),
      deleteMembers = listOf(selfAci.toByteString())
    )

    val result = processor.updateLocalGroupToRevision(
      targetRevision = 3,
      timestamp = 0,
      signedGroupChange = signedChange,
      triggeringMessage = TriggeringMessage(serverGuid = null, receivedTime = null, sentBySelf = false, sender = otherAci, deleteData = GroupContextV2.DeleteData(memberAcis = listOf(selfAci.toByteString())))
    )

    assertThat(result.updateStatus).isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    verify { groupTable.deleteGroupData(groupId) }
  }

  @Test
  fun `when P2P change terminates group without editor, then setTerminatedBy is not called`() {
    given {
      localState(
        revision = 5,
        members = selfAndOthers
      )
      expectTableUpdate = true
    }

    justRun { jobManager.add(any()) }

    val signedChange = DecryptedGroupChange(
      revision = 6,
      terminateGroup = true
    )

    val result = processor.updateLocalGroupToRevision(
      targetRevision = 6,
      timestamp = 0,
      signedGroupChange = signedChange,
      triggeringMessage = TriggeringMessage(serverGuid = UUID.randomUUID().toString(), receivedTime = null, sentBySelf = false)
    )

    assertThat(result.updateStatus).isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.terminated, "group should be terminated").isEqualTo(true)
      }

    verify(exactly = 0) { groupTable.setTerminatedBy(any(), any()) }
    verify { jobManager.add(ofType(ConversationShortcutUpdateJob::class)) }
  }

  @Test
  fun `when force sanity update finds terminated group, then setTerminatedBy is not called because reconstructed change has no editor`() {
    given {
      localState(
        revision = 10,
        title = "Title",
        members = selfAndOthers
      )
      serverState(
        revision = 11,
        title = "Title",
        members = selfAndOthers,
        terminated = true
      )
      expectTableUpdate = true
    }

    justRun { jobManager.add(any()) }

    val result = processor.forceSanityUpdateFromServer(0)

    assertThat(result.updateStatus).isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.terminated, "group should be terminated").isEqualTo(true)
      }

    verify(exactly = 0) { groupTable.setTerminatedBy(any(), any()) }
    verify { jobManager.add(ofType(ConversationShortcutUpdateJob::class)) }
  }

  @Test
  fun `when group is already terminated, then force sanity update returns consistent`() {
    given {
      localState(
        revision = 10,
        members = selfAndOthers,
        terminated = true
      )
    }

    val result = processor.forceSanityUpdateFromServer(0)

    assertThat(result.updateStatus, "already terminated group should not update")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_CONSISTENT_OR_AHEAD)
  }

  @Test
  fun `when P2P change re-adds self to a deleted data tombstone, then the full state is fetched from the server`() {
    given {
      localState(
        active = false,
        revision = 5,
        title = "Tombstone",
        isDeletedDataTombstone = true
      )
      serverState(
        revision = 6,
        title = "Tombstone",
        members = selfAndOthers
      )
      changeSet {
        changeLog(6) {
          fullSnapshot(serverState)
        }
      }
      apiCallParameters(requestedRevision = 6, includeFirst = true)
      joinedAtRevision = 6
      expectTableUpdate = true
    }
    givenExistingRecordOnCreate()

    val signedChange = DecryptedGroupChange(
      revision = 6,
      newMembers = listOf(selfAndOthers[0])
    )

    val result = processor.updateLocalGroupToRevision(
      targetRevision = 6,
      timestamp = 0,
      signedGroupChange = signedChange,
      triggeringMessage = TriggeringMessage(serverGuid = UUID.randomUUID().toString(), receivedTime = null, sentBySelf = false)
    )

    assertThat(result.updateStatus).isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer).isNotNull().transform {
      assertThat(it.members).isEqualTo(selfAndOthers)
      assertThat(it.isDeletedDataTombstone).isFalse()
    }
  }

  @Test
  fun `when P2P change re-invites self as pending to a deleted data tombstone, then it is handled like a fresh invite`() {
    val others = listOf(member(otherAci))
    val selfPending = DecryptedPendingMember(serviceIdBytes = selfAci.toByteString())

    given {
      localState(
        active = false,
        revision = 5,
        title = "Tombstone",
        isDeletedDataTombstone = true
      )
      serverState(
        revision = 8,
        title = "Server Title",
        description = "Server description",
        members = others,
        pendingMembers = listOf(selfPending)
      )
      expectTableUpdate = true
    }
    givenExistingRecordOnCreate()
    every { groupsV2API.getGroupJoinedAt(any()) } returns NetworkResult.StatusCodeError(NotInGroupException())

    val signedChange = DecryptedGroupChange(
      editorServiceIdBytes = otherAci.toByteString(),
      revision = 8,
      newPendingMembers = listOf(selfPending)
    )

    val result = processor.updateLocalGroupToRevision(
      targetRevision = 8,
      timestamp = 0,
      signedGroupChange = signedChange,
      triggeringMessage = TriggeringMessage(serverGuid = UUID.randomUUID().toString(), receivedTime = null, sentBySelf = false)
    )

    assertThat(result.updateStatus).isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer).isNotNull().transform {
      assertThat(it.title).isEqualTo("Server Title")
      assertThat(it.description).isEqualTo("Server description")
      assertThat(it.members).isEqualTo(others)
      assertThat(it.pendingMembers).isEqualTo(listOf(selfPending))
      assertThat(it.isDeletedDataTombstone).isFalse()
    }
    verify { profileAndMessageHelper.insertUpdateMessages(any(), null, any(), any(), anyNullable()) }
  }

  @Test
  fun `when P2P change is received for terminated group, then P2P change is not applied`() {
    given {
      localState(
        revision = 5,
        members = selfAndOthers,
        terminated = true
      )
      changeSet {
      }
      apiCallParameters(requestedRevision = 6, includeFirst = false)
      joinedAtRevision = 0
    }

    val signedChange = DecryptedGroupChange(
      revision = 6,
      newTitle = DecryptedString("New Title")
    )

    val result = processor.updateLocalGroupToRevision(
      targetRevision = 6,
      timestamp = 0,
      signedGroupChange = signedChange,
      triggeringMessage = TriggeringMessage(serverGuid = UUID.randomUUID().toString(), receivedTime = null, sentBySelf = false)
    )

    assertThat(result.updateStatus, "terminated group should not accept P2P changes")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_CONSISTENT_OR_AHEAD)
  }

  /**
   * If we get a 500 back from the service we handle it gracefully.
   */
  @Test
  fun ignore403sWithoutSignalTimestampHeader() {
    given {
      localState(
        active = false,
        revision = 5,
        members = selfAndOthers
      )
    }

    every { groupsV2API.getGroupHistoryPage(any(), 6, any(), false, 0) } throws NonSuccessfulResponseCodeException(500)

    try {
      processor.updateLocalGroupToRevision(
        targetRevision = GroupsV2StateProcessor.LATEST,
        timestamp = 0
      )
    } catch (e: NonSuccessfulResponseCodeException) {
      assertThat(e.code).isEqualTo(500)
      verify(exactly = 0) { groupsV2API.getGroupJoinedAt(any()) }
      return
    }

    fail("No exception thrown")
  }

  @Test(expected = GroupNotAMemberException::class)
  fun skipP2PChangeAfterServerNotAMemberWhenChangeDoesNotTouchSelf() {
    given {
      localState(
        revision = 1,
        members = selfAndOthers,
        active = true
      )
    }

    every { groupsV2API.getGroupHistoryPage(any(), 2, any(), false, 0) } throws NotInGroupException()
    every { groupsV2API.getGroupJoinedAt(any()) } returns NetworkResult.StatusCodeError(NotInGroupException())
    every { groupsV2API.getGroupAsResult(any(), any()) } returns NetworkResult.StatusCodeError(NotInGroupException())
    justRun { profileAndMessageHelper.leaveGroupLocally(any()) }

    val signedChange = DecryptedGroupChange(
      revision = 3,
      newTitle = DecryptedString("Breaking Signal for Science"),
      newDescription = DecryptedString("We break stuff, because we must.")
    )

    try {
      processor.updateLocalGroupToRevision(
        targetRevision = 3,
        timestamp = 0,
        signedGroupChange = signedChange,
        triggeringMessage = TriggeringMessage(serverGuid = UUID.randomUUID().toString(), receivedTime = null, sentBySelf = false)
      )
    } finally {
      verify(exactly = 0) { groupTable.update(any<GroupMasterKey>(), any<DecryptedGroup>(), any(), any()) }
      verify { profileAndMessageHelper.leaveGroupLocally(serviceIds) }
    }
  }

  @Test
  fun applyP2PChangeThatRemovesSelfAfterServerNotAMember() {
    given {
      localState(
        revision = 1,
        members = selfAndOthers,
        active = true
      )
      expectTableUpdate = true
    }

    every { groupsV2API.getGroupHistoryPage(any(), 2, any(), false, 0) } throws NotInGroupException()
    every { groupsV2API.getGroupJoinedAt(any()) } returns NetworkResult.StatusCodeError(NotInGroupException())
    every { groupsV2API.getGroupAsResult(any(), any()) } returns NetworkResult.StatusCodeError(NotInGroupException())

    val signedChange = DecryptedGroupChange(
      revision = 3,
      editorServiceIdBytes = otherAci.toByteString(),
      deleteMembers = listOf(selfAci.toByteString())
    )

    val result = processor.updateLocalGroupToRevision(
      targetRevision = 3,
      timestamp = 0,
      signedGroupChange = signedChange,
      triggeringMessage = TriggeringMessage(serverGuid = UUID.randomUUID().toString(), receivedTime = null, sentBySelf = false)
    )

    assertThat(result.updateStatus, "local should force-apply the kick")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.revision, "revision matches peer change").isEqualTo(3)
        val memberBytes = it.members.map { member -> member.aciBytes }
        assertThat(memberBytes, "self removed from members").transform { bytes -> bytes.none { it == selfAci.toByteString() } }.isEqualTo(true)
      }

    verify { groupTable.update(masterKey, result.latestServer!!, null) }
    verify(exactly = 0) { profileAndMessageHelper.persistLearnedProfileKeys(any<ProfileKeySet>()) }
    verify(exactly = 0) { jobManager.add(any()) }
  }

  @Test
  fun `when local state is a full member, then page from local revision without requesting joined at revision`() {
    given {
      localState(
        revision = 5,
        title = "Fdsa",
        members = selfAndOthers
      )
      changeSet {
        changeLog(6) {
          change {
            setNewTitle("Asdf")
          }
        }
      }
      apiCallParameters(requestedRevision = 6, includeFirst = false)
      expectTableUpdate = true
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)

    verify { groupsV2API.getGroupHistoryPage(secretParams, 6, any(), false, 0) }
    verify(exactly = 0) { groupsV2API.getGroupJoinedAt(any()) }
  }

  @Test
  fun `when local state is a full member at the revision we were added, then page from local revision without first state or joined at revision`() {
    given {
      localState(
        revision = 3,
        title = "Fdsa",
        members = listOf(member(otherAci), member(selfAci, joinedAt = 3))
      )
      changeSet {
        changeLog(4) {
          change {
            setNewTitle("Asdf")
          }
        }
      }
      apiCallParameters(requestedRevision = 4, includeFirst = false)
      expectTableUpdate = true
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)

    verify { groupsV2API.getGroupHistoryPage(secretParams, 4, any(), false, 0) }
    verify(exactly = 0) { groupsV2API.getGroupJoinedAt(any()) }
  }

  @Test
  fun `when local state is a full member at revision 0, then page from revision 1 without first state or joined at revision`() {
    given {
      localState(
        revision = 0,
        title = "Fdsa",
        members = listOf(member(otherAci), member(selfAci, joinedAt = 0))
      )
      changeSet {
        changeLog(1) {
          change {
            setNewTitle("Asdf")
          }
        }
      }
      apiCallParameters(requestedRevision = 1, includeFirst = false)
      expectTableUpdate = true
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)

    verify { groupsV2API.getGroupHistoryPage(secretParams, 1, any(), false, 0) }
    verify(exactly = 0) { groupsV2API.getGroupHistoryPage(secretParams, 0, any(), any(), any()) }
    verify(exactly = 0) { groupsV2API.getGroupJoinedAt(any()) }
  }

  @Test
  fun `when local state needs a server snapshot, then request joined at revision and page with first state`() {
    given {
      localState(
        revision = 3,
        title = "Stale title",
        members = listOf(member(selfAci, joinedAt = 3)),
        needsServerSnapshot = true
      )
      changeSet {
        changeLog(3) {
          fullSnapshot(
            title = "Server title",
            members = listOf(member(otherAci), member(selfAci, joinedAt = 3))
          )
        }
      }
      apiCallParameters(requestedRevision = 3, includeFirst = true)
      joinedAtRevision = 3
      expectTableUpdate = true
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.title, "title replaced by server snapshot").isEqualTo("Server title")
        assertThat(it.needsServerSnapshot, "flag cleared by server snapshot").isFalse()
      }

    verify { groupsV2API.getGroupJoinedAt(any()) }
    verify { groupsV2API.getGroupHistoryPage(secretParams, 3, any(), true, 0) }
  }

  @Test
  fun `when local state is a pending member, then request joined at revision before paging`() {
    given {
      localState(
        revision = 5,
        members = others,
        pendingMembers = listOf(pendingMember(selfAci))
      )
      changeSet {
        changeLog(6) {
          fullSnapshot(members = listOf(member(otherAci), member(selfAci, joinedAt = 6)))
          change {
            promotePendingMembers += member(selfAci, joinedAt = 6)
          }
        }
      }
      apiCallParameters(requestedRevision = 6, includeFirst = true)
      joinedAtRevision = 6
      expectTableUpdate = true
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)

    verify { groupsV2API.getGroupJoinedAt(any()) }
    verify(exactly = 0) { groupsV2API.getGroupHistoryPage(secretParams, 5, any(), any(), any()) }
  }

  @Test
  fun `when local state is a full member but server rejects change logs because we were re-added, then page from joined at revision with first state`() {
    given {
      localState(
        revision = 5,
        title = "Old title",
        members = selfAndOthers
      )
      changeSet {
        changeLog(8) {
          fullSnapshot(title = "New title", members = listOf(member(otherAci), member(selfAci, joinedAt = 8)))
          change {
            newMembers += member(selfAci, joinedAt = 8)
          }
        }
      }
      apiCallParameters(requestedRevision = 8, includeFirst = true)
      joinedAtRevision = 8
      expectTableUpdate = true
    }

    every { groupsV2API.getGroupHistoryPage(any(), 6, any(), false, 0) } throws NotInGroupException()

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    assertThat(result.latestServer)
      .isNotNull()
      .transform {
        assertThat(it.revision, "revision matches server").isEqualTo(8)
        assertThat(it.title, "title matches server").isEqualTo("New title")
      }

    verifyOrder {
      groupsV2API.getGroupHistoryPage(secretParams, 6, any(), false, 0)
      groupsV2API.getGroupJoinedAt(any())
      groupsV2API.getGroupHistoryPage(secretParams, 8, any(), true, 0)
    }
  }

  @Test(expected = GroupNotAMemberException::class)
  fun `when local state is a full member but server rejects change logs and joined at, then leave group locally`() {
    given {
      localState(
        revision = 5,
        members = selfAndOthers
      )
    }

    every { groupsV2API.getGroupHistoryPage(any(), 6, any(), false, 0) } throws NotInGroupException()
    every { groupsV2API.getGroupJoinedAt(any()) } returns NetworkResult.StatusCodeError(NotInGroupException())
    every { groupsV2API.getGroupAsResult(any(), any()) } returns NetworkResult.StatusCodeError(NotInGroupException())
    justRun { profileAndMessageHelper.leaveGroupLocally(any()) }

    try {
      processor.updateLocalGroupToRevision(
        targetRevision = GroupsV2StateProcessor.LATEST,
        timestamp = 0
      )
    } finally {
      verify { groupsV2API.getGroupJoinedAt(any()) }
      verify { profileAndMessageHelper.leaveGroupLocally(serviceIds) }
    }
  }

  @Test(expected = GroupNotAMemberException::class)
  fun `when local state is a full member but group is not found on server, then fall back to joined at revision`() {
    given {
      localState(
        revision = 5,
        members = selfAndOthers
      )
    }

    every { groupsV2API.getGroupHistoryPage(any(), 6, any(), false, 0) } throws GroupNotFoundException()
    every { groupsV2API.getGroupJoinedAt(any()) } returns NetworkResult.StatusCodeError(GroupNotFoundException())
    every { groupsV2API.getGroupAsResult(any(), any()) } returns NetworkResult.StatusCodeError(GroupNotFoundException())
    justRun { profileAndMessageHelper.leaveGroupLocally(any()) }

    try {
      processor.updateLocalGroupToRevision(
        targetRevision = GroupsV2StateProcessor.LATEST,
        timestamp = 0
      )
    } finally {
      verify { groupsV2API.getGroupJoinedAt(any()) }
    }
  }

  @Test
  fun `when local state is an empty revision 0 snapshot restored from backup, then request joined at revision before paging`() {
    given {
      localState(
        revision = 0,
        members = emptyList()
      )
      changeSet {
        changeLog(4) {
          fullSnapshot(members = listOf(member(otherAci), member(selfAci, joinedAt = 4)))
        }
      }
      apiCallParameters(requestedRevision = 4, includeFirst = true)
      joinedAtRevision = 4
      expectTableUpdate = true
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)

    verify { groupsV2API.getGroupJoinedAt(any()) }
    verify(exactly = 0) { groupsV2API.getGroupHistoryPage(secretParams, 0, any(), any(), any()) }
  }

  @Test
  fun `when local state is a restore placeholder and a group message arrives, then request joined at revision before paging`() {
    given {
      localState(
        revision = GroupsV2StateProcessor.RESTORE_PLACEHOLDER_REVISION
      )
      changeSet {
        changeLog(3) {
          fullSnapshot(members = listOf(member(otherAci), member(selfAci, joinedAt = 3)))
        }
      }
      apiCallParameters(requestedRevision = 3, includeFirst = true)
      joinedAtRevision = 3
      expectTableUpdate = true
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = 3,
      timestamp = 0
    )

    assertThat(result.updateStatus, "local should update to server")
      .isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)

    verify { groupsV2API.getGroupJoinedAt(any()) }
  }

  @Test
  fun `when self authors a title change, then update is called with selfAuthoredTitle true and storage is rotated`() {
    given {
      localState(
        revision = 5,
        title = "Old",
        members = selfAndOthers
      )
      changeSet {
        changeLog(6) {
          change {
            editorServiceIdBytes = selfAci.toByteString()
            setNewTitle("New")
          }
        }
      }
      apiCallParameters(requestedRevision = 6, includeFirst = false)
      joinedAtRevision = 0
      expectTableUpdate = true
    }

    val recipientId = RecipientId.from(100)
    every { recipientTable.getOrInsertFromGroupId(groupId) } returns recipientId
    justRun { recipientTable.rotateStorageId(any()) }
    justRun { groupTable.update(any<GroupMasterKey>(), any<DecryptedGroup>(), anyNullable<ReceivedGroupSendEndorsements>(), anyNullable<RecipientId>(), eq(true)) }
    mockkStatic(StorageSyncHelper::class)
    justRun { StorageSyncHelper.scheduleSyncForDataChange() }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(result.updateStatus).isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    verify { groupTable.update(masterKey, result.latestServer!!, null, null, true) }
    verify { recipientTable.rotateStorageId(recipientId) }
    verify { StorageSyncHelper.scheduleSyncForDataChange() }

    unmockkStatic(StorageSyncHelper::class)
  }

  @Test
  fun `when another member authors a title change, then update is called with selfAuthoredTitle false`() {
    given {
      localState(
        revision = 5,
        title = "Old",
        members = selfAndOthers
      )
      changeSet {
        changeLog(6) {
          change {
            editorServiceIdBytes = otherAci.toByteString()
            setNewTitle("New")
          }
        }
      }
      apiCallParameters(requestedRevision = 6, includeFirst = false)
      joinedAtRevision = 0
      expectTableUpdate = true
    }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = GroupsV2StateProcessor.LATEST,
      timestamp = 0
    )

    assertThat(result.updateStatus).isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    verify { groupTable.update(masterKey, result.latestServer!!, null, null, false) }
    verify(exactly = 0) { recipientTable.rotateStorageId(any()) }
  }

  @Test
  fun `when self is editor of a fresh rev 0 group without explicit title change, then create is called with computed verified name hash`() {
    given {
      changeSet {
        changeLog(0) {
          fullSnapshot(title = "Fresh", members = selfAndOthers)
          change {
            editorServiceIdBytes = selfAci.toByteString()
          }
        }
      }
      apiCallParameters(requestedRevision = 0, includeFirst = true)
      joinedAtRevision = 0
      expectTableCreate = true
    }

    val recipientId = RecipientId.from(100)
    every { recipientTable.getOrInsertFromGroupId(groupId) } returns recipientId
    justRun { recipientTable.rotateStorageId(any()) }
    justRun { profileAndMessageHelper.setProfileSharing(any(), any(), any()) }
    every { groupTable.create(any<GroupMasterKey>(), any<DecryptedGroup>(), any<ReceivedGroupSendEndorsements>(), any<ByteArray>()) } returns groupId
    mockkStatic(StorageSyncHelper::class)
    justRun { StorageSyncHelper.scheduleSyncForDataChange() }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = 0,
      timestamp = 0
    )

    assertThat(result.updateStatus).isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    val expectedHash = GroupTable.computeVerifiedNameHash("Fresh")!!
    verify {
      groupTable.create(
        masterKey,
        result.latestServer!!,
        null,
        match<ByteArray> { it.contentEquals(expectedHash) }
      )
    }
    verify { recipientTable.rotateStorageId(recipientId) }
    verify { StorageSyncHelper.scheduleSyncForDataChange() }

    unmockkStatic(StorageSyncHelper::class)
  }

  @Test
  fun `when triggering message is sent by self, then setProfileSharing receives sentBySelf true`() {
    givenFreshRev0GroupEditedBySelf()

    processor.updateLocalGroupToRevision(
      targetRevision = 0,
      timestamp = 0,
      triggeringMessage = TriggeringMessage(serverGuid = UUID.randomUUID().toString(), receivedTime = null, sentBySelf = true)
    )

    verify { profileAndMessageHelper.setProfileSharing(any(), any(), any(), true) }
    unmockkStatic(StorageSyncHelper::class)
  }

  @Test
  fun `when there is no triggering message, then setProfileSharing receives sentBySelf false`() {
    givenFreshRev0GroupEditedBySelf()

    processor.updateLocalGroupToRevision(
      targetRevision = 0,
      timestamp = 0
    )

    verify { profileAndMessageHelper.setProfileSharing(any(), any(), any(), false) }
    unmockkStatic(StorageSyncHelper::class)
  }

  private fun givenFreshRev0GroupEditedBySelf() {
    given {
      changeSet {
        changeLog(0) {
          fullSnapshot(title = "Fresh", members = selfAndOthers)
          change {
            editorServiceIdBytes = selfAci.toByteString()
          }
        }
      }
      apiCallParameters(requestedRevision = 0, includeFirst = true)
      joinedAtRevision = 0
      expectTableCreate = true
    }

    every { recipientTable.getOrInsertFromGroupId(groupId) } returns RecipientId.from(100)
    justRun { recipientTable.rotateStorageId(any()) }
    justRun { profileAndMessageHelper.setProfileSharing(any(), any(), any(), any()) }
    every { groupTable.create(any<GroupMasterKey>(), any<DecryptedGroup>(), any<ReceivedGroupSendEndorsements>(), any<ByteArray>()) } returns groupId
    mockkStatic(StorageSyncHelper::class)
    justRun { StorageSyncHelper.scheduleSyncForDataChange() }
  }

  @Test
  fun `when another member is editor of a fresh rev 0 group, then create is called without a verified name hash`() {
    given {
      changeSet {
        changeLog(0) {
          fullSnapshot(title = "Fresh", members = selfAndOthers)
          change {
            editorServiceIdBytes = otherAci.toByteString()
          }
        }
      }
      apiCallParameters(requestedRevision = 0, includeFirst = true)
      joinedAtRevision = 0
      expectTableCreate = true
    }

    justRun { profileAndMessageHelper.setProfileSharing(any(), any(), any()) }

    val result = processor.updateLocalGroupToRevision(
      targetRevision = 0,
      timestamp = 0
    )

    assertThat(result.updateStatus).isEqualTo(GroupUpdateResult.UpdateStatus.GROUP_UPDATED)
    verify { groupTable.create(masterKey, result.latestServer!!, null, null) }
    verify(exactly = 0) { recipientTable.rotateStorageId(any()) }
  }

  @Test
  fun `when group already has profile sharing enabled, then setProfileSharing does not re-derive it from membership`() {
    val joinedAtRevision = 1
    val newLocalState = DecryptedGroup(
      revision = joinedAtRevision,
      members = listOf(member(otherAci), member(selfAci, joinedAt = joinedAtRevision))
    )
    val addedByOtherChange = DecryptedGroupChange(
      revision = joinedAtRevision,
      editorServiceIdBytes = otherAci.toByteString()
    )
    val groupStateDiff = GroupStateDiff(previousGroupState = null, changedGroupState = newLocalState, change = addedByOtherChange)

    every { recipientTable.isProfileSharing(groupId) } answers { true }

    profileAndMessageHelper.setProfileSharing(groupStateDiff, newLocalState, needsAvatarFetch = true)

    verify { recipientTable.isProfileSharing(groupId) }
    verify(exactly = 0) { recipientTable.setProfileSharing(any(), any()) }
  }

  @Test
  fun `when self is the editor at joinedAtRevision, then setProfileSharing does not enable profile sharing`() {
    val joinedAtRevision = 1
    val newLocalState = DecryptedGroup(
      revision = joinedAtRevision,
      members = listOf(member(otherAci), member(selfAci, joinedAt = joinedAtRevision))
    )
    val addedBySelfChange = DecryptedGroupChange(
      revision = joinedAtRevision,
      editorServiceIdBytes = selfAci.toByteString()
    )
    val groupStateDiff = GroupStateDiff(previousGroupState = null, changedGroupState = newLocalState, change = addedBySelfChange)

    mockkObject(Recipient)
    every { Recipient.externalPush(selfAci) } returns Recipient(id = RecipientId.from(2), isSelf = true, isProfileSharing = true)
    every { Recipient.externalGroupExact(groupId) } returns Recipient(id = RecipientId.from(3))

    profileAndMessageHelper.setProfileSharing(groupStateDiff, newLocalState, needsAvatarFetch = false)

    verify(exactly = 0) { recipientTable.setProfileSharing(any(), any()) }
  }

  @Test
  fun `when self is the editor at joinedAtRevision and sent by self, then setProfileSharing enables profile sharing`() {
    val joinedAtRevision = 1
    val groupRecipientId = RecipientId.from(3)
    val newLocalState = DecryptedGroup(
      revision = joinedAtRevision,
      members = listOf(member(otherAci), member(selfAci, joinedAt = joinedAtRevision))
    )
    val addedBySelfChange = DecryptedGroupChange(
      revision = joinedAtRevision,
      editorServiceIdBytes = selfAci.toByteString()
    )
    val groupStateDiff = GroupStateDiff(previousGroupState = null, changedGroupState = newLocalState, change = addedBySelfChange)

    mockkObject(Recipient)
    every { Recipient.externalPush(selfAci) } returns Recipient(id = RecipientId.from(2), isSelf = true, isProfileSharing = true)
    every { Recipient.externalGroupExact(groupId) } returns Recipient(id = groupRecipientId)
    justRun { recipientTable.setProfileSharing(groupRecipientId, true) }

    profileAndMessageHelper.setProfileSharing(groupStateDiff, newLocalState, needsAvatarFetch = false, sentBySelf = true)

    verify(exactly = 1) { recipientTable.setProfileSharing(groupRecipientId, true) }
  }

  @Test
  fun `when a system contact is the editor at joinedAtRevision, then setProfileSharing enables profile sharing`() {
    val joinedAtRevision = 1
    val groupRecipientId = RecipientId.from(3)
    val newLocalState = DecryptedGroup(
      revision = joinedAtRevision,
      members = listOf(member(otherAci), member(selfAci, joinedAt = joinedAtRevision))
    )
    val addedByContactChange = DecryptedGroupChange(
      revision = joinedAtRevision,
      editorServiceIdBytes = otherAci.toByteString()
    )
    val groupStateDiff = GroupStateDiff(previousGroupState = null, changedGroupState = newLocalState, change = addedByContactChange)

    mockkObject(Recipient)
    every { Recipient.externalPush(otherAci) } returns Recipient(id = RecipientId.from(2), contactUri = Uri.parse("content://contacts/2"))
    every { Recipient.externalGroupExact(groupId) } returns Recipient(id = groupRecipientId)
    justRun { recipientTable.setProfileSharing(groupRecipientId, true) }

    profileAndMessageHelper.setProfileSharing(groupStateDiff, newLocalState, needsAvatarFetch = false)

    verify(exactly = 1) { recipientTable.setProfileSharing(groupRecipientId, true) }
  }
}
