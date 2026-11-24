package org.thoughtcrime.securesms.jobs

import android.app.Application
import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.database.CallTable
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobs.protos.DeleteThreadMessagesJobData
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.testutil.RecipientTestRule

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class DeleteThreadMessagesJobTest {

  @get:Rule
  val recipients = RecipientTestRule()

  @Test
  fun `clears the pending message delete after deleting`() {
    val alice = recipients.createRecipient("Alice")
    val group = recipients.createGroup(alice)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(group.recipientId, true)

    insertIncoming(alice, threadId, receivedTime = 100)

    createJob(threadId, beforeDateReceived = 300).run()

    assertThat(SignalDatabase.threads.getPendingMessageDelete(threadId)).isEqualTo(0L)
  }

  @Test
  fun `does nothing when the thread has no pending message delete`() {
    val alice = recipients.createRecipient("Alice")
    val group = recipients.createGroup(alice)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(group.recipientId, true)

    val firstId = insertIncoming(alice, threadId, receivedTime = 100)
    val secondId = insertIncoming(alice, threadId, receivedTime = 200)

    val result = DeleteThreadMessagesJob.Factory().create(Job.Parameters.Builder().build(), DeleteThreadMessagesJobData(threadId = threadId).encode()).run()

    assertThat(result.isSuccess).isEqualTo(true)
    assertThat(messageIdsInThread(threadId)).containsExactlyInAnyOrder(firstId, secondId)
  }

  @Test
  fun `succeeds when the thread no longer exists`() {
    val result = DeleteThreadMessagesJob.Factory().create(Job.Parameters.Builder().build(), DeleteThreadMessagesJobData(threadId = 9999).encode()).run()

    assertThat(result.isSuccess).isEqualTo(true)
  }

  @Test
  fun `deletes only messages received before the cutoff`() {
    val alice = recipients.createRecipient("Alice")
    val group = recipients.createGroup(alice)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(group.recipientId, true)

    insertIncoming(alice, threadId, receivedTime = 100)
    insertIncoming(alice, threadId, receivedTime = 200)
    val updateMessageId = insertIncoming(alice, threadId, receivedTime = 300)
    val laterMessageId = insertIncoming(alice, threadId, receivedTime = 400)

    val result = createJob(threadId, beforeDateReceived = 300).run()

    assertThat(result.isSuccess).isEqualTo(true)
    assertThat(messageIdsInThread(threadId)).containsExactlyInAnyOrder(updateMessageId, laterMessageId)
  }

  @Test
  fun `serializes and restores through the factory`() {
    val alice = recipients.createRecipient("Alice")
    val group = recipients.createGroup(alice)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(group.recipientId, true)

    insertIncoming(alice, threadId, receivedTime = 100)
    val keptId = insertIncoming(alice, threadId, receivedTime = 300)

    val job = createJob(threadId, beforeDateReceived = 300)
    DeleteThreadMessagesJob.Factory().create(Job.Parameters.Builder().build(), job.serialize()).run()

    assertThat(messageIdsInThread(threadId)).containsExactlyInAnyOrder(keptId)
  }

  @Test
  fun `removes group calls before the cutoff and keeps later ones`() {
    val alice = recipients.createRecipient("Alice")
    val group = recipients.createGroup(alice)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(group.recipientId, true)

    SignalDatabase.calls.insertAcceptedGroupCall(callId = 1, recipientId = group.recipientId, direction = CallTable.Direction.INCOMING, timestamp = 100)
    insertIncoming(alice, threadId, receivedTime = 300)
    SignalDatabase.calls.insertAcceptedGroupCall(callId = 2, recipientId = group.recipientId, direction = CallTable.Direction.INCOMING, timestamp = 400)
    assertThat(SignalDatabase.calls.getCallById(1, group.recipientId)).isNotNull()

    createJob(threadId, beforeDateReceived = 300).run()

    assertThat(SignalDatabase.calls.getCallById(1, group.recipientId)).isNull()

    val keptCall = SignalDatabase.calls.getCallById(2, group.recipientId)!!
    assertThat(keptCall.event).isEqualTo(CallTable.Event.JOINED)
    assertThat(keptCall.messageId).isNotNull()
  }

  private fun createJob(threadId: Long, beforeDateReceived: Long): DeleteThreadMessagesJob {
    SignalDatabase.threads.setPendingMessageDelete(threadId, beforeDateReceived)
    val data = DeleteThreadMessagesJobData(threadId = threadId).encode()

    return DeleteThreadMessagesJob.Factory().create(Job.Parameters.Builder().build(), data)
  }

  private fun insertIncoming(from: RecipientId, threadId: Long, receivedTime: Long): Long {
    return SignalDatabase.messages.insertMessageInbox(
      IncomingMessage(
        type = MessageType.NORMAL,
        from = from,
        body = "hi",
        sentTimeMillis = receivedTime,
        serverTimeMillis = receivedTime,
        receivedTimeMillis = receivedTime
      ),
      threadId
    ).get().messageId
  }

  private fun messageIdsInThread(threadId: Long): List<Long> {
    return SignalDatabase.messages.getConversation(threadId).use { cursor ->
      buildList {
        while (cursor.moveToNext()) {
          add(cursor.getLong(cursor.getColumnIndexOrThrow("_id")))
        }
      }
    }
  }
}
