package org.thoughtcrime.securesms.notifications.v2

import androidx.annotation.WorkerThread
import org.signal.core.util.CursorUtil
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.NoSuchMessageException
import org.thoughtcrime.securesms.database.RecipientTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.MessageId
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.database.model.ReactionRecord
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.notifications.profiles.NotificationProfile
import org.thoughtcrime.securesms.polls.PollVote
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.util.isStoryReaction

/**
 * Queries the message databases to determine messages that should be in notifications.
 */
object NotificationStateProvider {

  private val TAG = Log.tag(NotificationStateProvider::class.java)

  /**
   * Matches the number of messages NotificationBuilder renders into a single
   * notification. Items beyond this are never displayed, so we avoid hydrating
   * and retaining them when a conversation has a very large unread backlog.
   */
  private const val MAX_NOTIFICATION_ITEMS_PER_CONVERSATION = 25

  @WorkerThread
  fun constructNotificationState(stickyThreads: Map<ConversationId, DefaultMessageNotifier.StickyThread>, notificationProfile: NotificationProfile?): NotificationState {
    val messages: MutableList<NotificationMessage> = mutableListOf()

    val threadRecipients = mutableMapOf<Long, Recipient?>()
    val parentStoryRecords = mutableMapOf<Long, MessageRecord?>()
    val selfRepliedToGroupStories = mutableMapOf<Long, Boolean>()

    SignalDatabase.messages.getMessagesForNotificationState(stickyThreads.values).use { unreadMessages ->
      if (unreadMessages.count == 0) {
        return NotificationState.EMPTY
      }

      MessageTable.mmsReaderFor(unreadMessages).use { reader ->
        var record: MessageRecord? = reader.getNext()
        while (record != null) {
          val threadRecipient: Recipient? = threadRecipients.getOrPut(record.threadId) { SignalDatabase.threads.getRecipientForThreadId(record.threadId) }
          if (threadRecipient != null) {
            val hasUnreadReactions = CursorUtil.requireInt(unreadMessages, MessageTable.REACTIONS_UNREAD) == 1
            val hasUnreadVotes = CursorUtil.requireInt(unreadMessages, MessageTable.VOTES_UNREAD) == 1
            val conversationId = ConversationId.fromMessageRecord(record)

            val parentRecord = conversationId.groupStoryId?.let { groupStoryId ->
              parentStoryRecords.getOrPut(groupStoryId) {
                try {
                  SignalDatabase.messages.getMessageRecord(groupStoryId)
                } catch (e: NoSuchMessageException) {
                  null
                }
              }
            }

            val hasSelfRepliedToGroupStory = conversationId.groupStoryId?.let { groupStoryId ->
              selfRepliedToGroupStories.getOrPut(groupStoryId) {
                SignalDatabase.messages.hasGroupReplyOrReactionInStory(groupStoryId)
              }
            }

            // Attachments and polls are only needed to render an item, so they are
            // loaded later for just the items that survive filtering and capping.

            messages += NotificationMessage(
              messageRecord = record,
              reactions = if (hasUnreadReactions) SignalDatabase.reactions.getReactions(MessageId(record.id)) else emptyList(),
              pollVotes = if (hasUnreadVotes) SignalDatabase.polls.getAllVotes(record.id) else emptyList(),
              threadRecipient = threadRecipient,
              thread = conversationId,
              stickyThread = stickyThreads.containsKey(conversationId),
              isUnreadMessage = CursorUtil.requireInt(unreadMessages, MessageTable.READ) == 0,
              hasUnreadReactions = hasUnreadReactions,
              hasUnreadVotes = hasUnreadVotes,
              lastReactionRead = CursorUtil.requireLong(unreadMessages, MessageTable.REACTIONS_LAST_SEEN),
              lastVoteRead = CursorUtil.requireLong(unreadMessages, MessageTable.VOTES_LAST_SEEN),
              isParentStorySentBySelf = parentRecord?.isOutgoing ?: false,
              hasSelfRepliedToStory = hasSelfRepliedToGroupStory ?: false
            )
          }
          try {
            record = reader.getNext()
          } catch (e: IllegalStateException) {
            // XXX Weird SQLCipher bug that's being investigated
            record = null
            Log.w(TAG, "Failed to read next record!", e)
          }
        }
      }
    }

    val conversations: MutableList<NotificationConversation> = mutableListOf()
    val muteFilteredMessages: MutableList<NotificationState.FilteredMessage> = mutableListOf()
    val profileFilteredMessages: MutableList<NotificationState.FilteredMessage> = mutableListOf()
    val reactionsDisabledFilteredMessages: MutableList<NotificationState.FilteredMessage> = mutableListOf()

    messages.groupBy { it.thread }
      .forEach { (thread, threadMessages) ->
        var pendingItems: MutableList<PendingNotificationItem> = mutableListOf()

        for (notification: NotificationMessage in threadMessages) {
          when (notification.includeMessage(notificationProfile)) {
            MessageInclusion.INCLUDE -> pendingItems.add(PendingNotificationItem(notification))
            MessageInclusion.EXCLUDE -> Unit
            MessageInclusion.MUTE_FILTERED -> muteFilteredMessages += NotificationState.FilteredMessage(notification.messageRecord.id, notification.messageRecord.isMms)
            MessageInclusion.PROFILE_FILTERED -> profileFilteredMessages += NotificationState.FilteredMessage(notification.messageRecord.id, notification.messageRecord.isMms)
            MessageInclusion.REACTIONS_DISABLED_FILTERED -> reactionsDisabledFilteredMessages += NotificationState.FilteredMessage(notification.messageRecord.id, notification.messageRecord.isMms)
          }

          if (notification.hasUnreadReactions) {
            notification.reactions.forEach {
              when (notification.includeReaction(it, notificationProfile)) {
                MessageInclusion.INCLUDE -> pendingItems.add(PendingNotificationItem(notification, reaction = it))
                MessageInclusion.EXCLUDE -> Unit
                MessageInclusion.MUTE_FILTERED -> muteFilteredMessages += NotificationState.FilteredMessage(notification.messageRecord.id, notification.messageRecord.isMms)
                MessageInclusion.PROFILE_FILTERED -> profileFilteredMessages += NotificationState.FilteredMessage(notification.messageRecord.id, notification.messageRecord.isMms)
                MessageInclusion.REACTIONS_DISABLED_FILTERED -> reactionsDisabledFilteredMessages += NotificationState.FilteredMessage(notification.messageRecord.id, notification.messageRecord.isMms)
              }
            }
          }

          if (notification.hasUnreadVotes) {
            notification.pollVotes.forEach {
              when (notification.shouldIncludeVote(it, notificationProfile)) {
                MessageInclusion.INCLUDE -> pendingItems.add(PendingNotificationItem(notification, vote = it))
                MessageInclusion.EXCLUDE -> Unit
                MessageInclusion.MUTE_FILTERED -> muteFilteredMessages += NotificationState.FilteredMessage(notification.messageRecord.id, notification.messageRecord.isMms)
                MessageInclusion.PROFILE_FILTERED -> profileFilteredMessages += NotificationState.FilteredMessage(notification.messageRecord.id, notification.messageRecord.isMms)
                MessageInclusion.REACTIONS_DISABLED_FILTERED -> reactionsDisabledFilteredMessages += NotificationState.FilteredMessage(notification.messageRecord.id, notification.messageRecord.isMms)
              }
            }
          }
        }

        pendingItems.sortBy { it.timestamp }
        if (pendingItems.isNotEmpty() && stickyThreads.containsKey(thread) && !pendingItems.last().isAuthorSelf) {
          val indexOfOldestNonSelfMessage: Int = pendingItems.indexOfLast { it.isAuthorSelf } + 1
          pendingItems = pendingItems.slice(indexOfOldestNonSelfMessage..pendingItems.lastIndex).toMutableList()
        }

        if (pendingItems.isNotEmpty()) {
          val displayedItems = pendingItems.takeLast(MAX_NOTIFICATION_ITEMS_PER_CONVERSATION)
          val hydratedRecords = mutableMapOf<Long, MessageRecord>()
          val notificationItems = displayedItems.map { pending ->
            val record = hydratedRecords.getOrPut(pending.notification.messageRecord.id) {
              hydrateRecord(pending.notification.messageRecord)
            }
            pending.toNotificationItem(record)
          }

          conversations += NotificationConversation(
            recipient = notificationItems[0].threadRecipient,
            thread = thread,
            notificationItems = notificationItems,
            totalMessageCount = pendingItems.size,
            earliestTimestamp = pendingItems.first().timestamp,
            hasNewNotification = pendingItems.any { it.isNewNotification }
          )
        }
      }

    return NotificationState(conversations, muteFilteredMessages, profileFilteredMessages, reactionsDisabledFilteredMessages)
  }

