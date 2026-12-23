package org.thoughtcrime.securesms.database

import org.signal.core.database.update
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.attachments.Attachment
import org.thoughtcrime.securesms.database.model.Mention
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.database.model.ParentStoryId
import org.thoughtcrime.securesms.database.model.StoryType
import org.thoughtcrime.securesms.database.model.databaseprotos.GiftBadge
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.mms.IncomingMessage
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.mms.QuoteModel
import org.thoughtcrime.securesms.recipients.Recipient
import java.util.Optional

/**
 * Helper methods for inserting messages into the message table in tests. Shared by unit and instrumentation tests.
 */
object MessageTestHelper {

  fun insert(
    recipient: Recipient = Recipient.UNKNOWN,
    body: String = "body",
    sentTimeMillis: Long = System.currentTimeMillis(),
    expiresIn: Long = 0,
    viewOnce: Boolean = false,
    distributionType: Int = ThreadTable.DistributionTypes.DEFAULT,
    threadId: Long = SignalDatabase.threads.getOrCreateThreadIdFor(recipient, distributionType),
    storyType: StoryType = StoryType.NONE,
    parentStoryId: ParentStoryId? = null,
    isStoryReaction: Boolean = false,
    giftBadge: GiftBadge? = null,
    secure: Boolean = true,
    quote: QuoteModel? = null
  ): Long {
    val message = OutgoingMessage(
      recipient = recipient,
      body = body,
      timestamp = sentTimeMillis,
      expiresIn = expiresIn,
      viewOnce = viewOnce,
      distributionType = distributionType,
      storyType = storyType,
      parentStoryId = parentStoryId,
      isStoryReaction = isStoryReaction,
      giftBadge = giftBadge,
      isSecure = secure,
      quote = quote
    )

    return insert(
      message = message,
      threadId = threadId
    )
  }

  fun insert(
    message: OutgoingMessage,
    threadId: Long
  ): Long {
    return SignalDatabase.messages.insertMessageOutbox(message, threadId, false, GroupReceiptTable.STATUS_UNKNOWN, null).messageId
  }

  fun insert(
    message: IncomingMessage,
    threadId: Long
  ): Optional<MessageTable.InsertResult> {
    return SignalDatabase.messages.insertMessageInbox(message, threadId)
  }

  fun insertIncoming(
    from: RecipientId,
    sentTimeMillis: Long = System.currentTimeMillis(),
    serverTimeMillis: Long = sentTimeMillis,
    receivedTimeMillis: Long = sentTimeMillis,
    body: String? = null,
    groupId: GroupId? = null,
    threadId: Long = defaultThreadId(from, groupId),
    quote: QuoteModel? = null,
    mentions: List<Mention> = emptyList(),
    attachments: List<Attachment> = emptyList(),
    storyType: StoryType = StoryType.NONE,
    parentStoryId: ParentStoryId? = null,
    expiresIn: Long = 0,
    isUnidentified: Boolean = false
  ): Long {
    return insert(
      message = incoming(
        from = from,
        sentTimeMillis = sentTimeMillis,
        serverTimeMillis = serverTimeMillis,
        receivedTimeMillis = receivedTimeMillis,
        body = body,
        groupId = groupId,
        quote = quote,
        mentions = mentions,
        attachments = attachments,
        storyType = storyType,
        parentStoryId = parentStoryId,
        expiresIn = expiresIn,
        isUnidentified = isUnidentified
      ),
      threadId = threadId
    ).get().messageId
  }

  fun insertIncomingEdit(
    from: RecipientId,
    targetSentTimeMillis: Long,
    sentTimeMillis: Long,
    serverTimeMillis: Long = sentTimeMillis,
    receivedTimeMillis: Long = sentTimeMillis,
    body: String? = "edited at $sentTimeMillis",
    groupId: GroupId? = null,
    quote: QuoteModel? = null,
    attachments: List<Attachment> = emptyList()
  ): Long {
    val target = SignalDatabase.messages.getMessageFor(targetSentTimeMillis, from) as MmsMessageRecord
    val edit = incoming(
      from = from,
      sentTimeMillis = sentTimeMillis,
      serverTimeMillis = serverTimeMillis,
      receivedTimeMillis = receivedTimeMillis,
      body = body,
      groupId = groupId,
      quote = quote,
      attachments = attachments
    )
    return SignalDatabase.messages.insertEditMessageInbox(edit, target).get().messageId
  }

  fun incoming(
    from: RecipientId,
    sentTimeMillis: Long = System.currentTimeMillis(),
    serverTimeMillis: Long = sentTimeMillis,
    receivedTimeMillis: Long = sentTimeMillis,
    body: String? = null,
    groupId: GroupId? = null,
    quote: QuoteModel? = null,
    mentions: List<Mention> = emptyList(),
    attachments: List<Attachment> = emptyList(),
    storyType: StoryType = StoryType.NONE,
    parentStoryId: ParentStoryId? = null,
    expiresIn: Long = 0,
    isUnidentified: Boolean = false
  ): IncomingMessage {
    return IncomingMessage(
      type = MessageType.NORMAL,
      from = from,
      sentTimeMillis = sentTimeMillis,
      serverTimeMillis = serverTimeMillis,
      receivedTimeMillis = receivedTimeMillis,
      groupId = groupId,
      body = body,
      storyType = storyType,
      parentStoryId = parentStoryId,
      expiresIn = expiresIn,
      quote = quote,
      isUnidentified = isUnidentified,
      attachments = attachments,
      mentions = mentions
    )
  }

  fun markRead(messageId: Long) {
    SignalDatabase.writableDatabase
      .update(MessageTable.TABLE_NAME)
      .values(MessageTable.READ to 1)
      .where("${MessageTable.ID} = ?", messageId)
      .run()
  }

  private fun defaultThreadId(from: RecipientId, groupId: GroupId?): Long {
    return if (groupId != null) {
      SignalDatabase.threads.getOrCreateThreadIdFor(SignalDatabase.recipients.getOrInsertFromGroupId(groupId), isGroup = true)
    } else {
      SignalDatabase.threads.getOrCreateThreadIdFor(from, isGroup = false)
    }
  }
}
