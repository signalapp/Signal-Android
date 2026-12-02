/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.contacts.management

import android.app.Application
import android.database.Cursor
import androidx.core.content.contentValuesOf
import androidx.test.core.app.ApplicationProvider
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.database.SqlUtil
import org.signal.core.database.exists
import org.signal.core.database.select
import org.signal.core.database.withinTransaction
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.PNI
import org.signal.core.models.database.AttachmentId
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.Base64
import org.signal.core.util.groups.GroupChangeFailedException
import org.signal.core.util.readToSingleObject
import org.signal.core.util.requireNonNullString
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroupChange
import org.signal.storageservice.storage.protos.groups.local.DecryptedMember
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository.DeleteEligibility
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository.DeleteResult
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository.LeaveGroupsResult
import org.thoughtcrime.securesms.contacts.sync.FuzzyPhoneNumberHelper
import org.thoughtcrime.securesms.database.AttachmentTable
import org.thoughtcrime.securesms.database.CdsTable
import org.thoughtcrime.securesms.database.DraftTable
import org.thoughtcrime.securesms.database.GroupTable
import org.thoughtcrime.securesms.database.MentionTable
import org.thoughtcrime.securesms.database.MentionUtil
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.MessageTypes
import org.thoughtcrime.securesms.database.RecipientIdentifiers
import org.thoughtcrime.securesms.database.RecipientTable
import org.thoughtcrime.securesms.database.SenderKeyTable
import org.thoughtcrime.securesms.database.SessionTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.ThreadTable
import org.thoughtcrime.securesms.database.model.GroupCallUpdateDetailsUtil
import org.thoughtcrime.securesms.database.model.Mention
import org.thoughtcrime.securesms.database.model.StoryType
import org.thoughtcrime.securesms.database.model.databaseprotos.BodyRangeList
import org.thoughtcrime.securesms.database.model.databaseprotos.DecryptedGroupV2Context
import org.thoughtcrime.securesms.database.model.databaseprotos.GV2UpdateDescription
import org.thoughtcrime.securesms.database.model.databaseprotos.MessageExtras
import org.thoughtcrime.securesms.database.model.databaseprotos.Wallpaper
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.groups.GroupManager
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobs.ContactDeleteJob
import org.thoughtcrime.securesms.jobs.MultiDeviceDeleteContactSyncJob
import org.thoughtcrime.securesms.jobs.protos.ContactDeleteJobData
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.keyvalue.WallpaperValues
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.mms.PartAuthority
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.RecipientIds
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.whispersystems.signalservice.internal.push.SyncMessage
import java.io.IOException
import java.security.SecureRandom
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class ContactsManagementRepositoryTest {

  @get:Rule
  val recipients = RecipientTestRule()

  private val context: Application = ApplicationProvider.getApplicationContext()
  private val repository = ContactsManagementRepository(context)

  private val addedJobs = mutableListOf<Job>()

  private lateinit var target: RecipientId
  private lateinit var other: RecipientId

  @Before
  fun setUp() {
    mockkStatic(GroupManager::class)
    every { AppDependencies.jobManager.add(capture(addedJobs)) } just Runs
    target = recipients.createRecipient("Target Person")
    other = recipients.createRecipient("Other Person")
  }

  @After
  fun tearDown() {
    unmockkStatic(GroupManager::class)
  }

  @Test
  fun `self is not a contact that can be deleted`() {
    assertThat(eligibility(recipients.self)).isEqualTo(DeleteEligibility.NotAContact)
  }

  @Test
  fun `a group is not a contact that can be deleted`() {
    val group = recipients.createGroup(other)

    assertThat(eligibility(group.recipientId)).isEqualTo(DeleteEligibility.NotAContact)
  }

  @Test
  fun `someone we only know by phone number cannot be deleted`() {
    val e164Only = SignalDatabase.recipients.getOrInsertFromE164("+15555550199")

    assertThat(eligibility(e164Only)).isEqualTo(DeleteEligibility.NoServiceId)
    assertThat(beginDelete(e164Only)).isEqualTo(DeleteResult.NotEligible(DeleteEligibility.NoServiceId))
    assertThat(addedJobs.filterIsInstance<ContactDeleteJob>()).isEmpty()
  }

  @Test
  fun `someone we only know by pni can be deleted`() {
    val pniOnly = SignalDatabase.recipients.getOrInsertFromServiceId(PNI.from(UUID.randomUUID()))

    assertThat(eligibility(pniOnly)).isEqualTo(DeleteEligibility.Eligible)
  }

  @Test
  fun `a system contact has to be removed from the address book first`() {
    SignalDatabase.writableDatabase.update(
      RecipientTable.TABLE_NAME,
      contentValuesOf(RecipientTable.SYSTEM_CONTACT_URI to "content://contacts/1"),
      "${RecipientTable.ID} = ?",
      SqlUtil.buildArgs(target)
    )

    assertThat(eligibility(target)).isEqualTo(DeleteEligibility.SystemContact)
    assertThat(delete(target)).isEqualTo(DeleteResult.NotEligible(DeleteEligibility.SystemContact))
    assertThat(SignalDatabase.recipients.getRecord(target).aci).isNotNull()
  }

  @Test
  fun `someone we share an active group with cannot be deleted until we leave it`() {
    val group = recipients.createGroup(target, other)
    recipients.insertIncomingMessage(target)

    val result = eligibility(target)

    assertThat(result).isInstanceOf<DeleteEligibility.SharedGroups>()
    assertThat((result as DeleteEligibility.SharedGroups).groups.map { it.id }).isEqualTo(listOf<GroupId>(group.groupId))
    assertThat(delete(target)).isInstanceOf<DeleteResult.NotEligible>()
    assertThat(SignalDatabase.recipients.getRecord(target).aci).isNotNull()
    assertThat(SignalDatabase.threads.getThreadIdFor(target)).isNotNull()
    assertThat(messageCount("${MessageTable.FROM_RECIPIENT_ID} = ${target.toLong()}")).isEqualTo(1)
  }

  @Test
  fun `a failure partway through rolls back the whole delete`() {
    recipients.insertIncomingMessage(target)
    SignalDatabase.writableDatabase.execSQL("CREATE TRIGGER fail_clear BEFORE UPDATE OF ${RecipientTable.ACI_COLUMN} ON ${RecipientTable.TABLE_NAME} BEGIN SELECT RAISE(ABORT, 'fail'); END")

    assertFailure { delete(target) }
    SignalDatabase.writableDatabase.execSQL("DROP TRIGGER fail_clear")
    finishPendingDeletes()

    assertThat(SignalDatabase.recipients.getRecord(target).aci).isNotNull()
    assertThat(SignalDatabase.threads.getThreadIdFor(target)).isNotNull()
    assertThat(messageCount("${MessageTable.FROM_RECIPIENT_ID} = ${target.toLong()}")).isEqualTo(1)
  }

  @Test
  fun `a group we already left does not stand in the way`() {
    val group = recipients.createGroup(target, other)
    leave(group.groupId)

    assertThat(eligibility(target)).isEqualTo(DeleteEligibility.Eligible)
  }

  @Test
  fun `an old v1 group does not stand in the way and loses them on delete`() {
    val groupId = GroupId.createV1(SecureRandom())
    SignalDatabase.groups.create(groupId, "Old group", listOf(target, other), null)

    assertThat(eligibility(target)).isEqualTo(DeleteEligibility.Eligible)
    assertThat(delete(target)).isInstanceOf<DeleteResult.Success>()

    assertThat(SignalDatabase.groups.getGroup(groupId).get().members).isEqualTo(listOf(other))
  }

  @Test
  fun `deleting removes them from unmigrated v1 members`() {
    val group = recipients.createGroup(other)
    val similarId = RecipientId.from("${target.toLong()}1")
    SignalDatabase.writableDatabase.update(
      GroupTable.TABLE_NAME,
      contentValuesOf(GroupTable.UNMIGRATED_V1_MEMBERS to RecipientId.toSerializedList(listOf(similarId, target, other))),
      "${GroupTable.GROUP_ID} = ?",
      SqlUtil.buildArgs(group.groupId)
    )

    assertThat(delete(target)).isInstanceOf<DeleteResult.Success>()

    val unmigrated = SignalDatabase.readableDatabase
      .select(GroupTable.UNMIGRATED_V1_MEMBERS)
      .from(GroupTable.TABLE_NAME)
      .where("${GroupTable.GROUP_ID} = ?", group.groupId)
      .run()
      .readToSingleObject { it.requireNonNullString(GroupTable.UNMIGRATED_V1_MEMBERS) }
    assertThat(unmigrated).isEqualTo(RecipientId.toSerializedList(listOf(similarId, other)))
  }

  @Test
  fun `deleting remaps them to the shared deleted contact`() {
    val aci = SignalDatabase.recipients.getRecord(target).aci!!

    assertThat(delete(target)).isInstanceOf<DeleteResult.Success>()

    val deletedContactId = SignalDatabase.recipients.getOrCreateDeletedContactId()
    val record = SignalDatabase.recipients.getRecord(target)
    assertThat(record.id).isEqualTo(deletedContactId)
    assertThat(record.recipientType).isEqualTo(RecipientTable.RecipientType.DELETED_CONTACT)
    assertThat(SignalDatabase.recipients.getByAci(aci).isPresent).isFalse()

    val recipient = Recipient.resolved(target)
    assertThat(recipient.isDeletedContact).isTrue()
    assertThat(recipient.getDisplayName(context)).isEqualTo(context.getString(R.string.Recipient_deleted_contact))
  }

  @Test
  fun `every deleted contact is remapped to the same recipient`() {
    delete(target)
    delete(other)

    assertThat(SignalDatabase.recipients.getRecord(target).id).isEqualTo(SignalDatabase.recipients.getRecord(other).id)
  }

  @Test
  fun `the deleted contact itself cannot be deleted`() {
    assertThat(eligibility(SignalDatabase.recipients.getOrCreateDeletedContactId())).isEqualTo(DeleteEligibility.NotAContact)
  }

  @Test
  fun `deleting makes them unreachable right away and leaves their messages for the job`() {
    val aci = SignalDatabase.recipients.getRecord(target).aci!!
    val e164 = "+15555550123"
    SignalDatabase.writableDatabase.update(RecipientTable.TABLE_NAME, contentValuesOf(RecipientTable.E164 to e164), "${RecipientTable.ID} = ?", SqlUtil.buildArgs(target))
    recipients.insertIncomingMessage(target)
    val threadId = SignalDatabase.threads.getThreadIdFor(target)!!
    val maxMessageId = latestMessageId()

    val result = beginDelete(target)

    assertThat(SignalDatabase.recipients.getByAci(aci).isPresent).isFalse()
    assertThat(SignalDatabase.recipients.getByE164(e164).isPresent).isFalse()
    assertThat(SignalDatabase.recipients.isClearedContact(target)).isTrue()
    assertThat(count(ThreadTable.TABLE_NAME, "${ThreadTable.ID} = $threadId AND ${ThreadTable.ACTIVE} = 0")).isEqualTo(1)
    assertThat(messageCount("${MessageTable.THREAD_ID} = $threadId")).isEqualTo(1)

    val job = addedJobs.filterIsInstance<ContactDeleteJob>().single()
    assertThat(result).isEqualTo(DeleteResult.Success)
    assertThat(ContactDeleteJobData.ADAPTER.decode(job.serialize())).isEqualTo(
      ContactDeleteJobData(
        recipientId = target.toLong(),
        aci = aci.toByteString(),
        e164 = e164,
        maxMessageId = maxMessageId
      )
    )

    finishPendingDeletes()

    assertThat(SignalDatabase.recipients.getRecord(target).id).isEqualTo(deletedContactId())
    assertThat(messageCount("${MessageTable.THREAD_ID} = $threadId")).isEqualTo(0)
    assertThat(count(ThreadTable.TABLE_NAME, "${ThreadTable.ID} = $threadId")).isEqualTo(0)
  }

  @Test
  fun `the job is enqueued inside the transaction before their identifiers are cleared`() {
    val aci = SignalDatabase.recipients.getRecord(target).aci!!
    var aciPresentAtEnqueue = false
    var inTransactionAtEnqueue = false
    every { AppDependencies.jobManager.add(any()) } answers {
      if (firstArg<Job>() is ContactDeleteJob) {
        aciPresentAtEnqueue = SignalDatabase.recipients.getByAci(aci).isPresent
        inTransactionAtEnqueue = SignalDatabase.writableDatabase.inTransaction()
      }
    }

    beginDelete(target)

    assertThat(aciPresentAtEnqueue).isTrue()
    assertThat(inTransactionAtEnqueue).isTrue()
    assertThat(SignalDatabase.recipients.getByAci(aci).isPresent).isFalse()
  }

  @Test
  fun `a contact that cannot be deleted gets no job`() {
    val group = recipients.createGroup(target)

    assertThat(beginDelete(target)).isInstanceOf<DeleteResult.NotEligible>()

    assertThat(group.recipientId).isNotNull()
    assertThat(addedJobs.filterIsInstance<ContactDeleteJob>()).isEmpty()
  }

  @Test
  fun `finishing a delete that never started leaves the contact alone`() {
    recipients.insertIncomingMessage(target)

    runBlocking(Dispatchers.Default) { repository.finishContactDelete(target, identifiersOf(target), latestMessageId()) }

    assertThat(SignalDatabase.recipients.getRecord(target).aci).isNotNull()
    assertThat(messageCount("${MessageTable.FROM_RECIPIENT_ID} = ${target.toLong()}")).isEqualTo(1)
  }

  @Test
  fun `the batched deletes stop at the newest message that existed when the delete began`() {
    val group = recipients.createGroup(target, other)
    val groupThreadId = SignalDatabase.threads.getOrCreateThreadIdFor(group.recipientId, true)
    recipients.insertIncomingMessage(target)
    insertGroupMessage(from = target, groupId = group.groupId, threadId = groupThreadId, sentTimeMillis = 100)
    val threadId = SignalDatabase.threads.getThreadIdFor(target)!!
    val maxMessageId = latestMessageId()
    recipients.insertOutgoingMessage(target)
    insertGroupMessage(from = target, groupId = group.groupId, threadId = groupThreadId, sentTimeMillis = 200)

    SignalDatabase.messages.deleteMessagesInThreadUpToId(threadId, maxMessageId)
    val affected = SignalDatabase.messages.deleteMessagesFromRecipient(target, maxMessageId)

    assertThat(affected).isEqualTo(setOf(groupThreadId))
    assertThat(messageCount("${MessageTable.THREAD_ID} = $threadId")).isEqualTo(1)
    assertThat(messageCount("${MessageTable.THREAD_ID} = $groupThreadId")).isEqualTo(1)
    assertThat(messageCount("${MessageTable.ID} <= $maxMessageId AND ${MessageTable.THREAD_ID} IN ($threadId, $groupThreadId)")).isEqualTo(0)
  }

  @Test
  fun `deleting marks our own record for a storage sync so a pinned chat gets unpinned remotely`() {
    val self = Recipient.self().id
    val before = SignalDatabase.recipients.getRecord(self).storageId

    beginDelete(target)

    assertThat(SignalDatabase.recipients.getRecord(self).storageId.contentEquals(before)).isFalse()
  }

  @Test
  fun `a delete from a linked device goes ahead even if we still share a group or have them in the address book`() {
    recipients.createGroup(target)
    SignalDatabase.writableDatabase.update(RecipientTable.TABLE_NAME, contentValuesOf(RecipientTable.SYSTEM_CONTACT_URI to "content://contacts/1"), "${RecipientTable.ID} = ?", SqlUtil.buildArgs(target))

    val result = SignalDatabase.writableDatabase.withinTransaction { repository.beginContactDeleteFromSyncMessage(target) }

    assertThat(result).isEqualTo(DeleteResult.Success)
    assertThat(SignalDatabase.recipients.isClearedContact(target)).isTrue()
  }

  @Test
  fun `a delete from a linked device never deletes ourselves`() {
    val self = Recipient.self().id

    val result = SignalDatabase.writableDatabase.withinTransaction { repository.beginContactDeleteFromSyncMessage(self) }

    assertThat(result).isEqualTo(DeleteResult.NotEligible(DeleteEligibility.NotAContact))
  }

  @Test
  fun `deleting removes the one to one chat and its messages`() {
    recipients.insertIncomingMessage(target)
    recipients.insertOutgoingMessage(target)
    insertStory(from = target)
    recipients.insertIncomingMessage(other)

    delete(target)

    assertThat(SignalDatabase.threads.getThreadIdFor(target)).isNull()
    assertThat(messageCount("${MessageTable.FROM_RECIPIENT_ID} IN (${targetOrDeleted()}) OR ${MessageTable.TO_RECIPIENT_ID} IN (${targetOrDeleted()})")).isEqualTo(0)
    assertThat(messageCount("${MessageTable.FROM_RECIPIENT_ID} = ${other.toLong()}")).isEqualTo(1)
  }

  @Test
  fun `deleting removes what they sent to groups and leaves everyone else's messages`() {
    val group = recipients.createGroup(target, other)
    val groupThreadId = SignalDatabase.threads.getOrCreateThreadIdFor(group.recipientId, true)
    insertGroupMessage(from = target, groupId = group.groupId, threadId = groupThreadId, sentTimeMillis = 100)
    insertGroupMessage(from = other, groupId = group.groupId, threadId = groupThreadId, sentTimeMillis = 200)
    leave(group.groupId)

    delete(target)

    assertThat(messageCount("${MessageTable.FROM_RECIPIENT_ID} IN (${targetOrDeleted()})")).isEqualTo(0)
    assertThat(messageCount("${MessageTable.THREAD_ID} = $groupThreadId AND ${MessageTable.FROM_RECIPIENT_ID} = ${other.toLong()}")).isEqualTo(1)
    assertThat(SignalDatabase.groups.getGroup(group.groupId).get().members.contains(target)).isFalse()
    assertThat(SignalDatabase.groups.getGroup(group.groupId).get().members.contains(deletedContactId())).isFalse()
  }

  @Test
  fun `deleting rebuilds the summary of a chat whose latest message was theirs`() {
    val group = recipients.createGroup(target, other)
    val groupThreadId = SignalDatabase.threads.getOrCreateThreadIdFor(group.recipientId, true)
    insertGroupMessage(from = other, groupId = group.groupId, threadId = groupThreadId, sentTimeMillis = 100, body = "from other")
    insertGroupMessage(from = target, groupId = group.groupId, threadId = groupThreadId, sentTimeMillis = 200, body = "from target")
    SignalDatabase.threads.update(groupThreadId, unarchive = false)
    leave(group.groupId)
    assertThat(snippet(groupThreadId)).isEqualTo("from target")

    delete(target)

    assertThat(snippet(groupThreadId)).isEqualTo("from other")
  }

  @Test
  fun `deleting removes our sessions, identity, sender keys and cds entry for them`() {
    val aci = SignalDatabase.recipients.getRecord(target).aci!!.toString()
    val e164 = "+15555550123"
    SignalDatabase.writableDatabase.update(RecipientTable.TABLE_NAME, contentValuesOf(RecipientTable.E164 to e164), "${RecipientTable.ID} = ?", SqlUtil.buildArgs(target))

    val identities = AppDependencies.protocolStore.aci().identities()
    val db = SignalDatabase.writableDatabase
    db.insert(SessionTable.TABLE_NAME, null, contentValuesOf(SessionTable.ACCOUNT_ID to recipients.selfAci.toString(), SessionTable.ADDRESS to aci, SessionTable.DEVICE to 1, SessionTable.RECORD to byteArrayOf(1)))
    db.insert(SenderKeyTable.TABLE_NAME, null, contentValuesOf(SenderKeyTable.ADDRESS to aci, SenderKeyTable.DEVICE to 1, SenderKeyTable.DISTRIBUTION_ID to "dist", SenderKeyTable.RECORD to byteArrayOf(1), SenderKeyTable.CREATED_AT to 1))
    db.insert(CdsTable.TABLE_NAME, null, contentValuesOf(CdsTable.E164 to e164))
    insert("sender_key_shared", "distribution_id" to "dist", "address" to aci, "device" to 1)

    delete(target)

    assertThat(db.exists(SessionTable.TABLE_NAME).where("${SessionTable.ADDRESS} = ?", aci).run()).isFalse()
    assertThat(db.exists("sender_key_shared").where("address = ?", aci).run()).isFalse()
    assertThat(db.exists(SenderKeyTable.TABLE_NAME).where("${SenderKeyTable.ADDRESS} = ?", aci).run()).isFalse()
    assertThat(db.exists(CdsTable.TABLE_NAME).where("${CdsTable.E164} = ?", e164).run()).isFalse()
    verify { identities.delete(aci) }
    verify { identities.delete(e164) }
  }

  @Test
  fun `deleting also removes what we hold under other forms of their phone number`() {
    val e164 = "+525512345678"
    val variant = "+5215512345678"
    SignalDatabase.writableDatabase.update(RecipientTable.TABLE_NAME, contentValuesOf(RecipientTable.E164 to e164), "${RecipientTable.ID} = ?", SqlUtil.buildArgs(target))

    val identities = AppDependencies.protocolStore.aci().identities()
    val db = SignalDatabase.writableDatabase
    db.insert(SessionTable.TABLE_NAME, null, contentValuesOf(SessionTable.ACCOUNT_ID to recipients.selfAci.toString(), SessionTable.ADDRESS to variant, SessionTable.DEVICE to 1, SessionTable.RECORD to byteArrayOf(1)))
    db.insert(CdsTable.TABLE_NAME, null, contentValuesOf(CdsTable.E164 to variant))

    delete(target)

    assertThat(db.exists(SessionTable.TABLE_NAME).where("${SessionTable.ADDRESS} = ?", variant).run()).isFalse()
    assertThat(db.exists(CdsTable.TABLE_NAME).where("${CdsTable.E164} = ?", variant).run()).isFalse()
    verify { identities.delete(variant) }
  }

  @Test
  fun `deleting removes everything else tied to them instead of remapping it`() {
    val third = recipients.createRecipient("Third Person")
    recipients.insertIncomingMessage(other)
    val messageId = latestMessageId()
    val pollId = insert("poll", "author_id" to third.toLong(), "message_id" to messageId)
    val distributionListId = insert("distribution_list", "name" to "list", "distribution_id" to "dist")
    val notificationProfileId = insert("notification_profile", "name" to "profile", "emoji" to "", "color" to "", "created_at" to 1)
    val collisionId = insert("name_collision", "hash" to "hash")
    insert("name_collision_membership", "collision_id" to collisionId, "recipient_id" to third.toLong())

    for ((index, recipientId) in listOf(target, other).withIndex()) {
      val id = recipientId.toLong()
      insert("reaction", "message_id" to messageId, "author_id" to id, "emoji" to "x", "date_sent" to 1, "date_received" to 1)
      insert("poll", "author_id" to id, "message_id" to messageId)
      insert("poll_vote", "poll_id" to pollId, "voter_id" to id)
      insert("group_receipts", "mms_id" to messageId, "address" to id, "status" to 1, "timestamp" to 1)
      insert("story_sends", "message_id" to messageId, "recipient_id" to id, "sent_timestamp" to 1, "allows_replies" to 1, "distribution_id" to "dist")
      val payloadId = insert("msl_payload", "date_sent" to 1, "content" to byteArrayOf(1), "content_hint" to 0)
      insert("msl_recipient", "payload_id" to payloadId, "recipient_id" to id, "device" to 1)
      insert("pending_retry_receipts", "author" to recipientId.serialize(), "device" to 1, "sent_timestamp" to 1, "received_timestamp" to 1, "thread_id" to 1)
      insert("pending_pni_signature_message", "recipient_id" to id, "sent_timestamp" to 1, "device_id" to 1)
      insert("payments", "uuid" to "payment-$index", "recipient" to id, "amount" to byteArrayOf(1), "fee" to byteArrayOf(1))
      insert("notification_profile_allowed_members", "notification_profile_id" to notificationProfileId, "recipient_id" to id)
      insert("distribution_list_member", "list_id" to distributionListId, "recipient_id" to id)
      insert("name_collision_membership", "collision_id" to collisionId, "recipient_id" to id)
      insert("call", "call_id" to index, "peer" to id, "type" to 0, "direction" to 0, "event" to 0, "timestamp" to 1)
    }

    delete(target)

    val references = listOf(
      "reaction" to "author_id",
      "poll" to "author_id",
      "poll_vote" to "voter_id",
      "group_receipts" to "address",
      "story_sends" to "recipient_id",
      "msl_recipient" to "recipient_id",
      "pending_retry_receipts" to "author",
      "pending_pni_signature_message" to "recipient_id",
      "payments" to "recipient",
      "notification_profile_allowed_members" to "recipient_id",
      "distribution_list_member" to "recipient_id",
      "name_collision_membership" to "recipient_id",
      "call" to "peer"
    )

    for ((table, column) in references) {
      assertThat(count(table, "$column IN (${targetOrDeleted()})"), "$table rows still tied to them").isEqualTo(0)
      assertThat(count(table, "$column = ${other.toLong()}"), "$table rows for someone else").isEqualTo(1)
    }
  }

  @Test
  fun `deleting keeps group calls they rang, now attributed to the deleted contact`() {
    insert("call", "call_id" to 1, "peer" to other.toLong(), "ringer" to target.toLong(), "type" to 0, "direction" to 0, "event" to 0, "timestamp" to 1)

    delete(target)

    assertThat(count("call", "peer = ${other.toLong()} AND ringer = ${deletedContactId().toLong()}")).isEqualTo(1)
  }

  @Test
  fun `deleting removes their chat wallpaper`() {
    every { SignalStore.wallpaper } returns mockk<WallpaperValues> { every { wallpaperUri } returns null }
    val attachmentId = insert("attachment", "message_id" to AttachmentTable.WALLPAPER_MESSAGE_ID, "content_type" to "image/png")
    val uri = PartAuthority.getAttachmentDataUri(AttachmentId(attachmentId)).toString()
    SignalDatabase.writableDatabase.update(
      RecipientTable.TABLE_NAME,
      contentValuesOf(RecipientTable.WALLPAPER to Wallpaper(file_ = Wallpaper.File(uri = uri)).encode(), RecipientTable.WALLPAPER_URI to uri),
      "${RecipientTable.ID} = ?",
      SqlUtil.buildArgs(target)
    )

    delete(target)

    assertThat(SignalDatabase.attachments.getAllWallpapers()).isEmpty()
  }

  @Test
  fun `deleting keeps quotes of them, now attributed to the deleted contact`() {
    recipients.insertIncomingMessage(other)
    val messageId = latestMessageId()
    SignalDatabase.writableDatabase.update(
      MessageTable.TABLE_NAME,
      contentValuesOf(MessageTable.QUOTE_ID to 1L, MessageTable.QUOTE_AUTHOR to target.toLong(), MessageTable.QUOTE_BODY to "quoted"),
      "${MessageTable.ID} = ?",
      SqlUtil.buildArgs(messageId)
    )

    delete(target)

    val deletedContactId = SignalDatabase.recipients.getOrCreateDeletedContactId().toLong()
    assertThat(messageCount("${MessageTable.ID} = $messageId AND ${MessageTable.QUOTE_AUTHOR} = $deletedContactId AND ${MessageTable.QUOTE_BODY} = 'quoted'")).isEqualTo(1)
  }

  @Test
  fun `deleting keeps messages they deleted as an admin, now attributed to the deleted contact`() {
    recipients.insertIncomingMessage(other)
    val messageId = latestMessageId()
    SignalDatabase.writableDatabase.update(
      MessageTable.TABLE_NAME,
      contentValuesOf(MessageTable.DELETED_BY to target.toLong()),
      "${MessageTable.ID} = ?",
      SqlUtil.buildArgs(messageId)
    )

    delete(target)

    val deletedContactId = SignalDatabase.recipients.getOrCreateDeletedContactId().toLong()
    assertThat(messageCount("${MessageTable.ID} = $messageId AND ${MessageTable.DELETED_BY} = $deletedContactId")).isEqualTo(1)
  }

  @Test
  fun `deleting keeps mentions of them, now attributed to the deleted contact`() {
    recipients.insertIncomingMessage(other)
    val messageId = latestMessageId()
    val threadId = SignalDatabase.threads.getThreadIdFor(other)!!
    insert(MentionTable.TABLE_NAME, MentionTable.THREAD_ID to threadId, MentionTable.MESSAGE_ID to messageId, MentionTable.RECIPIENT_ID to target.toLong(), MentionTable.RANGE_START to 0, MentionTable.RANGE_LENGTH to 1)

    delete(target)

    assertThat(count(MentionTable.TABLE_NAME, "${MentionTable.MESSAGE_ID} = $messageId AND ${MentionTable.RECIPIENT_ID} = ${deletedContactId().toLong()}")).isEqualTo(1)
  }

  @Test
  fun `deleting tells linked devices who was deleted`() {
    every { recipients.signalStore.account.isMultiDevice } returns true
    val aci = SignalDatabase.recipients.getRecord(target).aci!!
    val pni = PNI.from(UUID.randomUUID())
    val e164 = "+15555550123"
    SignalDatabase.writableDatabase.update(RecipientTable.TABLE_NAME, contentValuesOf(RecipientTable.E164 to e164, RecipientTable.PNI_COLUMN to pni.toString()), "${RecipientTable.ID} = ?", SqlUtil.buildArgs(target))

    delete(target)

    val syncJob = addedJobs.filterIsInstance<MultiDeviceDeleteContactSyncJob>().single()
    assertThat(SyncMessage.DeleteContact.ADAPTER.decode(syncJob.serialize())).isEqualTo(
      SyncMessage.DeleteContact(serviceId = aci.toByteString())
    )
  }

  @Test
  fun `deleting someone we only know by pni tells linked devices their pni`() {
    every { recipients.signalStore.account.isMultiDevice } returns true
    val pni = PNI.from(UUID.randomUUID())
    val pniOnly = SignalDatabase.recipients.getOrInsertFromServiceId(pni)

    delete(pniOnly)

    val syncJob = addedJobs.filterIsInstance<MultiDeviceDeleteContactSyncJob>().single()
    assertThat(SyncMessage.DeleteContact.ADAPTER.decode(syncJob.serialize())).isEqualTo(
      SyncMessage.DeleteContact(serviceId = pni.toByteString())
    )
  }

  @Test
  fun `deleting does not sync when there are no linked devices`() {
    delete(target)

    assertThat(addedJobs.filterIsInstance<MultiDeviceDeleteContactSyncJob>()).isEmpty()
  }

  @Test
  fun `a delete from a linked device is not synced back`() {
    every { recipients.signalStore.account.isMultiDevice } returns true

    val result = SignalDatabase.writableDatabase.withinTransaction { repository.beginContactDeleteFromSyncMessage(target) }
    finishPendingDeletes()

    assertThat(result).isInstanceOf<DeleteResult.Success>()
    assertThat(SignalDatabase.recipients.getRecord(target).id).isEqualTo(deletedContactId())
    assertThat(addedJobs.filterIsInstance<MultiDeviceDeleteContactSyncJob>()).isEmpty()
  }

  @Test
  fun `deleting takes them out of the stored membership of groups we left`() {
    val group = recipients.createGroup(target, other)
    val identifiers = identifiersOf(target)
    val otherIdentifiers = identifiersOf(other)
    leave(group.groupId)

    delete(target)

    val decryptedGroup = SignalDatabase.groups.getGroup(group.groupId).get().requireV2GroupProperties().decryptedGroup.encode()
    assertThat(decryptedGroup.mentions(identifiers)).isFalse()
    assertThat(decryptedGroup.mentions(otherIdentifiers)).isTrue()
  }

  @Test
  fun `deleting clears the stored state of a group we left when they are in a field we cannot scrub`() {
    val group = recipients.createGroup(other)
    val identifiers = identifiersOf(target)
    val original = SignalDatabase.groups.getGroup(group.groupId).get().requireV2GroupProperties().decryptedGroup
    val withTarget = original.copy(inviteLinkPassword = identifiers.serviceIdBytes.first().toByteString())
    SignalDatabase.writableDatabase.update(GroupTable.TABLE_NAME, contentValuesOf(GroupTable.V2_DECRYPTED_GROUP to withTarget.encode()), "${GroupTable.GROUP_ID} = ?", SqlUtil.buildArgs(group.groupId))
    leave(group.groupId)

    delete(target)

    val decryptedGroup = SignalDatabase.groups.getGroup(group.groupId).get().requireV2GroupProperties().decryptedGroup
    assertThat(decryptedGroup.encode().mentions(identifiers)).isFalse()
    assertThat(decryptedGroup.title).isEqualTo(original.title)
    assertThat(decryptedGroup.revision).isEqualTo(original.revision)
    assertThat(decryptedGroup.members).isEmpty()
  }

  @Test
  fun `deleting removes group updates that name them and keeps the ones that do not`() {
    val group = recipients.createGroup(target, other)
    val groupThreadId = SignalDatabase.threads.getOrCreateThreadIdFor(group.recipientId, true)
    val aboutTarget = insertGroupUpdate(from = other, about = target, groupId = group.groupId, threadId = groupThreadId, sentTimeMillis = 100, inBody = false)
    val legacyAboutTarget = insertGroupUpdate(from = other, about = target, groupId = group.groupId, threadId = groupThreadId, sentTimeMillis = 200, inBody = true)
    val aboutOther = insertGroupUpdate(from = other, about = other, groupId = group.groupId, threadId = groupThreadId, sentTimeMillis = 300, inBody = false)
    leave(group.groupId)

    delete(target)

    assertThat(messageCount("${MessageTable.ID} = $aboutTarget")).isEqualTo(0)
    assertThat(messageCount("${MessageTable.ID} = $legacyAboutTarget")).isEqualTo(0)
    assertThat(messageCount("${MessageTable.ID} = $aboutOther")).isEqualTo(1)
  }

  @Test
  fun `deleting keeps group updates that only list them in a group snapshot and takes them out of it`() {
    val group = recipients.createGroup(target, other)
    val groupThreadId = SignalDatabase.threads.getOrCreateThreadIdFor(group.recipientId, true)
    val identifiers = identifiersOf(target)
    val otherIdentifiers = identifiersOf(other)
    val update = insertGroupUpdate(from = other, about = other, groupId = group.groupId, threadId = groupThreadId, sentTimeMillis = 100, inBody = false, snapshotMembers = listOf(target, other))
    val legacyUpdate = insertGroupUpdate(from = other, about = other, groupId = group.groupId, threadId = groupThreadId, sentTimeMillis = 200, inBody = true, snapshotMembers = listOf(target, other))
    leave(group.groupId)

    delete(target)

    val extras = messageBytes(update, MessageTable.MESSAGE_EXTRAS)
    assertThat(extras.mentions(identifiers)).isFalse()
    assertThat(extras.mentions(otherIdentifiers)).isTrue()

    val body = Base64.decode(String(messageBytes(legacyUpdate, MessageTable.BODY)))
    assertThat(body.mentions(identifiers)).isFalse()
    assertThat(body.mentions(otherIdentifiers)).isTrue()
  }

  @Test
  fun `deleting updates thread snippets that name them as the one who deleted the message`() {
    val group = recipients.createGroup(target, other)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(group.recipientId, true)
    insertGroupMessage(from = other, groupId = group.groupId, threadId = threadId, sentTimeMillis = 100)
    SignalDatabase.messages.markAsRemoteDelete(SignalDatabase.messages.getMessageRecord(latestMessageId()), target)
    leave(group.groupId)
    assertThat(SignalDatabase.threads.getThreadRecord(threadId)!!.snippetExtras?.deletedBy).isEqualTo(target.serialize())

    delete(target)

    assertThat(SignalDatabase.threads.getThreadRecord(threadId)!!.snippetExtras?.deletedBy).isEqualTo(deletedContactId().serialize())
  }

  @Test
  fun `deleting clears thread snippet extras that name them in a field we cannot scrub`() {
    val group = recipients.createGroup(target, other)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(group.recipientId, true)
    insertGroupMessage(from = other, groupId = group.groupId, threadId = threadId, sentTimeMillis = 100)
    leave(group.groupId)
    SignalDatabase.writableDatabase.update(
      ThreadTable.TABLE_NAME,
      contentValuesOf(ThreadTable.SNIPPET_EXTRAS to """{"stickerEmoji":"${target.serialize()}","individualRecipientId":"${other.serialize()}"}"""),
      "${ThreadTable.ID} = ?",
      SqlUtil.buildArgs(threadId)
    )

    delete(target)

    assertThat(SignalDatabase.threads.getThreadRecord(threadId)!!.snippetExtras?.stickerEmoji).isNull()
  }

  @Test
  fun `deleting takes them out of group call participant lists`() {
    val group = recipients.createGroup(target, other)
    val targetUuid = SignalDatabase.recipients.getRecord(target).aci!!.rawUuid
    val otherUuid = SignalDatabase.recipients.getRecord(other).aci!!.rawUuid
    val callMessageId = SignalDatabase.messages.insertGroupCall(
      groupRecipientId = group.recipientId,
      sender = other,
      timestamp = 100,
      eraId = "era",
      joinedUuids = listOf(targetUuid, otherUuid),
      isCallFull = false,
      isIncomingGroupCallRingingOnLocalDevice = false
    )
    leave(group.groupId)

    delete(target)

    val body = SignalDatabase.readableDatabase.query("SELECT ${MessageTable.BODY} FROM ${MessageTable.TABLE_NAME} WHERE ${MessageTable.ID} = ${callMessageId.id}").use {
      it.moveToFirst()
      it.getString(0)
    }
    assertThat(GroupCallUpdateDetailsUtil.parse(body).inCallUuids).isEqualTo(listOf(otherUuid.toString()))
  }

  @Test
  fun `deleting removes a group call that names them in a field we cannot scrub`() {
    val group = recipients.createGroup(target, other)
    val targetUuid = SignalDatabase.recipients.getRecord(target).aci!!.rawUuid
    val otherUuid = SignalDatabase.recipients.getRecord(other).aci!!.rawUuid
    val callMessageId = SignalDatabase.messages.insertGroupCall(
      groupRecipientId = group.recipientId,
      sender = other,
      timestamp = 100,
      eraId = targetUuid.toString(),
      joinedUuids = listOf(otherUuid),
      isCallFull = false,
      isIncomingGroupCallRingingOnLocalDevice = false
    )
    leave(group.groupId)

    delete(target)

    assertThat(messageCount("${MessageTable.ID} = ${callMessageId.id}")).isEqualTo(0)
  }

  @Test
  fun `deleting points mentions of them inside quotes at the deleted contact`() {
    recipients.insertIncomingMessage(other)
    val messageId = latestMessageId()
    val targetAci = SignalDatabase.recipients.getRecord(target).aci!!.toString()
    val otherAci = SignalDatabase.recipients.getRecord(other).aci!!.toString()
    val ranges = BodyRangeList(
      ranges = listOf(
        BodyRangeList.BodyRange(start = 0, length = 3, style = BodyRangeList.BodyRange.Style.BOLD),
        BodyRangeList.BodyRange(start = 0, length = 1, mentionUuid = targetAci),
        BodyRangeList.BodyRange(start = 2, length = 1, mentionUuid = otherAci)
      )
    )
    SignalDatabase.writableDatabase.update(
      MessageTable.TABLE_NAME,
      contentValuesOf(MessageTable.QUOTE_ID to 1L, MessageTable.QUOTE_AUTHOR to other.toLong(), MessageTable.QUOTE_BODY to "\uFFFC \uFFFC", MessageTable.QUOTE_BODY_RANGES to ranges.encode()),
      "${MessageTable.ID} = ?",
      SqlUtil.buildArgs(messageId)
    )

    delete(target)

    val (body, scrubbed) = SignalDatabase.readableDatabase.query("SELECT ${MessageTable.QUOTE_BODY}, ${MessageTable.QUOTE_BODY_RANGES} FROM ${MessageTable.TABLE_NAME} WHERE ${MessageTable.ID} = $messageId").use {
      it.moveToFirst()
      it.getString(0) to BodyRangeList.ADAPTER.decode(it.getBlob(1))
    }
    assertThat(body).isEqualTo("\uFFFC \uFFFC")
    assertThat(scrubbed.ranges).isEqualTo(
      listOf(
        BodyRangeList.BodyRange(start = 0, length = 3, style = BodyRangeList.BodyRange.Style.BOLD),
        BodyRangeList.BodyRange(start = 0, length = 1, mentionUuid = ACI.DELETED_CONTACT.toString()),
        BodyRangeList.BodyRange(start = 2, length = 1, mentionUuid = otherAci)
      )
    )
    assertThat(MentionUtil.bodyRangeListToMentions(scrubbed)).isEqualTo(
      listOf(
        Mention(deletedContactId(), 0, 1),
        Mention(other, 2, 1)
      )
    )
    assertThat(SignalDatabase.recipients.getByAci(ACI.DELETED_CONTACT).get()).isEqualTo(deletedContactId())
  }

  @Test
  fun `deleting removes a message whose quote names them in a field we cannot scrub`() {
    recipients.insertIncomingMessage(other)
    val messageId = latestMessageId()
    val targetAci = SignalDatabase.recipients.getRecord(target).aci!!.toString()
    val ranges = BodyRangeList(ranges = listOf(BodyRangeList.BodyRange(start = 0, length = 1, link = targetAci)))
    SignalDatabase.writableDatabase.update(
      MessageTable.TABLE_NAME,
      contentValuesOf(MessageTable.QUOTE_ID to 1L, MessageTable.QUOTE_AUTHOR to other.toLong(), MessageTable.QUOTE_BODY to "link", MessageTable.QUOTE_BODY_RANGES to ranges.encode()),
      "${MessageTable.ID} = ?",
      SqlUtil.buildArgs(messageId)
    )

    delete(target)

    assertThat(messageCount("${MessageTable.ID} = $messageId")).isEqualTo(0)
  }

  @Test
  fun `deleting points mentions of them inside drafts at the deleted contact`() {
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(other))
    val targetAci = SignalDatabase.recipients.getRecord(target).aci!!.toString()
    val otherAci = SignalDatabase.recipients.getRecord(other).aci!!.toString()
    val ranges = BodyRangeList(
      ranges = listOf(
        BodyRangeList.BodyRange(start = 0, length = 1, mentionUuid = targetAci),
        BodyRangeList.BodyRange(start = 2, length = 1, mentionUuid = otherAci)
      )
    )
    SignalDatabase.drafts.replaceDrafts(
      threadId,
      listOf(
        DraftTable.Draft(DraftTable.Draft.TEXT, "\uFFFC \uFFFC"),
        DraftTable.Draft(DraftTable.Draft.BODY_RANGES, Base64.encodeWithPadding(ranges.encode()))
      )
    )

    delete(target)

    val drafts = SignalDatabase.drafts.getDrafts(threadId)
    val scrubbed = BodyRangeList.ADAPTER.decode(Base64.decodeOrThrow(drafts.getDraftOfType(DraftTable.Draft.BODY_RANGES)!!.value))
    assertThat(scrubbed.ranges.map { it.mentionUuid }).isEqualTo(listOf(ACI.DELETED_CONTACT.toString(), otherAci))
    assertThat(drafts.getDraftOfType(DraftTable.Draft.TEXT)?.value).isEqualTo("\uFFFC \uFFFC")
  }

  @Test
  fun `deleting clears drafts that name them in a field we cannot scrub`() {
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(other))
    val targetAci = SignalDatabase.recipients.getRecord(target).aci!!.toString()
    val ranges = BodyRangeList(ranges = listOf(BodyRangeList.BodyRange(start = 0, length = 1, link = targetAci)))
    SignalDatabase.drafts.replaceDrafts(
      threadId,
      listOf(
        DraftTable.Draft(DraftTable.Draft.TEXT, "link"),
        DraftTable.Draft(DraftTable.Draft.BODY_RANGES, Base64.encodeWithPadding(ranges.encode()))
      )
    )

    delete(target)

    assertThat(SignalDatabase.drafts.getDrafts(threadId)).isEmpty()
  }

  @Test
  fun `the reserved aci resolves to the deleted contact even after a restore dropped its row`() {
    SignalDatabase.writableDatabase.delete(RecipientTable.TABLE_NAME, "${RecipientTable.TYPE} = ?", SqlUtil.buildArgs(RecipientTable.RecipientType.DELETED_CONTACT.id))

    val resolved = RecipientIds.from(ACI.DELETED_CONTACT)

    assertThat(SignalDatabase.recipients.getRecord(resolved).recipientType).isEqualTo(RecipientTable.RecipientType.DELETED_CONTACT)
    assertThat(SignalDatabase.recipients.getByAci(ACI.DELETED_CONTACT).get()).isEqualTo(resolved)
  }

  @Test
  fun `deleting leaves no trace of their identifiers anywhere in the database`() {
    val e164 = "+525512345678"
    val variant = "+5215512345678"
    SignalDatabase.writableDatabase.update(RecipientTable.TABLE_NAME, contentValuesOf(RecipientTable.E164 to e164), "${RecipientTable.ID} = ?", SqlUtil.buildArgs(target))
    val identifiers = identifiersOf(target)
    val aci = SignalDatabase.recipients.getRecord(target).aci!!

    val group = recipients.createGroup(target, other)
    val groupThreadId = SignalDatabase.threads.getOrCreateThreadIdFor(group.recipientId, true)
    recipients.insertIncomingMessage(target)
    recipients.insertOutgoingMessage(target)
    insertGroupMessage(from = target, groupId = group.groupId, threadId = groupThreadId, sentTimeMillis = 100)
    insertGroupUpdate(from = other, about = target, groupId = group.groupId, threadId = groupThreadId, sentTimeMillis = 200, inBody = false)
    insertGroupUpdate(from = other, about = target, groupId = group.groupId, threadId = groupThreadId, sentTimeMillis = 300, inBody = true)
    insertGroupUpdate(from = other, about = other, groupId = group.groupId, threadId = groupThreadId, sentTimeMillis = 310, inBody = false, snapshotMembers = listOf(target, other))
    insertGroupUpdate(from = other, about = other, groupId = group.groupId, threadId = groupThreadId, sentTimeMillis = 320, inBody = true, snapshotMembers = listOf(target, other))
    SignalDatabase.messages.insertGroupCall(group.recipientId, other, 400, "era", listOf(aci.rawUuid), false, false)

    val db = SignalDatabase.writableDatabase
    db.insert(SessionTable.TABLE_NAME, null, contentValuesOf(SessionTable.ACCOUNT_ID to recipients.selfAci.toString(), SessionTable.ADDRESS to aci.toString(), SessionTable.DEVICE to 1, SessionTable.RECORD to byteArrayOf(1)))
    db.insert(SenderKeyTable.TABLE_NAME, null, contentValuesOf(SenderKeyTable.ADDRESS to aci.toString(), SenderKeyTable.DEVICE to 1, SenderKeyTable.DISTRIBUTION_ID to "dist", SenderKeyTable.RECORD to byteArrayOf(1), SenderKeyTable.CREATED_AT to 1))
    db.insert(CdsTable.TABLE_NAME, null, contentValuesOf(CdsTable.E164 to e164))
    db.insert(CdsTable.TABLE_NAME, null, contentValuesOf(CdsTable.E164 to variant))
    db.insert(SessionTable.TABLE_NAME, null, contentValuesOf(SessionTable.ACCOUNT_ID to recipients.selfAci.toString(), SessionTable.ADDRESS to variant, SessionTable.DEVICE to 1, SessionTable.RECORD to byteArrayOf(1)))
    leave(group.groupId)

    assertThat(findTraces(identifiers).isEmpty()).isFalse()

    delete(target)

    assertThat(findTraces(identifiers)).isEqualTo(emptySet<String>())
  }

  @Test
  fun `leaving a group retries network errors`() {
    val group = recipients.createGroup(target, other)
    var attempts = 0
    every { GroupManager.leaveGroup(any(), any(), any()) } answers {
      attempts++
      if (attempts < 3) {
        throw IOException()
      }
    }

    assertThat(leaveGroups(group.recipientId)).isEqualTo(LeaveGroupsResult.Success)
    assertThat(attempts).isEqualTo(3)
  }

  @Test
  fun `leaving a group gives up after three network errors`() {
    val group = recipients.createGroup(target, other)
    every { GroupManager.leaveGroup(any(), any(), any()) } throws IOException()

    assertThat(leaveGroups(group.recipientId)).isEqualTo(LeaveGroupsResult.Failure)
    verify(exactly = 3) { GroupManager.leaveGroup(any(), any(), any()) }
  }

  @Test
  fun `leaving a group does not retry a rejected change`() {
    val group = recipients.createGroup(target, other)
    every { GroupManager.leaveGroup(any(), any(), any()) } throws GroupChangeFailedException()

    assertThat(leaveGroups(group.recipientId)).isEqualTo(LeaveGroupsResult.Failure)
    verify(exactly = 1) { GroupManager.leaveGroup(any(), any(), any()) }
  }

  @Test
  fun `leaving groups keeps going after one fails`() {
    val failingGroup = recipients.createGroup(target, other)
    val otherGroup = recipients.createGroup(target, other)
    every { GroupManager.leaveGroup(any(), failingGroup.groupId, any()) } throws GroupChangeFailedException()
    every { GroupManager.leaveGroup(any(), otherGroup.groupId, any()) } returns Unit

    assertThat(leaveGroups(failingGroup.recipientId, otherGroup.recipientId)).isEqualTo(LeaveGroupsResult.Failure)
    verify(exactly = 1) { GroupManager.leaveGroup(any(), otherGroup.groupId, any()) }
  }

  private fun eligibility(recipientId: RecipientId): DeleteEligibility {
    return runBlocking { repository.getDeleteEligibility(recipientId) }
  }

  private fun delete(recipientId: RecipientId): DeleteResult {
    val result = beginDelete(recipientId)
    finishPendingDeletes()
    return result
  }

  private fun beginDelete(recipientId: RecipientId): DeleteResult {
    return runBlocking { repository.beginContactDelete(recipientId) }
  }

  private fun finishPendingDeletes() {
    val jobs = addedJobs.filterIsInstance<ContactDeleteJob>()
    addedJobs.removeAll(jobs)
    runBlocking(Dispatchers.Default) {
      for (job in jobs) {
        assertThat(job.run().isSuccess).isTrue()
      }
    }
  }

  private fun leaveGroups(vararg groupRecipientIds: RecipientId): LeaveGroupsResult {
    return runBlocking { repository.leaveGroups(groupRecipientIds.toList()) }
  }

  private fun leave(groupId: GroupId) {
    SignalDatabase.groups.setMember(groupId, false)
  }

  private fun deletedContactId(): RecipientId {
    return SignalDatabase.recipients.getOrCreateDeletedContactId()
  }

  private fun targetOrDeleted(): String {
    return "${target.toLong()}, ${deletedContactId().toLong()}"
  }

  private fun insert(table: String, vararg values: Pair<String, Any?>): Long {
    return SignalDatabase.writableDatabase.insert(table, null, contentValuesOf(*values))
  }

  private fun count(table: String, where: String): Int {
    return SignalDatabase.readableDatabase.query("SELECT COUNT(*) FROM $table WHERE $where").use {
      it.moveToFirst()
      it.getInt(0)
    }
  }

  private fun snippet(threadId: Long): String? {
    return SignalDatabase.readableDatabase.query("SELECT ${ThreadTable.SNIPPET} FROM ${ThreadTable.TABLE_NAME} WHERE ${ThreadTable.ID} = $threadId").use {
      it.moveToFirst()
      it.getString(0)
    }
  }

  private fun insertStory(from: RecipientId) {
    SignalDatabase.messages.insertMessageInbox(
      IncomingMessage(
        type = MessageType.NORMAL,
        from = from,
        groupId = null,
        body = "story",
        sentTimeMillis = 300,
        receivedTimeMillis = 300,
        serverTimeMillis = 300,
        isUnidentified = true,
        storyType = StoryType.STORY_WITH_REPLIES
      ),
      SignalDatabase.threads.getOrCreateThreadIdFor(from, false)
    )
  }

  private fun insertGroupMessage(from: RecipientId, groupId: GroupId.V2, threadId: Long, sentTimeMillis: Long, body: String = "hi") {
    SignalDatabase.messages.insertMessageInbox(
      IncomingMessage(
        type = MessageType.NORMAL,
        from = from,
        groupId = groupId,
        body = body,
        sentTimeMillis = sentTimeMillis,
        receivedTimeMillis = sentTimeMillis,
        serverTimeMillis = sentTimeMillis,
        isUnidentified = true
      ),
      threadId
    )
  }

  private fun identifiersOf(id: RecipientId): RecipientIdentifiers {
    val record = SignalDatabase.recipients.getRecord(id)
    return RecipientIdentifiers(record.aci, record.pni, setOfNotNull(record.e164) + record.e164?.let { FuzzyPhoneNumberHelper.getVariants(it) }.orEmpty())
  }

  private fun ByteArray?.mentions(identifiers: RecipientIdentifiers): Boolean {
    val bytes = this?.toByteString() ?: return false
    return identifiers.byteForms.any { bytes.indexOf(it) >= 0 }
  }

  /**
   * Looks through every column of every table for the identifiers, including inside base64 encoded text.
   *
   * @return The `table.column`s they were found in.
   */
  private fun findTraces(identifiers: RecipientIdentifiers): Set<String> {
    val db = SignalDatabase.readableDatabase
    val tables = db.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { cursor ->
      buildList {
        while (cursor.moveToNext()) {
          add(cursor.getString(0))
        }
      }
    }

    val traces = mutableSetOf<String>()
    for (table in tables) {
      db.query("SELECT * FROM $table").use { cursor ->
        while (cursor.moveToNext()) {
          for (column in 0 until cursor.columnCount) {
            val found = when (cursor.getType(column)) {
              Cursor.FIELD_TYPE_BLOB -> {
                cursor.getBlob(column).mentions(identifiers)
              }
              Cursor.FIELD_TYPE_STRING -> {
                val value = cursor.getString(column)
                value.toByteArray().mentions(identifiers) || Base64.decodeOrNull(value).mentions(identifiers)
              }
              else -> {
                false
              }
            }

            if (found) {
              traces += "$table.${cursor.getColumnName(column)}"
            }
          }
        }
      }
    }

    return traces
  }

  /**
   * Inserts a group update from [from] that adds [about] to the group, with its details in the body like older messages or in the extras like newer ones.
   * Older messages also carry full before and after snapshots of the group, which list [snapshotMembers].
   */
  private fun insertGroupUpdate(from: RecipientId, about: RecipientId, groupId: GroupId.V2, threadId: Long, sentTimeMillis: Long, inBody: Boolean, snapshotMembers: List<RecipientId> = emptyList()): Long {
    insertGroupMessage(from, groupId, threadId, sentTimeMillis)
    val messageId = latestMessageId()

    val snapshot = DecryptedGroup(members = snapshotMembers.map { DecryptedMember(aciBytes = SignalDatabase.recipients.getRecord(it).aci!!.toByteString()) })
    val context = DecryptedGroupV2Context(
      change = DecryptedGroupChange(newMembers = listOf(DecryptedMember(aciBytes = SignalDatabase.recipients.getRecord(about).aci!!.toByteString()))),
      groupState = snapshot.takeIf { snapshotMembers.isNotEmpty() },
      previousGroupState = snapshot.takeIf { snapshotMembers.isNotEmpty() }
    )
    val values = if (inBody) {
      contentValuesOf(MessageTable.BODY to Base64.encodeWithPadding(context.encode()))
    } else {
      contentValuesOf(
        MessageTable.BODY to null,
        MessageTable.MESSAGE_EXTRAS to MessageExtras(gv2UpdateDescription = GV2UpdateDescription(gv2ChangeDescription = context)).encode()
      )
    }
    values.put(MessageTable.TYPE, MessageTypes.GROUP_V2_BIT or MessageTypes.GROUP_UPDATE_BIT or MessageTypes.BASE_INBOX_TYPE)

    SignalDatabase.writableDatabase.update(MessageTable.TABLE_NAME, values, "${MessageTable.ID} = ?", SqlUtil.buildArgs(messageId))
    return messageId
  }

  private fun messageBytes(messageId: Long, column: String): ByteArray {
    return SignalDatabase.readableDatabase.query("SELECT CAST($column AS BLOB) FROM ${MessageTable.TABLE_NAME} WHERE ${MessageTable.ID} = $messageId").use {
      assertThat(it.moveToFirst()).isTrue()
      it.getBlob(0)
    }
  }

  private fun latestMessageId(): Long {
    return SignalDatabase.readableDatabase.query("SELECT MAX(${MessageTable.ID}) FROM ${MessageTable.TABLE_NAME}").use {
      it.moveToFirst()
      it.getLong(0)
    }
  }

  private fun messageCount(where: String): Int {
    return SignalDatabase.readableDatabase.query("SELECT COUNT(*) FROM ${MessageTable.TABLE_NAME} WHERE $where").use {
      it.moveToFirst()
      it.getInt(0)
    }
  }
}
