package org.thoughtcrime.securesms.jobs

import android.app.Application
import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import com.bumptech.glide.Glide
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobs.protos.DeleteGroupDataAfterSendJobData
import org.thoughtcrime.securesms.testutil.RecipientTestRule

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class DeleteGroupDataAfterSendJobTest {

  @get:Rule
  val recipients = RecipientTestRule()

  @Before
  fun setUp() {
    mockkStatic(Glide::class)
    every { Glide.get(any()) } returns mockk(relaxed = true)
  }

  @After
  fun tearDown() {
    unmockkStatic(Glide::class)
  }

  @Test
  fun `enqueues on the group send queue`() {
    val group = recipients.createGroup(recipients.createRecipient("Alice"))

    val jobManager = AppDependencies.jobManager

    DeleteGroupDataAfterSendJob.enqueue(group.recipientId, group.groupId)

    verify { jobManager.add(match { it is DeleteGroupDataAfterSendJob && it.parameters.queue == group.recipientId.toQueueKey() }) }
  }

  @Test
  fun `deletes the send data retained after the display data delete`() {
    val group = recipients.createGroup(recipients.createRecipient("Alice"))
    val title = SignalDatabase.groups.requireGroup(group.groupId).requireV2GroupProperties().decryptedGroup.title
    SignalDatabase.groups.getOrCreateDistributionId(group.groupId)
    SignalDatabase.groups.deleteGroupDisplayData(group.groupId)

    val result = createJob(group.groupId).run()

    val record = SignalDatabase.groups.requireGroup(group.groupId)
    assertThat(result.isSuccess).isEqualTo(true)
    assertThat(record.members).isEmpty()
    assertThat(record.distributionId).isNull()
    assertThat(record.isActive).isFalse()
    assertThat(record.requireV2GroupProperties().decryptedGroup).isEqualTo(DecryptedGroup(title = title, isDeletedDataTombstone = true))
  }

  private fun createJob(groupId: GroupId.V2): DeleteGroupDataAfterSendJob {
    val data = DeleteGroupDataAfterSendJobData(
      groupId = groupId.decodedId.toByteString()
    ).encode()

    return DeleteGroupDataAfterSendJob.Factory().create(Job.Parameters.Builder().build(), data)
  }
}