  private fun hydrateRecord(record: MessageRecord): MessageRecord {
    if (record !is MmsMessageRecord) {
      return record
    }

    var hydrated = record
    val attachments = SignalDatabase.attachments.getAttachmentsForMessage(record.id)
    if (attachments.isNotEmpty()) {
      hydrated = hydrated.withAttachments(attachments)
    }
    val poll = SignalDatabase.polls.getPoll(record.id)
    if (poll != null) {
      hydrated = hydrated.withPoll(poll)
    }
    return hydrated
  }

  /**
   * A notification item that has passed inclusion filtering but has not been
   * hydrated or turned into a [NotificationItem] yet. This lets us count and
   * filter a large unread backlog without doing per-message database work for
   * items that will never be displayed.
   */
  private class PendingNotificationItem(
    val notification: NotificationMessage,
    private val reaction: ReactionRecord? = null,
    private val vote: PollVote? = null
  ) {
    val timestamp: Long = reaction?.dateReceived ?: vote?.dateReceived ?: notification.messageRecord.timestamp

    val isAuthorSelf: Boolean = when {
      reaction != null -> reaction.author == Recipient.self().id
      vote != null -> vote.voterId == Recipient.self().id
      else -> notification.messageRecord.fromRecipient.id == Recipient.self().id
    }

    val isNewNotification: Boolean = if (reaction != null || vote != null) {
      timestamp > notification.messageRecord.notifiedTimestamp
    } else {
      notification.messageRecord.notifiedTimestamp == 0L && !notification.messageRecord.isEditMessage
    }

    fun toNotificationItem(record: MessageRecord): NotificationItem {
      return when {
        reaction != null -> ReactionNotification(notification.threadRecipient, record, reaction)
        vote != null -> VoteNotification(notification.threadRecipient, record, vote)
        else -> MessageNotification(notification.threadRecipient, record, notification.isUnreadMessage)
      }
    }
  }

