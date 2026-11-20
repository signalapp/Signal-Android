/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.contacts.management

import android.app.Application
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
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.runBlocking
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
import org.signal.core.models.database.AttachmentId
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.groups.GroupChangeFailedException
import org.signal.core.util.readToSingleObject
import org.signal.core.util.requireNonNullString
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository.DeleteEligibility
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository.DeleteResult
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository.LeaveGroupsResult
import org.thoughtcrime.securesms.database.AttachmentTable
import org.thoughtcrime.securesms.database.CdsTable
import org.thoughtcrime.securesms.database.GroupTable
import org.thoughtcrime.securesms.database.MentionTable
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.MessageType
import org.thoughtcrime.securesms.database.RecipientTable
import org.thoughtcrime.securesms.database.SenderKeyTable
import org.thoughtcrime.securesms.database.SessionTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.ThreadTable
import org.thoughtcrime.securesms.database.model.StoryType
import org.thoughtcrime.securesms.database.model.databaseprotos.Wallpaper
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.groups.GroupManager
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.keyvalue.WallpaperValues
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.mms.PartAuthority
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import java.io.IOException
import java.security.SecureRandom

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class ContactsManagementRepositoryTest {

  @get:Rule
  val recipients = RecipientTestRule()

  private val context: Application = ApplicationProvider.getApplicationContext()
  private val repository = ContactsManagementRepository(context)

  private lateinit var target: RecipientId
  private lateinit var other: RecipientId

  @Before
  fun setUp() {
    mockkStatic(GroupManager::class)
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
    SignalDatabase.writableDatabase.execSQL("CREATE TRIGGER fail_remap BEFORE DELETE ON ${RecipientTable.TABLE_NAME} BEGIN SELECT RAISE(ABORT, 'fail'); END")

    assertFailure { delete(target) }
    SignalDatabase.writableDatabase.execSQL("DROP TRIGGER fail_remap")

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
    assertThat(delete(target)).isEqualTo(DeleteResult.Success)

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

    assertThat(delete(target)).isEqualTo(DeleteResult.Success)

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

    assertThat(delete(target)).isEqualTo(DeleteResult.Success)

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
    return runBlocking { repository.deleteContactFromDisk(recipientId) }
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
