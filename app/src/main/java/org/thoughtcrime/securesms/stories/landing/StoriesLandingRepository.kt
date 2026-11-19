package org.thoughtcrime.securesms.stories.landing

import android.content.Context
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.schedulers.Schedulers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.rx3.asFlow
import kotlinx.coroutines.withContext
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.concurrent.SignalDispatchers
import org.signal.core.util.concurrent.SignalExecutors
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.conversation.ConversationMessage
import org.thoughtcrime.securesms.database.DatabaseObserver
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.NoSuchMessageException
import org.thoughtcrime.securesms.database.RxDatabaseObserver
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.DistributionListId
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.database.model.StoryResult
import org.thoughtcrime.securesms.database.model.StoryViewState
import org.thoughtcrime.securesms.database.withAttachments
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobs.MultiDeviceReadUpdateJob
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.RecipientForeverObserver
import org.thoughtcrime.securesms.sms.MessageSender
import org.thoughtcrime.securesms.stories.StoryTextPostModel
import org.thoughtcrime.securesms.stories.landing.StoriesLandingState.StoryRow
import org.thoughtcrime.securesms.stories.landing.StoriesLandingState.Thumbnail

object StoriesLandingRepository {

  private val TAG = Log.tag(StoriesLandingRepository::class)

  private val context: Context
    get() = AppDependencies.application

  /**
   * Every recipient with an active story, in display order.
   */
  fun getStories(): Flow<List<StoryRow>> {
    return getStoryData()
      .asFlow()
      .map { items -> items.sorted().map { it.toStoryRow() } }
      .flowOn(SignalDispatchers.Default)
  }

  fun getSelfRecipientId(): RecipientId = Recipient.self().id

  suspend fun getMessageRecord(messageId: Long): MessageRecord? {
    return withContext(SignalDispatchers.Default) {
      try {
        SignalDatabase.messages.getMessageRecord(messageId).withAttachments()
      } catch (e: NoSuchMessageException) {
        Log.w(TAG, "Story $messageId no longer exists.", e)
        null
      }
    }
  }

  suspend fun getConversationMessage(messageId: Long, storyRecipientId: RecipientId): ConversationMessage? {
    val record = getMessageRecord(messageId) ?: return null
    return withContext(SignalDispatchers.Default) {
      ConversationMessage.ConversationMessageFactory.createWithUnresolvedData(context, record, Recipient.resolved(storyRecipientId))
    }
  }

  suspend fun resend(record: MessageRecord) {
    withContext(SignalDispatchers.Default) {
      MessageSender.resend(context, record)
    }
  }

  suspend fun setHideStory(recipientId: RecipientId, hideStory: Boolean) {
    withContext(SignalDispatchers.Default) {
      SignalDatabase.recipients.setHideStory(recipientId, hideStory)
    }
  }

  fun scheduleStoryExpiration() {
    AppDependencies.expireStoriesManager.scheduleIfNecessary()
  }

  /**
   * Marks all stories as "seen" by the user (marking them as read in the database)
   */
  fun markStoriesRead() {
    SignalExecutors.BOUNDED_IO.execute {
      val messageInfos: List<MessageTable.MarkedMessageInfo> = SignalDatabase.messages.markAllIncomingStoriesRead()
      val releaseThread: Long? = SignalStore.releaseChannel.releaseChannelRecipientId?.let { SignalDatabase.threads.getThreadIdIfExistsFor(it) }

      MultiDeviceReadUpdateJob.enqueue(messageInfos.filter { it.threadId == releaseThread }.map { it.syncMessageId })
    }
  }

  /**
   * Marks all failed stories as "notified" by the user (marking them as notified in the database)
   */
  fun markFailedStoriesNotified() {
    SignalExecutors.BOUNDED_IO.execute {
      SignalDatabase.messages.markAllFailedStoriesNotified()
    }
  }

  @Suppress("UsePropertyAccessSyntax")
  private fun getStoryData(): Observable<List<StoriesLandingItemData>> {
    val storyRecipients: Observable<Map<Recipient, List<StoryResult>>> = RxDatabaseObserver
      .conversationList
      .toObservable()
      .map {
        val myStoriesId = SignalDatabase.recipients.getOrInsertFromDistributionListId(DistributionListId.MY_STORY)
        val myStories = Recipient.resolved(myStoriesId)

        val stories = SignalDatabase.messages.getOrderedStoryRecipientsAndIds(false)
        val mapping: MutableMap<Recipient, List<StoryResult>> = mutableMapOf()

        stories.forEach {
          val recipient = Recipient.resolved(it.recipientId)
          if (recipient.isDistributionList || (it.isOutgoing && !recipient.isInactiveGroup)) {
            val list = mapping[myStories] ?: emptyList()
            mapping[myStories] = list + it
          }

          if (!recipient.isDistributionList && !recipient.isBlocked && !recipient.isInactiveGroup) {
            val list = mapping[recipient] ?: emptyList()
            mapping[recipient] = list + it
          }
        }

        mapping
      }

    return storyRecipients.switchMap { map ->
      val observables = map.map { (recipient, results) ->
        val messages = results
          .sortedBy { it.messageSentTimestamp }
          .reversed()
          .take(if (recipient.isMyStory) 2 else 1)
          .mapNotNull {
            try {
              SignalDatabase.messages.getMessageRecord(it.messageId).withAttachments()
            } catch (e: NoSuchMessageException) {
              Log.w(TAG, "Failed to find message record ${it.messageId} sent at ${it.messageSentTimestamp} for story.", e)
              null
            }
          }

        var sendingCount: Long = 0
        var failureCount: Long = 0

        if (recipient.isMyStory) {
          SignalDatabase.messages.getMessages(results.map { it.messageId }).use { reader ->
            var messageRecord: MessageRecord? = reader.getNext()
            while (messageRecord != null) {
              if (messageRecord.isOutgoing && (messageRecord.isPending || messageRecord.isMediaPending)) {
                sendingCount++
              } else if (messageRecord.isFailed) {
                failureCount++
              }

              messageRecord = reader.getNext()
            }
          }
        }

        if (messages.isNotEmpty()) {
          createStoriesLandingItemData(recipient, messages, sendingCount, failureCount)
        } else {
          Observable.empty()
        }
      }

      if (observables.isEmpty()) {
        Observable.just(emptyList())
      } else {
        Observable.combineLatest(observables) {
          it.filterIsInstance<StoriesLandingItemData>()
        }
      }
    }.subscribeOn(Schedulers.io())
  }

