/*
 * Copyright 2023 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.text.SpannableStringBuilder
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.drawable.toBitmap
import com.bumptech.glide.RequestManager
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.core.Maybe
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.core.SingleEmitter
import io.reactivex.rxjava3.schedulers.Schedulers
import kotlinx.coroutines.withContext
import org.signal.core.models.database.StickerRecord
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.DrawableUtil
import org.signal.core.util.StreamUtil
import org.signal.core.util.Util
import org.signal.core.util.concurrent.MaybeCompat
import org.signal.core.util.concurrent.SignalDispatchers
import org.signal.core.util.concurrent.SignalExecutors
import org.signal.core.util.dp
import org.signal.core.util.groups.GroupNotAMemberException
import org.signal.core.util.logTime
import org.signal.core.util.logging.Log
import org.signal.paging.PagedData
import org.signal.paging.PagingConfig
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.ShortcutLauncherActivity
import org.thoughtcrime.securesms.attachments.TombstoneAttachment
import org.thoughtcrime.securesms.avatar.fallback.FallbackAvatarDrawable
import org.thoughtcrime.securesms.contactshare.Contact
import org.thoughtcrime.securesms.contactshare.quoteText
import org.thoughtcrime.securesms.contactshare.resolveOrCreateSignalRecipient
import org.thoughtcrime.securesms.conversation.ConversationMessage
import org.thoughtcrime.securesms.conversation.mutiselect.MultiselectPart
import org.thoughtcrime.securesms.conversation.v2.RequestReviewState.GroupReviewState
import org.thoughtcrime.securesms.conversation.v2.RequestReviewState.IndividualReviewState
import org.thoughtcrime.securesms.conversation.v2.data.ConversationDataSource
import org.thoughtcrime.securesms.crypto.ProfileKeyUtil
import org.thoughtcrime.securesms.crypto.ReentrantSessionLock
import org.thoughtcrime.securesms.database.GroupTable
import org.thoughtcrime.securesms.database.IdentityTable.VerifiedStatus
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.RecipientTable
import org.thoughtcrime.securesms.database.RxDatabaseObserver
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.SignalDatabase.Companion.attachments
import org.thoughtcrime.securesms.database.SignalDatabase.Companion.recipients
import org.thoughtcrime.securesms.database.model.GroupRecord
import org.thoughtcrime.securesms.database.model.IdentityRecord
import org.thoughtcrime.securesms.database.model.Mention
import org.thoughtcrime.securesms.database.model.MessageId
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.database.model.ReactionRecord
import org.thoughtcrime.securesms.database.model.databaseprotos.BodyRangeList
import org.thoughtcrime.securesms.database.model.databaseprotos.MessageExtras
import org.thoughtcrime.securesms.database.model.databaseprotos.PinnedMessage
import org.thoughtcrime.securesms.database.model.databaseprotos.PollTerminate
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.dependencies.AppDependencies.databaseObserver
import org.thoughtcrime.securesms.dependencies.AppDependencies.expiringMessageManager
import org.thoughtcrime.securesms.groups.ui.GroupChangeFailureReason
import org.thoughtcrime.securesms.groups.v2.GroupAddMembersResult
import org.thoughtcrime.securesms.groups.v2.GroupManagementRepository
import org.thoughtcrime.securesms.jobs.GroupSendJobHelper
import org.thoughtcrime.securesms.jobs.MultiDeviceViewOnceOpenJob
import org.thoughtcrime.securesms.jobs.UnpinMessageJob
import org.thoughtcrime.securesms.keyboard.KeyboardUtil
import org.thoughtcrime.securesms.keyvalue.SignalStore.Companion.settings
import org.thoughtcrime.securesms.linkpreview.LinkPreview
import org.thoughtcrime.securesms.messagerequests.MessageRequestState
import org.thoughtcrime.securesms.messages.GroupSendUtil
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.mms.PartAuthority
import org.thoughtcrime.securesms.mms.QuoteModel
import org.thoughtcrime.securesms.mms.Slide
import org.thoughtcrime.securesms.mms.SlideDeck
import org.thoughtcrime.securesms.polls.Poll
import org.thoughtcrime.securesms.profiles.spoofing.ReviewRecipient
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.RecipientUtil
import org.thoughtcrime.securesms.sms.MessageSender
import org.thoughtcrime.securesms.sms.MessageSender.PreUploadResult
import org.thoughtcrime.securesms.transport.UndeliverableMessageException
import org.thoughtcrime.securesms.util.AdaptiveBitmapMetrics
import org.thoughtcrime.securesms.util.GroupUtil
import org.thoughtcrime.securesms.util.MediaUtil
import org.thoughtcrime.securesms.util.MessageConstraintsUtil
import org.thoughtcrime.securesms.util.MessageUtil
import org.thoughtcrime.securesms.util.SignalLocalMetrics
import org.thoughtcrime.securesms.util.hasSharedContact
import org.thoughtcrime.securesms.util.hasTextSlide
import org.thoughtcrime.securesms.util.isScheduled
import org.thoughtcrime.securesms.util.isViewOnceMessage
import org.thoughtcrime.securesms.util.requireTextSlide
import org.thoughtcrime.securesms.util.shouldDisplayLinkPreview
import org.whispersystems.signalservice.api.crypto.ContentHint
import org.whispersystems.signalservice.api.messages.SendMessageResult
import org.whispersystems.signalservice.api.messages.SignalServiceDataMessage
import org.whispersystems.signalservice.api.messages.SignalServiceDataMessage.Companion.newBuilder
import java.io.IOException
import java.time.ZoneId
import kotlin.jvm.optionals.getOrNull
import kotlin.math.max
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ConversationRepository(
  private val localContext: Context,
  val isInBubble: Boolean
) {

  companion object {
    private val TAG = Log.tag(ConversationRepository::class.java)
    private val POLL_TERMINATE_TIMEOUT = 6000.milliseconds
  }

  private val applicationContext = localContext.applicationContext
  private val oldConversationRepository = org.thoughtcrime.securesms.conversation.ConversationRepository()

  /**
   * Gets image details for an image sent from the keyboard
   */
  fun getKeyboardImageDetails(uri: Uri): Maybe<KeyboardUtil.ImageDetails> {
    return MaybeCompat.fromCallable {
      KeyboardUtil.getImageDetails(uri)
    }.subscribeOn(Schedulers.io())
  }

  /**
   * Loads the details necessary to display the conversation thread.
   */
  fun getConversationThreadState(threadId: Long, requestedStartPosition: Int): Single<ConversationThreadState> {
    return Single.fromCallable {
      val recipient = SignalDatabase.threads.getRecipientForThreadId(threadId)!!

      SignalLocalMetrics.ConversationOpen.onMetadataLoadStarted()
      val metadata = oldConversationRepository.getConversationData(threadId, recipient, requestedStartPosition)
      SignalLocalMetrics.ConversationOpen.onMetadataLoaded()

      val messageRequestData = metadata.messageRequestData
      val dataSource = ConversationDataSource(
        localContext,
        threadId,
        messageRequestData,
        metadata.showUniversalExpireTimerMessage,
        metadata.threadSize
      )
      val config = PagingConfig.Builder().setPageSize(25)
        .setBufferPages(3)
        .setStartIndex(max(metadata.getStartPosition(), 0))
        .build()

      ConversationThreadState(
        items = PagedData.createForObservable(dataSource, config),
        meta = metadata,
        sharedContactMessages = dataSource.sharedContactMessages
      )
    }.subscribeOn(Schedulers.io())
  }

  fun sendReactionRemoval(messageRecord: MessageRecord, oldRecord: ReactionRecord): Completable {
    return Completable.fromAction {
      MessageSender.sendReactionRemoval(
        applicationContext,
        MessageId(messageRecord.id),
        oldRecord
      )
    }.subscribeOn(Schedulers.io())
  }

  fun sendNewReaction(messageRecord: MessageRecord, emoji: String): Completable {
    return Completable.fromAction {
      MessageSender.sendNewReaction(
        applicationContext,
        MessageId(messageRecord.id),
        emoji
      )
    }.subscribeOn(Schedulers.io())
  }

  fun sendPoll(threadRecipient: Recipient, poll: Poll): Completable {
    return Completable.create { emitter ->

      val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(threadRecipient)
      val message = OutgoingMessage.pollMessage(
        threadRecipient = threadRecipient,
        sentTimeMillis = System.currentTimeMillis(),
        expiresIn = threadRecipient.expiresInSeconds.seconds.inWholeMilliseconds,
        poll = poll.copy(authorId = Recipient.self().id.toLong()),
        question = poll.question
      )

      Log.i(TAG, "Sending poll create to " + message.threadRecipient.id + ", thread: " + threadId)

      MessageSender.sendPollAction(
        AppDependencies.application,
        message,
        threadId,
        MessageSender.SendType.SIGNAL,
        null,
        { emitter.onComplete() }
      )
    }.subscribeOn(Schedulers.io())
  }

  fun endPoll(pollId: Long): Completable {
    return Completable.create { emitter ->
      val poll = SignalDatabase.polls.getPollFromId(pollId)
      val messageRecord = SignalDatabase.messages.getMessageRecord(poll!!.messageId)
      val threadRecipient = SignalDatabase.threads.getRecipientForThreadId(messageRecord.threadId)!!
      val pollSentTimestamp = messageRecord.dateSent

      if (threadRecipient.isPushV2Group && threadRecipient.groupId.getOrNull()?.isV2 != true) {
        Log.w(TAG, "Missing group id")
        emitter.tryOnError(Exception("Poll terminate failed"))
        return@create
      }

      if (threadRecipient.isPushV2Group && !SignalDatabase.groups.isActive(threadRecipient.requireGroupId())) {
        Log.w(TAG, "Cannot end poll in terminated or inactive group")
        emitter.tryOnError(Exception("Poll terminate failed"))
        return@create
      }

      val message = OutgoingMessage.pollTerminateMessage(
        threadRecipient = threadRecipient,
        sentTimeMillis = System.currentTimeMillis(),
        expiresIn = threadRecipient.expiresInSeconds.seconds.inWholeMilliseconds,
        messageExtras = MessageExtras(pollTerminate = PollTerminate(question = poll.question, messageId = poll.messageId, targetTimestamp = pollSentTimestamp))
      )

      Log.i(TAG, "Sending poll terminate to " + message.threadRecipient.id + ", thread: " + messageRecord.threadId)

      val possibleTargets: List<Recipient> = if (threadRecipient.isPushV2Group) {
        SignalDatabase.groups.getGroupMembers(threadRecipient.requireGroupId().requireV2(), GroupTable.MemberSet.FULL_MEMBERS_EXCLUDING_SELF)
          .map { it.resolve() }
          .distinctBy { it.id }
      } else {
        listOf(threadRecipient)
      }
      val isSelf = threadRecipient.isSelf

      val eligibleTargets: List<Recipient> = RecipientUtil.getEligibleForSending(possibleTargets)
      val results = sendEndPoll(threadRecipient, message, eligibleTargets, isSelf, poll.messageId)
      val sendResults = GroupSendJobHelper.getCompletedSends(eligibleTargets, results)

      if (sendResults.completed.isNotEmpty() || possibleTargets.isEmpty()) {
        val allocatedThreadId = SignalDatabase.threads.getOrCreateValidThreadId(threadRecipient, messageRecord.threadId, message.distributionType)
        val outgoingMessage = applyUniversalExpireTimerIfNecessary(applicationContext, threadRecipient, message, allocatedThreadId)
        val insertResult = SignalDatabase.messages.insertMessageOutbox(outgoingMessage, allocatedThreadId, false, null)
        val messageId = insertResult.messageId

        SignalDatabase.threads.update(threadId = allocatedThreadId, unarchive = true, syncThreadDelete = true)
        databaseObserver.notifyMessageUpdateObservers(MessageId(poll.messageId))
        databaseObserver.notifyMessageInsertObservers(messageRecord.threadId, MessageId(messageId))
        if (outgoingMessage.expiresIn > 0) {
          SignalDatabase.messages.markExpireStarted(messageId)
          expiringMessageManager.scheduleDeletion(messageId, true, message.expiresIn)
        }

        if (sendResults.skipped.isNotEmpty()) {
          val messageRecord = SignalDatabase.messages.getMessageRecord(messageId)
          val filterRecipientIds = (sendResults.skipped - sendResults.completed.map { it.id }).toSet()
          Log.i(TAG, "Some recipients skipped when sending end poll. Resending to $filterRecipientIds")
          MessageSender.resendGroupMessage(applicationContext, messageRecord, filterRecipientIds)
        } else {
          SignalDatabase.messages.markAsSent(messageId)
        }
        emitter.onComplete()
      } else {
        emitter.tryOnError(Exception("Poll terminate failed"))
      }
    }.subscribeOn(Schedulers.io())
  }

  @Throws(IOException::class, GroupNotAMemberException::class, UndeliverableMessageException::class)
  fun sendEndPoll(threadRecipient: Recipient, message: OutgoingMessage, destinations: List<Recipient>, isSelf: Boolean, messageId: Long): List<SendMessageResult?> {
    val groupId = if (threadRecipient.isPushV2Group) threadRecipient.requireGroupId().requireV2() else null
    val groupRecord: GroupRecord? = if (threadRecipient.isPushV2Group) SignalDatabase.groups.getGroup(threadRecipient.requireGroupId()).getOrNull() else null

    if (groupRecord != null && groupRecord.isAnnouncementGroup && !groupRecord.isAdmin(Recipient.self())) {
      throw UndeliverableMessageException("Non-admins cannot send messages in announcement groups!")
    }

    val builder = newBuilder()

    if (groupId != null) {
      GroupUtil.setDataMessageGroupContext(AppDependencies.application, builder, groupId)
    }

    val sentTime = System.currentTimeMillis()
    val message = builder
      .withTimestamp(sentTime)
      .withExpiration((message.expiresIn / 1000).toInt())
      .withProfileKey(ProfileKeyUtil.getSelfProfileKey().serialize())
      .withPollTerminate(SignalServiceDataMessage.PollTerminate(message.messageExtras!!.pollTerminate!!.targetTimestamp))
      .build()

    return if (isSelf) {
      listOf(AppDependencies.signalServiceMessageSender.sendSyncMessage(message))
    } else {
      GroupSendUtil.sendResendableDataMessage(
        applicationContext,
        groupId,
        null,
        destinations,
        false,
        ContentHint.RESENDABLE,
        MessageId(messageId),
        message,
        true,
        false,
        null
      ) { System.currentTimeMillis() - sentTime > POLL_TERMINATE_TIMEOUT.inWholeMilliseconds }
    }
  }

  fun getPinnedMessages(threadId: Long): List<MmsMessageRecord> {
    return SignalDatabase.messages.getPinnedMessages(threadId = threadId, orderByPinned = true)
  }

  fun pinMessage(messageRecord: MessageRecord, duration: Duration, threadRecipient: Recipient): Completable {
    return Completable.create { emitter ->
      val isGroup = threadRecipient.isPushV2Group
      if (isGroup && threadRecipient.groupId.getOrNull()?.isV2 != true) {
        emitter.tryOnError(Exception("Pin message failed - missing group id"))
      }

      val message = OutgoingMessage.pinMessage(
        threadRecipient = threadRecipient,
        sentTimeMillis = System.currentTimeMillis(),
        expiresIn = threadRecipient.expiresInSeconds.seconds.inWholeMilliseconds,
        messageExtras = MessageExtras(
          pinnedMessage = PinnedMessage(
            pinnedMessageId = messageRecord.id,
            targetAuthorAci = messageRecord.fromRecipient.requireAci().toByteString(),
            targetTimestamp = messageRecord.dateSent,
            pinDurationInSeconds = if (duration.isInfinite()) MessageTable.PIN_FOREVER else duration.inWholeSeconds
          )
        )
      )

      Log.i(TAG, "Sending pin create to ${message.threadRecipient.id}, thread: ${messageRecord.threadId}")

      val possibleTargets: List<Recipient> = if (isGroup) {
        SignalDatabase.groups.getGroupMembers(threadRecipient.requireGroupId().requireV2(), GroupTable.MemberSet.FULL_MEMBERS_EXCLUDING_SELF).map { it.resolve() }.distinctBy { it.id }
      } else {
        listOf(threadRecipient)
      }

      val includeSelf = threadRecipient.isSelf
      val eligibleTargets = RecipientUtil.getEligibleForSending(possibleTargets)
      val results = PinSendUtil.sendPinMessage(applicationContext, threadRecipient, message, eligibleTargets, includeSelf, messageRecord.id)

      val sendResults = GroupSendJobHelper.getCompletedSends(eligibleTargets, results)

      if (sendResults.completed.isNotEmpty() || possibleTargets.isEmpty()) {
        val allocatedThreadId = SignalDatabase.threads.getOrCreateValidThreadId(threadRecipient, messageRecord.threadId, message.distributionType)
        val outgoingMessage = applyUniversalExpireTimerIfNecessary(applicationContext, threadRecipient, message, allocatedThreadId)
        val insertResult = SignalDatabase.messages.insertMessageOutbox(outgoingMessage, allocatedThreadId, false, null)

        SignalDatabase.threads.update(threadId = allocatedThreadId, unarchive = true, syncThreadDelete = true)
        databaseObserver.notifyConversationListeners(messageRecord.threadId)
        if (outgoingMessage.expiresIn > 0) {
          SignalDatabase.messages.markExpireStarted(insertResult.messageId)
          expiringMessageManager.scheduleDeletion(insertResult.messageId, true, message.expiresIn)
        }

        if (sendResults.skipped.isNotEmpty()) {
          val messageRecord = SignalDatabase.messages.getMessageRecord(insertResult.messageId)
          val filterRecipientIds = (sendResults.skipped - sendResults.completed.map { it.id }).toSet()
          Log.i(TAG, "Some recipients skipped when sending pin message. Resending to $filterRecipientIds")
          MessageSender.resendGroupMessage(applicationContext, messageRecord, filterRecipientIds)
        } else {
          SignalDatabase.messages.markAsSent(insertResult.messageId)
        }
        emitter.onComplete()
      } else {
        emitter.tryOnError(Exception("Pin message failed"))
      }
    }.subscribeOn(Schedulers.io())
  }

  fun unpinMessage(messageId: Long): Completable {
    return Completable.create { emitter ->
      val message = SignalDatabase.messages.getMessageRecordOrNull(messageId)
      if (message == null) {
        emitter.tryOnError(Exception("Unpin message failed - missing message"))
      }

      val threadRecipient = SignalDatabase.threads.getRecipientForThreadId(message!!.threadId)
      if (threadRecipient == null) {
        emitter.tryOnError(Exception("Unpin message failed - missing thread recipient"))
      }

      val isGroup = threadRecipient!!.isPushV2Group
      if (isGroup && threadRecipient.groupId.getOrNull()?.isV2 != true) {
        emitter.tryOnError(Exception("Unpin message failed - missing group id"))
      }

      Log.i(TAG, "Sending unpin message to ${threadRecipient.id}")

      val possibleTargets: List<Recipient> = if (isGroup) {
        SignalDatabase.groups.getGroupMembers(threadRecipient.requireGroupId().requireV2(), GroupTable.MemberSet.FULL_MEMBERS_EXCLUDING_SELF).map { it.resolve() }.distinctBy { it.id }
      } else {
        listOf(threadRecipient)
      }

      val includeSelf = threadRecipient.isSelf
      val eligibleTargets: List<Recipient> = RecipientUtil.getEligibleForSending(possibleTargets)
      val results = PinSendUtil.sendUnpinMessage(applicationContext, threadRecipient, message.fromRecipient.requireServiceId(), message.dateSent, eligibleTargets, includeSelf, messageId)
      val sendResults = GroupSendJobHelper.getCompletedSends(eligibleTargets, results)

      if (sendResults.completed.isNotEmpty() || possibleTargets.isEmpty()) {
        SignalDatabase.messages.unpinMessage(messageId = messageId, threadId = message.threadId)
        databaseObserver.notifyConversationListeners(message.threadId)

        if (sendResults.skipped.isNotEmpty()) {
          val filterRecipientIds = (sendResults.skipped - sendResults.completed.map { it.id }).toSet()
          Log.i(TAG, "Some recipients skipped when sending unpin message. Resending to $filterRecipientIds")
          val unpinJob = UnpinMessageJob.create(messageId = messageId, initialRecipientIds = filterRecipientIds)
          if (unpinJob != null) {
            AppDependencies.jobManager.add(unpinJob)
          }
        }
        emitter.onComplete()
      } else {
        emitter.tryOnError(Exception("Unpin message failed"))
      }
    }.subscribeOn(Schedulers.io())
  }

  fun setMessageStarred(messageId: Long, starred: Boolean): Completable {
    return setMessagesStarred(setOf(messageId), starred)
  }

  fun setMessagesStarred(messageIds: Set<Long>, starred: Boolean): Completable {
    return Completable.fromAction {
      SignalDatabase.messages.setStarred(messageIds, starred)
    }.subscribeOn(Schedulers.io())
  }

  /**
   * Restores a minimal placeholder for each already-deleted outgoing message and sends a remote delete for it.
   */
  suspend fun deleteLocallyDeletedMessagesForEveryone(messages: List<LocallyDeletedMessage>) {
    withContext(SignalDispatchers.Default) {
      val currentTime = System.currentTimeMillis()

      for (message in messages) {
        if (!MessageConstraintsUtil.isValidRemoteDeleteSend(message.dateSent, currentTime)) {
          Log.w(TAG, "Message ${message.messageId} is no longer eligible for a remote delete. Skipping.")
          continue
        }

        val restored = SignalDatabase.messages.restoreDeletedOutgoingMessage(
          messageId = message.messageId,
          threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(message.threadRecipientId)),
          toRecipientId = message.threadRecipientId,
          dateSent = message.dateSent,
          dateReceived = message.dateReceived,
          type = message.type,
          expiresIn = message.expiresIn,
          expireStarted = message.expireStarted,
          expireTimerVersion = message.expireTimerVersion
        )

        if (restored) {
          MessageSender.sendRemoteDelete(message.messageId)
        } else {
          Log.w(TAG, "Failed to restore message ${message.messageId} for a remote delete.")
        }
      }
    }
  }

  private fun applyUniversalExpireTimerIfNecessary(context: Context, recipient: Recipient, outgoingMessage: OutgoingMessage, threadId: Long): OutgoingMessage {
    if (!outgoingMessage.isExpirationUpdate && outgoingMessage.expiresIn == 0L) {
      val expireTimerVersion = RecipientUtil.setAndSendUniversalExpireTimerIfNecessary(context, recipient, threadId)

      if (expireTimerVersion != null) {
        return outgoingMessage.withExpiry(settings.universalExpireTimer.seconds.inWholeMilliseconds, expireTimerVersion)
      }
    }

    return outgoingMessage
  }

  fun sendMessage(
    threadId: Long,
    threadRecipient: Recipient,
    metricId: String?,
    body: String,
    slideDeck: SlideDeck?,
    scheduledDate: Long,
    messageToEdit: MessageId?,
    quote: QuoteModel?,
    mentions: List<Mention>,
    bodyRanges: BodyRangeList?,
    contacts: List<Contact>,
    linkPreviews: List<LinkPreview>,
    preUploadResults: List<PreUploadResult>,
    isViewOnce: Boolean
  ): Completable {
    val sendCompletable = Completable.create { emitter ->
      val splitMessage: MessageUtil.SplitResult = MessageUtil.getSplitMessage(
        applicationContext,
        body
      )

      val outgoingMessageSlideDeck: SlideDeck? = splitMessage.textSlide.map {
        (slideDeck ?: SlideDeck()).apply {
          addSlide(it)
        }
      }.orElse(slideDeck)

      // An unsent scheduled message has no remote message to edit, so it is replaced instead.
      val scheduledMessageToReplace: MmsMessageRecord? = messageToEdit
        ?.let { SignalDatabase.messages.getMessageRecordOrNull(it.id) as? MmsMessageRecord }
        ?.takeIf { it.isScheduled() }

      val message = OutgoingMessage(
        threadRecipient = threadRecipient,
        sentTimeMillis = System.currentTimeMillis(),
        body = if (slideDeck != null) OutgoingMessage.buildMessage(slideDeck, splitMessage.body) else splitMessage.body,
        expiresIn = threadRecipient.expiresInSeconds.seconds.inWholeMilliseconds,
        isUrgent = true,
        isSecure = true,
        bodyRanges = bodyRanges,
        scheduledDate = scheduledMessageToReplace?.scheduledDate ?: scheduledDate,
        outgoingQuote = quote,
        messageToEdit = if (scheduledMessageToReplace == null) messageToEdit?.id ?: 0 else 0,
        mentions = mentions,
        sharedContacts = contacts,
        linkPreviews = linkPreviews,
        attachments = outgoingMessageSlideDeck?.asAttachments() ?: emptyList(),
        isViewOnce = isViewOnce
      )

      if (preUploadResults.isEmpty()) {
        MessageSender.send(
          AppDependencies.application,
          message,
          threadId,
          MessageSender.SendType.SIGNAL,
          metricId
        ) {
          scheduledMessageToReplace?.let { SignalDatabase.messages.deleteScheduledMessage(it.id) }
          emitter.onComplete()
        }
      } else {
        val sendSuccessful = MessageSender.sendPushWithPreUploadedMedia(
          AppDependencies.application,
          message,
          preUploadResults,
          threadId
        ) {
          emitter.onComplete()
        }

        if (!sendSuccessful) {
          emitter.tryOnError(IllegalStateException("Could not send pre-uploaded attachments because they did not exist!"))
        }
      }
    }

    return sendCompletable
      .subscribeOn(Schedulers.io())
  }

  fun setLastVisibleMessageTimestamp(threadId: Long, lastVisibleMessageTimestamp: Long) {
    SignalExecutors.BOUNDED_IO.execute { SignalDatabase.threads.setLastScrolled(threadId, lastVisibleMessageTimestamp) }
  }

  fun markGiftBadgeRevealed(messageId: Long) {
    oldConversationRepository.markGiftBadgeRevealed(messageId)
  }

  /** Without a profile key for the subject this invites rather than adds, see [GroupAddMembersResult.Success.newMembersInvited]. */
  fun addSharedContactToGroup(contact: Contact, groupRecipient: Recipient): Single<GroupAddMembersResult> {
    return Single.create { emitter ->
      val recipientId = contact.resolveOrCreateSignalRecipient()

      if (recipientId == null) {
        Log.w(TAG, "Shared contact does not resolve to a Signal account.")
        emitter.onSuccess(GroupAddMembersResult.Failure(GroupChangeFailureReason.OTHER))
      } else {
        GroupManagementRepository().addMembers(groupRecipient, listOf(recipientId)) { emitter.onSuccess(it) }
      }
    }.subscribeOn(Schedulers.io())
  }

  fun getQuotedMessagePosition(threadId: Long, quoteId: Long, authorId: RecipientId): Single<Int> {
    return Single.fromCallable {
      SignalDatabase.messages.getQuotedMessagePosition(threadId, quoteId, authorId)
    }.subscribeOn(Schedulers.io())
  }

  /**
   * Where a quoted message sits in the chat with [groupRecipientId], or null if that chat or message no longer exists.
   */
  suspend fun getQuotedMessageLocationInGroup(groupRecipientId: RecipientId, quoteId: Long, authorId: RecipientId): QuotedMessageLocation? {
    return withContext(SignalDispatchers.IO) {
      val threadId = SignalDatabase.threads.getThreadIdFor(groupRecipientId) ?: return@withContext null
      val position = SignalDatabase.messages.getQuotedMessagePosition(threadId, quoteId, authorId)

      if (position >= 0) {
        QuotedMessageLocation(threadId, position)
      } else {
        null
      }
    }
  }

  /**
   * Where [messageRecord] sits in its own chat, or null if that chat or message no longer exists.
   */
  suspend fun getMessageLocation(messageRecord: MessageRecord): MessageLocation? {
    return withContext(SignalDispatchers.IO) {
      val recipientId = SignalDatabase.threads.getRecipientIdForThreadId(messageRecord.threadId) ?: return@withContext null
      val position = SignalDatabase.messages.getMessagePositionInConversation(messageRecord.threadId, messageRecord.dateReceived, messageRecord.fromRecipient.id)

      if (position >= 0) {
        MessageLocation(recipientId, messageRecord.threadId, position)
      } else {
        null
      }
    }
  }

  fun getMessageResultPosition(threadId: Long, receivedTimestamp: Long): Single<Int> {
    return Single.fromCallable {
      SignalDatabase.messages.getMessagePositionInConversation(threadId, receivedTimestamp)
    }.subscribeOn(Schedulers.io())
  }

  fun getNextMentionPosition(threadId: Long): Single<Int> {
    return Single.fromCallable {
      val details = SignalDatabase.messages.getOldestUnreadMentionDetails(threadId)
      if (details == null) {
        -1
      } else {
        SignalDatabase.messages.getMessagePositionInConversation(threadId, details.second, details.first)
      }
    }.subscribeOn(Schedulers.io())
  }

  fun getMessagePosition(threadId: Long, messageId: Long): Single<Int> {
    return Single.fromCallable {
      val message = SignalDatabase.messages.getMessageRecord(messageId)
      SignalDatabase.messages.getMessagePositionInConversation(threadId, message.dateReceived, message.fromRecipient.id)
    }.subscribeOn(Schedulers.io())
  }

  fun getMessagePosition(threadId: Long, dateReceived: Long, authorId: RecipientId): Single<Int> {
    return Single.fromCallable {
      SignalDatabase.messages.getMessagePositionInConversation(threadId, dateReceived, authorId)
    }.subscribeOn(Schedulers.io())
  }

  fun getMessageCounts(threadId: Long): Flowable<MessageCounts> {
    return RxDatabaseObserver.conversation(threadId)
      .map { getUnreadCount(threadId) }
      .distinctUntilChanged()
      .map { MessageCounts(it, getUnreadMentionsCount(threadId)) }
  }

  private fun getUnreadCount(threadId: Long): Int {
    return SignalDatabase.messages.getUnreadCount(threadId)
  }

  private fun getUnreadMentionsCount(threadId: Long): Int {
    return SignalDatabase.messages.getUnreadMentionCount(threadId)
  }

  @Suppress("IfThenToElvis")
  fun getIdentityRecords(recipient: Recipient, groupRecord: GroupRecord?): Single<IdentityRecordsState> {
    return Single.fromCallable {
      val recipients = if (groupRecord == null) {
        listOf(recipient)
      } else if (groupRecord.hasV2GroupProperties) {
        groupRecord.requireV2GroupProperties().getMemberRecipients(GroupTable.MemberSet.FULL_MEMBERS_EXCLUDING_SELF)
      } else {
        emptyList()
      }

      val records = AppDependencies.protocolStore.aci().identities().getIdentityRecords(recipients)
      val isVerified = recipient.registered == RecipientTable.RegisteredState.REGISTERED &&
        Recipient.self().isRegistered &&
        records.isVerified &&
        !recipient.isSelf

      IdentityRecordsState(recipient, groupRecord, isVerified, records, isGroup = groupRecord != null)
    }.subscribeOn(Schedulers.io())
  }

  fun resetVerifiedStatusToDefault(unverifiedIdentities: List<IdentityRecord>): Completable {
    return Completable.fromCallable {
      ReentrantSessionLock.INSTANCE.acquire().use {
        val identityStore = AppDependencies.protocolStore.aci().identities()
        for ((recipientId, identityKey) in unverifiedIdentities) {
          identityStore.setVerified(recipientId, identityKey, VerifiedStatus.DEFAULT)
        }
      }
    }.subscribeOn(Schedulers.io())
  }

  fun dismissRequestReviewState(threadRecipientId: RecipientId) {
    SignalExecutors.BOUNDED_IO.execute {
      SignalDatabase.nameCollisions.markCollisionsForThreadRecipientDismissed(threadRecipientId)
    }
  }

  fun getRequestReviewState(recipient: Recipient, group: GroupRecord?, messageRequest: MessageRequestState): Single<RequestReviewState> {
    return Single.fromCallable {
      if (group == null && messageRequest.state != MessageRequestState.State.INDIVIDUAL) {
        return@fromCallable RequestReviewState()
      }

      if (group == null) {
        val recipientsToReview = SignalDatabase.nameCollisions.getCollisionsForThreadRecipientId(recipient.id)
        if (recipientsToReview.isNotEmpty()) {
          return@fromCallable RequestReviewState(
            individualReviewState = IndividualReviewState(
              target = recipient,
              firstDuplicate = recipientsToReview.first().recipient
            )
          )
        }
      }

      if (group != null && group.hasV2GroupProperties) {
        val groupId = group.id.requireV2()
        val duplicateRecipients: List<ReviewRecipient> = SignalDatabase.nameCollisions.getCollisionsForThreadRecipientId(group.recipientId)

        if (duplicateRecipients.isNotEmpty()) {
          return@fromCallable RequestReviewState(
            groupReviewState = GroupReviewState(
              groupId,
              duplicateRecipients[0].recipient,
              duplicateRecipients[1].recipient,
              duplicateRecipients.size
            )
          )
        }
      }

      RequestReviewState()
    }.subscribeOn(Schedulers.io())
  }

  fun getTemporaryViewOnceUri(mmsMessageRecord: MmsMessageRecord): Maybe<Uri> {
    return MaybeCompat.fromCallable {
      Log.i(TAG, "Copying the view-once photo to temp storage and deleting underlying media.")

      try {
        val thumbnailSlide = mmsMessageRecord.slideDeck.thumbnailSlide ?: return@fromCallable null
        val thumbnailUri = thumbnailSlide.uri ?: return@fromCallable null

        val inputStream = PartAuthority.getAttachmentStream(applicationContext, thumbnailUri)
        val tempUri = AppDependencies.blobs.forData(inputStream, thumbnailSlide.fileSize)
          .withMimeType(thumbnailSlide.contentType)
          .createForSingleSessionOnDisk(applicationContext)

        attachments.deleteAttachmentFilesForViewOnceMessage(mmsMessageRecord.id)
        AppDependencies.viewOnceMessageManager.scheduleIfNecessary()
        AppDependencies.jobManager.add(MultiDeviceViewOnceOpenJob(MessageTable.SyncMessageId(mmsMessageRecord.fromRecipient.id, mmsMessageRecord.dateSent)))

        tempUri
      } catch (e: IOException) {
        null
      }
    }.doOnComplete {
      Log.w(TAG, "Failed to open view-once photo. Deleting the attachments for the message just in case.")
      attachments.deleteAttachmentFilesForViewOnceMessage(mmsMessageRecord.id)
    }.subscribeOn(Schedulers.io())
  }

  fun setConversationMuted(recipientId: RecipientId, until: Long) {
    SignalExecutors.BOUNDED_IO.execute { recipients.setMuted(recipientId, until) }
  }

  /**
   * Copies the selected content to the clipboard. Maybe will emit either the copied contents or
   * a complete which means there were no contents to be copied.
   */
  fun copyToClipboard(context: Context, messageParts: Set<MultiselectPart>): Maybe<CharSequence> {
    return Maybe.fromCallable { extractBodies(context, messageParts) }
      .subscribeOn(Schedulers.computation())
      .observeOn(AndroidSchedulers.mainThread())
      .doOnSuccess {
        Util.copyToClipboard(context, it)
      }
  }

  fun resendMessage(messageRecord: MessageRecord): Completable {
    return Completable.fromAction {
      MessageSender.resend(applicationContext, messageRecord)
    }.subscribeOn(Schedulers.io())
  }

  private fun extractBodies(context: Context, messageParts: Set<MultiselectPart>): CharSequence {
    return messageParts
      .asSequence()
      .sortedBy { it.getMessageRecord().dateReceived }
      .map { it.conversationMessage }
      .distinct()
      .mapNotNull { message ->
        if (message.messageRecord.hasTextSlide()) {
          val textSlideUri = message.messageRecord.requireTextSlide().uri
          if (textSlideUri == null) {
            message.getDisplayBody(context)
          } else {
            try {
              PartAuthority.getAttachmentStream(context, textSlideUri).use {
                val body = StreamUtil.readFullyAsString(it)
                ConversationMessage.ConversationMessageFactory.createWithUnresolvedData(context, message.messageRecord, body, message.threadRecipient)
                  .getDisplayBody(context)
              }
            } catch (e: IOException) {
              Log.w(TAG, "failed to read text slide data.")
              null
            }
          }
        } else {
          message.getDisplayBody(context)
        }
      }
      .filterNot(Util::isEmpty)
      .joinTo(buffer = SpannableStringBuilder(), separator = "\n")
  }

  fun getRecipientContactPhotoBitmap(context: Context, requestManager: RequestManager, recipient: Recipient): Single<ShortcutInfoCompat> {
    val fallback = FallbackAvatarDrawable(context, recipient.getFallbackAvatar())

    return Single
      .create { emitter ->
        requestManager
          .asBitmap()
          .load(recipient.contactPhoto)
          .error(fallback)
          .into(ContactPhotoTarget(recipient.id, emitter))
      }
      .flatMap(ContactPhotoResult::transformToFinalBitmap)
      .map(IconCompat::createWithAdaptiveBitmap)
      .map {
        val name = if (recipient.isSelf) context.getString(R.string.note_to_self) else recipient.getDisplayName(context)

        ShortcutInfoCompat.Builder(context, "${recipient.id.serialize()}-${System.currentTimeMillis()}")
          .setShortLabel(name)
          .setIcon(it)
          .setIntent(ShortcutLauncherActivity.createIntent(context, recipient.id))
          .build()
      }
      .subscribeOn(Schedulers.computation())
  }

  fun getSlideDeckAndBodyForReply(context: Context, conversationMessage: ConversationMessage): Pair<SlideDeck, CharSequence> {
    val messageRecord = conversationMessage.messageRecord

    return if (messageRecord.isMms && messageRecord.hasSharedContact()) {
      val contact: Contact = (messageRecord as MmsMessageRecord).sharedContacts.first()

      SlideDeck() to contact.quoteText(context)
    } else if (messageRecord.isMms && messageRecord.shouldDisplayLinkPreview()) {
      val linkPreview = (messageRecord as MmsMessageRecord).linkPreviews.first()
      val slideDeck = SlideDeck()

      linkPreview.thumbnail.ifPresent {
        slideDeck.addSlide(MediaUtil.getSlideForAttachment(it))
      }

      slideDeck to conversationMessage.getDisplayBody(context)
    } else {
      var slideDeck = if (messageRecord.isMms) {
        (messageRecord as MmsMessageRecord).slideDeck
      } else {
        SlideDeck()
      }

      if (messageRecord.isViewOnceMessage()) {
        val attachment = TombstoneAttachment.forQuote()
        slideDeck = SlideDeck()
        slideDeck.addSlide(MediaUtil.getSlideForAttachment(attachment))
      }

      slideDeck to conversationMessage.getDisplayBody(context)
    }
  }

  fun resolveMessageToEdit(conversationMessage: ConversationMessage): Single<ConversationMessage> {
    return oldConversationRepository.resolveMessageToEdit(conversationMessage)
  }

  fun deleteSlideData(slides: List<Slide>) {
    SignalExecutors.BOUNDED_IO.execute {
      slides
        .mapNotNull(Slide::getUri)
        .filter { AppDependencies.blobs.isAuthority(it) }
        .forEach {
          AppDependencies.blobs.delete(applicationContext, it)
        }
    }
  }

  fun updateStickerLastUsedTime(stickerRecord: StickerRecord, timestamp: Duration) {
    SignalExecutors.BOUNDED_IO.execute {
      SignalDatabase.stickers.updateStickerLastUsedTime(stickerRecord.rowId, timestamp.inWholeMilliseconds)
    }
  }

  fun startExpirationTimeout(expirationInfos: List<MessageTable.ExpirationInfo>) {
    SignalDatabase.messages.markExpireStarted(expirationInfos.map { it.id to it.expireStarted })
    AppDependencies.expiringMessageManager.scheduleDeletion(expirationInfos)
  }

  fun getDaysWithMessages(threadId: Long): Single<Set<Long>> {
    return Single
      .fromCallable {
        logTime(TAG, "days-with-messages", decimalPlaces = 1) {
          SignalDatabase.messages.getDaysWithMessages(threadId, ZoneId.systemDefault())
        }
      }
      .subscribeOn(Schedulers.io())
  }

  fun collapseEvents(messageId: Long) {
    SignalDatabase.messages.collapseEvents(messageId)
  }

  fun collapseAllEvents() {
    SignalDatabase.messages.collapseAllEvents()
  }

  fun expandEvents(messageId: Long) {
    SignalDatabase.messages.expandEvents(messageId)
  }

  /**
   * Glide target for a contact photo which expects an error drawable, and publishes
   * the result to the given emitter.
   *
   * The recipient is only used for displaying logging information.
   */
  private class ContactPhotoTarget(
    private val recipientId: RecipientId,
    private val emitter: SingleEmitter<ContactPhotoResult>
  ) : CustomTarget<Bitmap>() {
    override fun onLoadFailed(errorDrawable: Drawable?) {
      requireNotNull(errorDrawable)
      Log.w(TAG, "Utilizing fallback photo for shortcut for recipient $recipientId")
      emitter.onSuccess(ContactPhotoResult.DrawableResult(errorDrawable))
    }

    override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
      emitter.onSuccess(ContactPhotoResult.BitmapResult(resource))
    }

    override fun onLoadCleared(placeholder: Drawable?) = Unit
  }

  /**
   * The result of the Glide load to get a user's contact photo. This can then be transformed into
   * something that the Android system likes via [transformToFinalBitmap]
   */
  private sealed interface ContactPhotoResult {

    companion object {
      private val SHORTCUT_ICON_SIZE = if (Build.VERSION.SDK_INT >= 26) 72.dp else (48 + 16 * 2).dp
    }

    class DrawableResult(private val drawable: Drawable) : ContactPhotoResult {
      override fun transformToFinalBitmap(): Single<Bitmap> {
        return Single.create {
          val bitmap = if (Build.VERSION.SDK_INT <= 25) {
            AdaptiveBitmapMetrics.wrapBitmap(DrawableUtil.toBitmap(drawable, SHORTCUT_ICON_SIZE, SHORTCUT_ICON_SIZE))
          } else {
            AdaptiveBitmapMetrics.wrapBitmap(drawable.toBitmap(SHORTCUT_ICON_SIZE, SHORTCUT_ICON_SIZE))
          }
          it.setCancellable {
            bitmap.recycle()
          }
          it.onSuccess(bitmap)
        }
      }
    }

    class BitmapResult(private val bitmap: Bitmap) : ContactPhotoResult {
      override fun transformToFinalBitmap(): Single<Bitmap> {
        return Single.create {
          val bitmap = AdaptiveBitmapMetrics.wrapBitmap(bitmap)
          it.setCancellable {
            bitmap.recycle()
          }
          it.onSuccess(bitmap)
        }
      }
    }

    fun transformToFinalBitmap(): Single<Bitmap>
  }

  data class MessageCounts(
    val unread: Int,
    val mentions: Int
  )

  data class QuotedMessageLocation(
    val threadId: Long,
    val position: Int
  )

  data class MessageLocation(
    val recipientId: RecipientId,
    val threadId: Long,
    val position: Int
  )
}
