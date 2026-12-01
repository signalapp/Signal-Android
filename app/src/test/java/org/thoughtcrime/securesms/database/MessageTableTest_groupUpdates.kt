package org.thoughtcrime.securesms.database

import android.app.Application
import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isLessThan
import assertk.assertions.isNull
import assertk.assertions.isPresent
import assertk.assertions.isTrue
import io.mockk.every
import okio.ByteString.Companion.toByteString
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.database.update
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.PNI
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.Hex
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroupChange
import org.signal.storageservice.storage.protos.groups.local.DecryptedString
import org.thoughtcrime.securesms.database.MessageTable.InsertResult
import org.thoughtcrime.securesms.database.documents.NetworkFailure
import org.thoughtcrime.securesms.database.model.GroupsV2UpdateMessageConverter
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.database.model.databaseprotos.DecryptedGroupV2Context
import org.thoughtcrime.securesms.database.model.databaseprotos.GV2UpdateDescription
import org.thoughtcrime.securesms.database.model.databaseprotos.MessageExtras
import org.thoughtcrime.securesms.database.model.databaseprotos.addMember
import org.thoughtcrime.securesms.database.model.databaseprotos.addRequestingMember
import org.thoughtcrime.securesms.database.model.databaseprotos.deleteRequestingMember
import org.thoughtcrime.securesms.database.model.databaseprotos.groupChange
import org.thoughtcrime.securesms.database.model.databaseprotos.groupContext
import org.thoughtcrime.securesms.database.model.databaseprotos.member
import org.thoughtcrime.securesms.database.model.databaseprotos.pendingMember
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.groups.stripGroupStateForStorage
import org.thoughtcrime.securesms.isAbsent
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.whispersystems.signalservice.api.push.ServiceIds
import java.util.UUID