  private fun createStoriesLandingItemData(sender: Recipient, messageRecords: List<MessageRecord>, sendingCount: Long, failureCount: Long): Observable<StoriesLandingItemData> {
    val itemDataObservable = Observable.create<StoriesLandingItemData> { emitter ->
      fun refresh(sender: Recipient) {
        val primaryIndex = messageRecords.indexOfFirst { !it.isOutgoing && !it.isViewed }.takeIf { it > -1 } ?: 0
        val itemData = StoriesLandingItemData(
          storyRecipient = sender,
          storyViewState = StoryViewState.NONE,
          hasReplies = messageRecords.any { SignalDatabase.messages.getNumberOfStoryReplies(it.id) > 0 },
          hasRepliesFromSelf = messageRecords.any { SignalDatabase.messages.hasSelfReplyInStory(it.id) },
          isHidden = sender.shouldHideStory,
          primaryStory = ConversationMessage.ConversationMessageFactory.createWithUnresolvedData(context, messageRecords[primaryIndex], sender),
          secondaryStory = if (sender.isMyStory) {
            messageRecords.drop(1).firstOrNull()?.let {
              ConversationMessage.ConversationMessageFactory.createWithUnresolvedData(context, it, sender)
            }
          } else {
            null
          },
          sendingCount = sendingCount,
          failureCount = failureCount
        )

        emitter.onNext(itemData)
      }

      val newRepliesObserver = DatabaseObserver.Observer {
        Recipient.live(sender.id).refresh()
      }

      val recipientChangedObserver = RecipientForeverObserver {
        refresh(it)
      }

      AppDependencies.databaseObserver.registerConversationObserver(messageRecords.first().threadId, newRepliesObserver)
      val liveRecipient = Recipient.live(sender.id)
      liveRecipient.observeForever(recipientChangedObserver)

      emitter.setCancellable {
        AppDependencies.databaseObserver.unregisterObserver(newRepliesObserver)
        liveRecipient.removeForeverObserver(recipientChangedObserver)
      }

      refresh(sender)
    }

    val storyViewedStateObservable = StoryViewState.getForRecipientId(if (sender.isMyStory) Recipient.self().id else sender.id)

    return Observable.combineLatest(itemDataObservable, storyViewedStateObservable) { data, state ->
      data.copy(storyViewState = state)
    }
  }

  private fun StoriesLandingItemData.toStoryRow(): StoryRow {
    val record = primaryStory.messageRecord

    return StoryRow(
      recipientId = storyRecipient.id,
      avatarRecipientId = if (storyRecipient.isMyStory) Recipient.self().id else storyRecipient.id,
      name = storyRecipient.getDisplayName(context),
      shortName = storyRecipient.getShortDisplayName(context),
      senderName = individualRecipient.getDisplayName(context),
      badge = if (storyRecipient.isMyStory) null else storyRecipient.featuredBadge,
      kind = when {
        storyRecipient.isMyStory -> StoryRow.Kind.MY_STORY
        storyRecipient.isGroup -> StoryRow.Kind.GROUP
        storyRecipient.isReleaseNotes -> StoryRow.Kind.RELEASE_NOTES
        else -> StoryRow.Kind.INDIVIDUAL
      },
      viewState = storyViewState,
      isHidden = isHidden,
      hasReplies = hasReplies,
      hasRepliesFromSelf = hasRepliesFromSelf,
      sendingCount = sendingCount,
      failureCount = failureCount,
      primaryStory = StoriesLandingState.Story(
        messageId = record.id,
        dateSent = dateInMilliseconds,
        thumbnail = record.toThumbnail(includeBlur = true),
        isOutgoing = record.isOutgoing,
        isPending = record.isPending || record.isMediaPending,
        isFailed = record.isFailed,
        isIdentityMismatchFailure = record.isIdentityMismatchFailure
      ),
      secondaryThumbnail = secondaryStory?.messageRecord?.toThumbnail(includeBlur = false)
    )
  }

  private fun MessageRecord.toThumbnail(includeBlur: Boolean): Thumbnail? {
    val record = this as? MmsMessageRecord ?: return null
    if (record.storyType.isTextStory) {
      return Thumbnail.Text(StoryTextPostModel.parseFrom(record))
    }

    val uri = record.slideDeck.thumbnailSlide?.uri
    val blur = if (includeBlur) record.slideDeck.thumbnailSlide?.placeholderBlur else null
    if (uri == null && blur == null) {
      Log.w(TAG, "Story[$dateSent] has no thumbnail${if (includeBlur) " and no blur" else ""}!")
      return null
    }

    return Thumbnail.Media(uri = uri, blur = blur)
  }
}
