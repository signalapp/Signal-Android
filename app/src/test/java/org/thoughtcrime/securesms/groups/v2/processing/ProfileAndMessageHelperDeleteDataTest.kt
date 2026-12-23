package org.thoughtcrime.securesms.groups.v2.processing

import android.app.Application
import assertk.assertThat
import assertk.assertions.isEqualTo
import io.mockk.every
import io.mockk.verify
import okio.ByteString.Companion.toByteString
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.PNI
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroupChange
import org.signal.storageservice.storage.protos.groups.local.DecryptedMember
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.databaseprotos.DecryptedGroupV2Context
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.groups.v2.processing.GroupsV2StateProcessor.ProfileAndMessageHelper
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobs.DeleteThreadMessagesJob
import org.thoughtcrime.securesms.jobs.protos.DeleteThreadMessagesJobData
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.GroupTestingUtils
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.whispersystems.signalservice.api.push.ServiceIds
import org.whispersystems.signalservice.internal.push.GroupContextV2
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class ProfileAndMessageHelperDeleteDataTest {

  @get:Rule
  val recipients = RecipientTestRule()

  private lateinit var aliceAci: ACI
  private lateinit var group: GroupTestingUtils.TestGroupInfo
  private lateinit var helper: ProfileAndMessageHelper

  @Before
  fun setUp() {
    every { recipients.signalStore.account.getServiceIds() } returns ServiceIds(recipients.selfAci, PNI.from(UUID.randomUUID()))

    val alice = recipients.createRecipient("Alice")
    aliceAci = Recipient.resolved(alice).requireAci()
    group = recipients.createGroup(alice)
    helper = ProfileAndMessageHelper(recipients.selfAci, group.masterKey, group.groupId)
  }

  @Test
  fun `incoming terminate with delete data marks messages before the update message for delete`() {
    helper.storeMessage(terminateContext(editor = aliceAci, deleteData = true), timestamp = 1000, serverGuid = null, receivedTime = 2000)

    assertMessageDeleteEnqueuedForLatestMessage()
  }

  @Test
  fun `outgoing terminate with delete data from a linked device marks messages before the update message for delete`() {
    helper.storeMessage(terminateContext(editor = recipients.selfAci, deleteData = true), timestamp = 1000, serverGuid = null)

    assertMessageDeleteEnqueuedForLatestMessage()
  }

  @Test
  fun `incoming removal of self with delete data marks messages before the update message for delete`() {
    val change = DecryptedGroupChange(
      editorServiceIdBytes = aliceAci.toByteString(),
      revision = 1,
      deleteMembers = listOf(recipients.selfAci.toByteString()),
      deleteMembersDeleteData = listOf(recipients.selfAci.toByteString())
    )
    val state = DecryptedGroup(title = "Test group", revision = 1, members = listOf(member(aliceAci)))

    helper.storeMessage(context(change, state), timestamp = 1000, serverGuid = null, receivedTime = 2000)

    assertMessageDeleteEnqueuedForLatestMessage()
  }

  @Test
  fun `incoming terminate without delete data does not mark messages for delete`() {
    val jobManager = AppDependencies.jobManager

    helper.storeMessage(terminateContext(editor = aliceAci, deleteData = false), timestamp = 1000, serverGuid = null, receivedTime = 2000)

    verify(exactly = 0) { jobManager.add(ofType<DeleteThreadMessagesJob>()) }
    assertThat(SignalDatabase.threads.getPendingMessageDelete(SignalDatabase.threads.getThreadIdFor(group.recipientId)!!)).isEqualTo(0L)
  }

  private fun assertMessageDeleteEnqueuedForLatestMessage() {
    val jobs = mutableListOf<Job>()
    val jobManager = AppDependencies.jobManager
    verify { jobManager.add(capture(jobs)) }

    val job = jobs.filterIsInstance<DeleteThreadMessagesJob>().single()
    val data = DeleteThreadMessagesJobData.ADAPTER.decode(job.serialize())
    val threadId = SignalDatabase.threads.getThreadIdFor(group.recipientId)!!
    val updateMessage = SignalDatabase.messages.getConversation(threadId).use { cursor ->
      cursor.moveToFirst()
      SignalDatabase.messages.getMessageRecord(cursor.getLong(cursor.getColumnIndexOrThrow("_id")))
    }

    assertThat(data.threadId).isEqualTo(threadId)
    assertThat(SignalDatabase.threads.getPendingMessageDelete(threadId)).isEqualTo(updateMessage.dateReceived)
  }

  private fun terminateContext(editor: ACI, deleteData: Boolean): DecryptedGroupV2Context {
    val change = DecryptedGroupChange(
      editorServiceIdBytes = editor.toByteString(),
      revision = 1,
      terminateGroup = true,
      terminateGroupDeleteData = deleteData
    )
    val state = DecryptedGroup(title = "Test group", revision = 1, members = listOf(member(recipients.selfAci), member(aliceAci)), terminated = true)
    return context(change, state)
  }

  private fun context(change: DecryptedGroupChange, state: DecryptedGroup): DecryptedGroupV2Context {
    return DecryptedGroupV2Context(
      context = GroupContextV2(masterKey = group.masterKey.serialize().toByteString(), revision = change.revision),
      change = change,
      groupState = state
    )
  }

  private fun member(aci: ACI): DecryptedMember {
    return DecryptedMember(aciBytes = aci.toByteString())
  }
}