@Suppress("ClassName", "TestFunctionName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class MessageTableTest_groupUpdates {

  @get:Rule
  val recipientRule = RecipientTestRule()

  private lateinit var recipients: RecipientTable
  private lateinit var sms: MessageTable

  private val localAci = ACI.from(UUID.randomUUID())
  private val localPni = PNI.from(UUID.randomUUID())

  private var wallClock: Long = 1000

  private lateinit var alice: RecipientId
  private lateinit var bob: RecipientId

  @Before
  fun setUp() {
    recipients = SignalDatabase.recipients
    sms = SignalDatabase.messages

    every { recipientRule.signalStore.account.getServiceIds() } returns ServiceIds(localAci, localPni)

    alice = recipients.getOrInsertFromServiceId(aliceServiceId)
    bob = recipients.getOrInsertFromServiceId(bobServiceId)
  }

  /**
   * Do nothing if no previous messages.
   */
  @Test
  fun noPreviousMessage() {
    val result = sms.collapseJoinRequestEventsIfPossible(
      1,
      groupUpdateMessage(
        sender = alice,
        groupContext = groupContext(masterKey = masterKey) {
          change = groupChange(editor = aliceServiceId) {
            deleteRequestingMember(aliceServiceId)
          }
        }
      )
    )

    assertThat(result, "result is null when not collapsing").isAbsent()
  }

  /**
   * Do nothing if previous message is text.
   */
  @Test
  fun previousTextMesssage() {
    val threadId = sms.insertMessageInbox(smsMessage(sender = alice, body = "What up")).get().threadId

    val result = sms.collapseJoinRequestEventsIfPossible(
      threadId,
      groupUpdateMessage(
        sender = alice,
        groupContext = groupContext(masterKey = masterKey) {
          change = groupChange(editor = aliceServiceId) {
            deleteRequestingMember(aliceServiceId)
          }
        }
      )
    )

    assertThat(result, "result is null when not collapsing").isAbsent()
  }

  /**
   * Do nothing if previous is unrelated group change.
   */
  @Test
  fun previousUnrelatedGroupChange() {
    val threadId = sms.insertMessageInbox(
      groupUpdateMessage(
        sender = alice,
        groupContext = groupContext(masterKey = masterKey) {
          change = groupChange(editor = aliceServiceId) {
            addMember(bobServiceId)
          }
        }
      )
    ).get().threadId

    val result = sms.collapseJoinRequestEventsIfPossible(
      threadId,
      groupUpdateMessage(
        sender = alice,
        groupContext = groupContext(masterKey = masterKey) {
          change = groupChange(editor = aliceServiceId) {
            deleteRequestingMember(aliceServiceId)
          }
        }
      )
    )

    assertThat(result, "result is null when not collapsing").isAbsent()
  }

  /**
   * Do nothing if previous join request is from a different recipient.
   */
  @Test
  fun previousJoinRequestFromADifferentRecipient() {
    val threadId = sms.insertMessageInbox(
      groupUpdateMessage(
        sender = bob,
        groupContext = groupContext(masterKey = masterKey) {
          change = groupChange(editor = bobServiceId) {
            deleteRequestingMember(bobServiceId)
          }
        }
      )
    ).get().threadId

    val result = sms.collapseJoinRequestEventsIfPossible(
      threadId,
      groupUpdateMessage(
        sender = alice,
        groupContext = groupContext(masterKey = masterKey) {
          change = groupChange(editor = aliceServiceId) {
            deleteRequestingMember(aliceServiceId)
          }
        }
      )
    )

    assertThat(result, "result is null when not collapsing").isAbsent()
  }

  /**
   * Collapse if previous is join request from same.
   */
  @Test
  fun previousJoinRequestCollapse() {
    val latestMessage: MessageTable.InsertResult = sms.insertMessageInbox(
      groupUpdateMessage(
        sender = alice,
        groupContext = groupContext(masterKey = masterKey) {
          change = groupChange(editor = aliceServiceId) {
            addRequestingMember(aliceServiceId)
          }
        }
      )
    ).get()

    val result = sms.collapseJoinRequestEventsIfPossible(
      latestMessage.threadId,
      groupUpdateMessage(
        sender = alice,
        groupContext = groupContext(masterKey = masterKey) {
          change = groupChange(editor = aliceServiceId) {
            deleteRequestingMember(aliceServiceId)
          }
        }
      )
    )

    assertThat(result, "result is not null when collapsing")
      .isPresent()
      .given { result: InsertResult ->
        assertThat(result.messageId, "result message id should be same as latest message")
          .isEqualTo(latestMessage.messageId)
      }
  }

  /**
   * Collapse if previous is join request from same, and leave second previous alone if text.
   */
  @Test
  fun previousJoinThenTextCollapse() {
    val secondLatestMessage = sms.insertMessageInbox(smsMessage(sender = alice, body = "What up")).get()

    val latestMessage: MessageTable.InsertResult = sms.insertMessageInbox(
      groupUpdateMessage(
        sender = alice,
        groupContext = groupContext(masterKey = masterKey) {
          change = groupChange(editor = aliceServiceId) {
            addRequestingMember(aliceServiceId)
          }
        }
      )
    ).get()

    assert(secondLatestMessage.threadId == latestMessage.threadId)

    val result = sms.collapseJoinRequestEventsIfPossible(
      latestMessage.threadId,
      groupUpdateMessage(
        sender = alice,
        groupContext = groupContext(masterKey = masterKey) {
          change = groupChange(editor = aliceServiceId) {
            deleteRequestingMember(aliceServiceId)
          }
        }
      )
    )

    assertThat(result, "result is not null when collapsing")
      .isPresent()
      .given { result: InsertResult ->
        assertThat(result.messageId, "result message id should be same as latest message")
          .isEqualTo(latestMessage.messageId)
      }
  }

  /**
   * Collapse "twice" is previous is a join request and second previous is already collapsed join/delete from the same recipient.
   */
  @Test
  fun previousCollapseAndJoinRequestDoubleCollapse() {
    val secondLatestMessage: MessageTable.InsertResult = sms.insertMessageInbox(
      groupUpdateMessage(
        sender = alice,
        groupContext = groupContext(masterKey = masterKey) {
          change = groupChange(editor = aliceServiceId) {
            addRequestingMember(aliceServiceId)
            deleteRequestingMember(aliceServiceId)
          }
        }
      )
    ).get()

    val latestMessage: MessageTable.InsertResult = sms.insertMessageInbox(
      groupUpdateMessage(
        sender = alice,
        groupContext = groupContext(masterKey = masterKey) {
          change = groupChange(editor = aliceServiceId) {
            addRequestingMember(aliceServiceId)
          }
        }
      )
    ).get()

    assert(secondLatestMessage.threadId == latestMessage.threadId)

    val result = sms.collapseJoinRequestEventsIfPossible(
      latestMessage.threadId,
      groupUpdateMessage(
        sender = alice,
        groupContext = groupContext(masterKey = masterKey) {
          change = groupChange(editor = aliceServiceId) {
            deleteRequestingMember(aliceServiceId)
          }
        }
      )
    )

    assertThat(result, "result is not null when collapsing")
      .isPresent()
      .given { result: InsertResult ->
        assertThat(result.messageId, "result message id should be same as second latest message")
          .isEqualTo(secondLatestMessage.messageId)
        assertThat(sms.getMessageRecordOrNull(latestMessage.messageId), "latest message should be deleted").isNull()
      }
  }

  @Test
  fun groupUpdateSortsAboveTriggeringMessage() {
    val receivedTime = 5_000L

    val message = sms.insertMessageInbox(
      IncomingMessage(
        type = MessageType.NORMAL,
        from = alice,
        sentTimeMillis = receivedTime,
        serverTimeMillis = receivedTime,
        receivedTimeMillis = receivedTime,
        body = "What up",
        groupId = groupId,
        isUnidentified = true
      )
    ).get()

    val update = sms.insertMessageInbox(joinUpdateMessage(sentTime = 4_000L, receivedTime = receivedTime)).get()

    val messageRecord = sms.getMessageRecordOrNull(message.messageId)!!
    val updateRecord = sms.getMessageRecordOrNull(update.messageId)!!

    assertThat(updateRecord.dateReceived, "update anchored just before triggering message").isEqualTo(receivedTime - 1)
    assertThat(updateRecord.dateReceived, "update sorts above triggering message").isLessThan(messageRecord.dateReceived)
  }

  @Test
  fun groupUpdateSortsBelowOlderMessages() {
    val olderMessage = sms.insertMessageInbox(
      IncomingMessage(
        type = MessageType.NORMAL,
        from = alice,
        sentTimeMillis = 1_000L,
        serverTimeMillis = 1_000L,
        receivedTimeMillis = 1_000L,
        body = "What up",
        groupId = groupId,
        isUnidentified = true
      )
    ).get()

    val update = sms.insertMessageInbox(joinUpdateMessage(sentTime = 500L, receivedTime = 5_000L)).get()

    val olderRecord = sms.getMessageRecordOrNull(olderMessage.messageId)!!
    val updateRecord = sms.getMessageRecordOrNull(update.messageId)!!

    assertThat(updateRecord.dateReceived, "update sorts below older messages despite older sent time").isGreaterThan(olderRecord.dateReceived)
  }

  @Test
  fun `incoming update stores stripped group state and translated update`() {
    val context = groupContext(masterKey = masterKey) {
      change = groupChange(editor = aliceServiceId) {
        addMember(bobServiceId)
      }
      groupState = fullGroup(revision = 6)
      previousGroupState = fullGroup(revision = 5)
    }

    val messageId = sms.insertMessageInbox(groupUpdateMessage(sender = alice, groupContext = context)).get().messageId

    val stored = sms.getMessageRecord(messageId).messageExtras!!.gv2UpdateDescription!!
    assertThat(stored.gv2ChangeDescription).isEqualTo(context.stripGroupStateForStorage())
    assertThat(stored.groupChangeUpdate).isEqualTo(GroupsV2UpdateMessageConverter.translateDecryptedChange(SignalStore.account.getServiceIds(), context))
  }

  @Test
  fun `outgoing update stores stripped group state and still sends receipts to active pending and removed members`() {
    val context = groupContext(masterKey = masterKey) {
      change = groupChange(editor = localAci) {
        deleteMembers += carolServiceId.toByteString()
      }
      groupState = fullGroup(revision = 6)
      previousGroupState = fullGroup(revision = 5)
    }
    val description = GV2UpdateDescription(
      gv2ChangeDescription = context,
      groupChangeUpdate = GroupsV2UpdateMessageConverter.translateDecryptedChange(SignalStore.account.getServiceIds(), context)
    )
    val groupRecipient = Recipient.resolved(recipients.getOrInsertFromGroupId(groupId))
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(groupRecipient)

    val messageId = sms.insertMessageOutbox(OutgoingMessage.groupUpdateMessage(groupRecipient, description, 2_000L, isSelfGroupAdd = false), threadId).messageId

    val stored = sms.getMessageRecord(messageId).messageExtras!!.gv2UpdateDescription!!
    assertThat(stored.gv2ChangeDescription).isEqualTo(context.stripGroupStateForStorage())
    assertThat(stored.groupChangeUpdate).isEqualTo(description.groupChangeUpdate)

    val receiptRecipients = SignalDatabase.groupReceipts.getGroupReceiptInfo(messageId).map { it.recipientId }
    assertThat(receiptRecipients).containsExactlyInAnyOrder(
      alice,
      bob,
      recipients.getOrInsertFromServiceId(davePni),
      recipients.getOrInsertFromServiceId(carolServiceId)
    )
  }

  @Test
  fun `collapsed join request stores a translated update and stripped group state`() {
    val joinContext = groupContext(masterKey = masterKey) {
      change = groupChange(editor = aliceServiceId) {
        addRequestingMember(aliceServiceId)
        revision = 6
      }
      groupState = fullGroup(revision = 6)
      previousGroupState = fullGroup(revision = 5)
    }
    val latestMessage = sms.insertMessageInbox(groupUpdateMessage(sender = alice, groupContext = joinContext)).get()

    sms.collapseJoinRequestEventsIfPossible(
      latestMessage.threadId,
      groupUpdateMessage(
        sender = alice,
        groupContext = groupContext(masterKey = masterKey) {
          change = groupChange(editor = aliceServiceId) {
            deleteRequestingMember(aliceServiceId)
            revision = 7
          }
        }
      )
    )

    val record = sms.getMessageRecord(latestMessage.messageId)
    val stored = record.messageExtras!!.gv2UpdateDescription!!
    assertThat(stored.gv2ChangeDescription!!.groupState).isEqualTo(DecryptedGroup(revision = 6))
    assertThat(stored.groupChangeUpdate!!.updates.mapNotNull { it.groupSequenceOfRequestsAndCancelsUpdate }.single().count).isEqualTo(1)
    assertThat(record.isCollapsedGroupV2JoinUpdate).isTrue()
  }

  @Test
  fun `invite state is invited when the change invites self by aci`() {
    val state = inviteStateFor {
      newPendingMembers += pendingMember(localAci)
    }

    assertThat(state?.isInvited).isEqualTo(true)
    assertThat(state?.addedOrInvitedBy).isEqualTo(aliceServiceId)
  }

  @Test
  fun `invite state is invited when the change invites self by pni`() {
    val state = inviteStateFor {
      newPendingMembers += pendingMember(localPni)
    }

    assertThat(state?.isInvited).isEqualTo(true)
    assertThat(state?.addedOrInvitedBy).isEqualTo(aliceServiceId)
  }

  @Test
  fun `invite state is added when the change adds self`() {
    val state = inviteStateFor {
      addMember(localAci)
    }

    assertThat(state?.isInvited).isEqualTo(false)
    assertThat(state?.addedOrInvitedBy).isEqualTo(aliceServiceId)
  }

  @Test
  fun `invite state falls back to stored group state on legacy messages`() {
    val legacyContext = groupContext(masterKey = masterKey) {
      change = groupChange(editor = aliceServiceId) {
        newTitle = DecryptedString(value_ = "New title")
        revision = 6
      }
      groupState = DecryptedGroup(revision = 6, pendingMembers = listOf(pendingMember(localAci)))
    }
    val messageId = sms.insertMessageInbox(groupUpdateMessage(sender = alice, groupContext = legacyContext)).get().messageId
    SignalDatabase.writableDatabase.update(MessageTable.TABLE_NAME)
      .values(MessageTable.MESSAGE_EXTRAS to MessageExtras(gv2UpdateDescription = GV2UpdateDescription(gv2ChangeDescription = legacyContext)).encode())
      .where("${MessageTable.ID} = ?", messageId)
      .run()

    val state = sms.getMessageRecord(messageId).gv2AddInviteState

    assertThat(state?.isInvited).isEqualTo(true)
  }

  private fun inviteStateFor(changeInit: DecryptedGroupChange.Builder.() -> Unit): MessageRecord.InviteAddState? {
    val context = groupContext(masterKey = masterKey) {
      change = groupChange(editor = aliceServiceId) {
        changeInit()
        revision = 6
      }
      groupState = DecryptedGroup(revision = 6)
    }

    val messageId = sms.insertMessageInbox(groupUpdateMessage(sender = alice, groupContext = context)).get().messageId
    return sms.getMessageRecord(messageId).gv2AddInviteState
  }

  private fun fullGroup(revision: Int): DecryptedGroup {
    return DecryptedGroup(
      title = "Secret club",
      revision = revision,
      avatar = "avatar-cdn-key",
      description = "Members only",
      inviteLinkPassword = byteArrayOf(1, 2, 3).toByteString(),
      members = listOf(member(aliceServiceId).copy(profileKey = byteArrayOf(9, 9).toByteString()), member(bobServiceId)),
      pendingMembers = listOf(pendingMember(davePni))
    )
  }

  @Test
  fun `outgoing group update retains network failures`() {
    val updateContext = groupContext(masterKey = masterKey) {
      change = groupChange(editor = localAci) {
        addMember(bobServiceId)
      }
    }

    val updateDescription = GV2UpdateDescription(
      gv2ChangeDescription = updateContext,
      groupChangeUpdate = GroupsV2UpdateMessageConverter.translateDecryptedChangeUpdate(SignalStore.account.getServiceIds(), updateContext)
    )

    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(alice, false, ThreadTable.DistributionTypes.DEFAULT)
    val outgoing = OutgoingMessage.groupUpdateMessage(Recipient.resolved(alice), updateDescription, 1_000L, false)
    val messageId = sms.insertMessageOutbox(outgoing, threadId).messageId

    assertThat(sms.getOutgoingMessage(messageId).isGroupUpdate, "is a group update").isEqualTo(true)
    assertThat(sms.getOutgoingMessage(messageId).networkFailures, "no failures initially").isEqualTo(emptySet())

    val failures = setOf(NetworkFailure(bob))
    sms.setNetworkFailures(messageId, failures)

    assertThat(sms.getOutgoingMessage(messageId).networkFailures, "failures are retained").isEqualTo(failures)
  }

  private fun joinUpdateMessage(sentTime: Long, receivedTime: Long): IncomingMessage {
    val updateContext = groupContext(masterKey = masterKey) {
      change = groupChange(editor = aliceServiceId) {
        addMember(bobServiceId)
      }
    }

    val updateDescription = GV2UpdateDescription(
      gv2ChangeDescription = updateContext,
      groupChangeUpdate = GroupsV2UpdateMessageConverter.translateDecryptedChangeUpdate(SignalStore.account.getServiceIds(), updateContext)
    )

    return IncomingMessage.groupUpdate(
      from = alice,
      timestamp = sentTime,
      groupId = groupId,
      update = updateDescription,
      isNotifiable = true,
      serverGuid = null,
      receivedTime = receivedTime
    )
  }

  private fun smsMessage(sender: RecipientId, body: String? = ""): IncomingMessage {
    wallClock++
    return IncomingMessage(
      type = MessageType.NORMAL,
      from = sender,
      sentTimeMillis = wallClock,
      serverTimeMillis = wallClock,
      receivedTimeMillis = wallClock,
      body = body,
      groupId = groupId,
      isUnidentified = true
    )
  }

  private fun groupUpdateMessage(sender: RecipientId, groupContext: DecryptedGroupV2Context): IncomingMessage {
    wallClock++

    val updateDescription = GV2UpdateDescription(
      gv2ChangeDescription = groupContext,
      groupChangeUpdate = GroupsV2UpdateMessageConverter.translateDecryptedChangeUpdate(SignalStore.account.getServiceIds(), groupContext)
    )

    return IncomingMessage.groupUpdate(
      from = sender,
      timestamp = wallClock,
      groupId = groupId,
      update = updateDescription,
      isNotifiable = false,
      serverGuid = null
    )
  }

  companion object {
    private val aliceServiceId: ACI = ACI.from(UUID.fromString("3436efbe-5a76-47fa-a98a-7e72c948a82e"))
    private val bobServiceId: ACI = ACI.from(UUID.fromString("8de7f691-0b60-4a68-9cd9-ed2f8453f9ed"))
    private val carolServiceId: ACI = ACI.from(UUID.fromString("0b4a1c5e-79e5-4c5f-9f1f-2d1c3f9b8a77"))
    private val davePni: PNI = PNI.from(UUID.fromString("5c1f6a2e-3b8d-4e1a-a7c9-6d2e8f4b1c03"))

    private val masterKey = GroupMasterKey(Hex.fromStringCondensed("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"))
    private val groupId = GroupId.v2(masterKey)
  }
}