  private data class NotificationMessage(
    val messageRecord: MessageRecord,
    val reactions: List<ReactionRecord>,
    val pollVotes: List<PollVote>,
    val threadRecipient: Recipient,
    val thread: ConversationId,
    val stickyThread: Boolean,
    val isUnreadMessage: Boolean,
    val hasUnreadReactions: Boolean,
    val hasUnreadVotes: Boolean,
    val lastReactionRead: Long,
    val lastVoteRead: Long,
    val isParentStorySentBySelf: Boolean,
    val hasSelfRepliedToStory: Boolean
  ) {
    private val isGroupStoryReply: Boolean = thread.groupStoryId != null
    private val isUnreadIncoming: Boolean = isUnreadMessage && !messageRecord.isOutgoing && !isGroupStoryReply
    private val isUnreadNoteToSelf: Boolean = isUnreadMessage && messageRecord.isOutgoing && threadRecipient.isSelf && !isGroupStoryReply
    private val isIncomingMissedCall: Boolean = !messageRecord.isOutgoing && (messageRecord.isMissedAudioCall || messageRecord.isMissedVideoCall)

    private val isNotifiableGroupStoryMessage: Boolean =
      isUnreadMessage &&
        !messageRecord.isOutgoing &&
        isGroupStoryReply &&
        (isParentStorySentBySelf || messageRecord.hasGroupQuoteOrSelfMention() || (hasSelfRepliedToStory && !messageRecord.isStoryReaction()))

    fun includeMessage(notificationProfile: NotificationProfile?): MessageInclusion {
      return if (isUnreadIncoming || isUnreadNoteToSelf || stickyThread || isNotifiableGroupStoryMessage || isIncomingMissedCall) {
        if (threadRecipient.isMuted && !breaksThroughMute()) {
          MessageInclusion.MUTE_FILTERED
        } else if (notificationProfile != null && !notificationProfile.isRecipientAllowed(threadRecipient.id) && !(notificationProfile.allowAllMentions && messageRecord.hasGroupQuoteOrSelfMention())) {
          MessageInclusion.PROFILE_FILTERED
        } else {
          MessageInclusion.INCLUDE
        }
      } else {
        MessageInclusion.EXCLUDE
      }
    }

    private fun breaksThroughMute(): Boolean {
      return when {
        isIncomingMissedCall -> threadRecipient.callNotificationSetting == RecipientTable.NotificationSetting.ALWAYS_NOTIFY
        messageRecord.hasSelfMention() -> threadRecipient.mentionSetting == RecipientTable.NotificationSetting.ALWAYS_NOTIFY
        messageRecord.isQuoteOfSelf() -> threadRecipient.replyNotificationSetting == RecipientTable.NotificationSetting.ALWAYS_NOTIFY
        else -> false
      }
    }

    private fun MessageRecord.isQuoteOfSelf(): Boolean {
      return this is MmsMessageRecord && quote?.author == Recipient.self().id
    }

    fun includeReaction(reaction: ReactionRecord, notificationProfile: NotificationProfile?): MessageInclusion {
      return if (!SignalStore.settings.reactionNotifications) {
        MessageInclusion.REACTIONS_DISABLED_FILTERED
      } else if (threadRecipient.isMuted) {
        MessageInclusion.MUTE_FILTERED
      } else if (notificationProfile != null && !notificationProfile.isRecipientAllowed(threadRecipient.id)) {
        MessageInclusion.PROFILE_FILTERED
      } else if (reaction.author != Recipient.self().id && messageRecord.isOutgoing && reaction.dateReceived > lastReactionRead) {
        MessageInclusion.INCLUDE
      } else {
        MessageInclusion.EXCLUDE
      }
    }

    fun shouldIncludeVote(vote: PollVote, notificationProfile: NotificationProfile?): MessageInclusion {
      return if (threadRecipient.isMuted) {
        MessageInclusion.MUTE_FILTERED
      } else if (notificationProfile != null && !notificationProfile.isRecipientAllowed(threadRecipient.id)) {
        MessageInclusion.PROFILE_FILTERED
      } else if (vote.voterId != Recipient.self().id && messageRecord.isOutgoing && vote.dateReceived > lastVoteRead) {
        MessageInclusion.INCLUDE
      } else {
        MessageInclusion.EXCLUDE
      }
    }

    private fun MessageRecord.hasGroupQuoteOrSelfMention(): Boolean {
      if (!threadRecipient.isGroup) {
        return false
      }
      return hasSelfMention() || (this is MmsMessageRecord && quote?.author == Recipient.self().id)
    }
  }

  private enum class MessageInclusion {
    INCLUDE,
    EXCLUDE,
    MUTE_FILTERED,
    PROFILE_FILTERED,
    REACTIONS_DISABLED_FILTERED
  }
}
