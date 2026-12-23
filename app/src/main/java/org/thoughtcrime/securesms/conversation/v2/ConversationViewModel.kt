/*
 * Copyright 2023 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import android.content.Context
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bumptech.glide.RequestManager
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.core.BackpressureStrategy
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.core.Maybe
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.core.Observer
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.kotlin.addTo
import io.reactivex.rxjava3.kotlin.plusAssign
import io.reactivex.rxjava3.kotlin.subscribeBy
import io.reactivex.rxjava3.schedulers.Schedulers
import io.reactivex.rxjava3.subjects.BehaviorSubject
import io.reactivex.rxjava3.subjects.PublishSubject
import io.reactivex.rxjava3.subjects.Subject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.rx3.asFlow
import kotlinx.coroutines.withContext
import org.signal.core.models.ServiceId
import org.signal.core.models.database.StickerRecord
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.concurrent.SignalDispatchers
import org.signal.core.util.logging.Log
import org.signal.core.util.orNull
import org.signal.paging.ProxyPagingController
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.banner.Banner
import org.thoughtcrime.securesms.banner.banners.BubbleOptOutBanner
import org.thoughtcrime.securesms.banner.banners.GroupsV1MigrationSuggestionsBanner
import org.thoughtcrime.securesms.banner.banners.OutdatedBuildBanner
import org.thoughtcrime.securesms.banner.banners.PendingGroupJoinRequestsBanner
import org.thoughtcrime.securesms.banner.banners.ServiceOutageBanner
import org.thoughtcrime.securesms.banner.banners.UnauthorizedBanner
import org.thoughtcrime.securesms.contactshare.Contact
import org.thoughtcrime.securesms.conversation.ConversationMessage
import org.thoughtcrime.securesms.conversation.ScheduledMessagesRepository
import org.thoughtcrime.securesms.conversation.mutiselect.MultiselectPart
import org.thoughtcrime.securesms.conversation.plaintext.PlaintextExportRepository
import org.thoughtcrime.securesms.conversation.v2.data.ConversationElementKey
import org.thoughtcrime.securesms.conversation.v2.items.ChatColorsDrawable
import org.thoughtcrime.securesms.database.DatabaseObserver
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.SignalDatabase.Companion.recipients
import org.thoughtcrime.securesms.database.model.GroupRecord
import org.thoughtcrime.securesms.database.model.IdentityRecord
import org.thoughtcrime.securesms.database.model.Mention
import org.thoughtcrime.securesms.database.model.MessageId
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.database.model.ReactionRecord
import org.thoughtcrime.securesms.database.model.StoryViewState
import org.thoughtcrime.securesms.database.model.databaseprotos.BodyRangeList
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.groups.v2.GroupAddMembersResult
import org.thoughtcrime.securesms.jobs.PollVoteJob
import org.thoughtcrime.securesms.jobs.RetrieveProfileJob
import org.thoughtcrime.securesms.keyboard.KeyboardUtil
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.linkpreview.LinkPreview
import org.thoughtcrime.securesms.messagerequests.MessageRequestRepository
import org.thoughtcrime.securesms.messagerequests.MessageRequestState
import org.thoughtcrime.securesms.mms.QuoteModel
import org.thoughtcrime.securesms.mms.Slide
import org.thoughtcrime.securesms.mms.SlideDeck
import org.thoughtcrime.securesms.polls.Poll
import org.thoughtcrime.securesms.polls.PollOption
import org.thoughtcrime.securesms.polls.PollRecord
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.sms.MessageSender
import org.thoughtcrime.securesms.util.BubbleUtil
import org.thoughtcrime.securesms.util.ConversationUtil
import org.thoughtcrime.securesms.util.NetworkUtil
import org.thoughtcrime.securesms.util.hasGiftBadge
import org.thoughtcrime.securesms.util.rx.RxStore
import org.thoughtcrime.securesms.wallpaper.ChatWallpaper
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration

/**
 * ConversationViewModel, which operates solely off of a thread id that never changes.
 */
class ConversationViewModel(
  val threadId: Long,
  requestedStartingPosition: Int,
  private val repository: ConversationRepository,
  recipientRepository: ConversationRecipientRepository,
  messageRequestRepository: MessageRequestRepository,
  private val scheduledMessagesRepository: ScheduledMessagesRepository
) : ViewModel() {

  companion object {
    private val TAG = Log.tag(ConversationViewModel::class.java)
  }

  private val disposables = CompositeDisposable()

  private val scrollButtonStateStore = RxStore(ConversationScrollButtonState()).addTo(disposables)
  val scrollButtonState: Flowable<ConversationScrollButtonState> = scrollButtonStateStore.stateFlowable
    .distinctUntilChanged()
    .observeOn(AndroidSchedulers.mainThread())
  val showScrollButtonsSnapshot: Boolean
    get() = scrollButtonStateStore.state.showScrollButtons
  val unreadCount: Int
    get() = scrollButtonStateStore.state.unreadCount

  val recipient: Observable<Recipient> = recipientRepository.conversationRecipient
  val titleViewParticipants: Observable<List<Recipient>> = recipient.filter { it.isGroup }.switchMap { groupRecipient ->
    val firstTenIds = groupRecipient.participantIds
      .take(10)
      .sortedBy { it == Recipient.self().id }

    if (firstTenIds.isEmpty()) {
      return@switchMap Observable.just(emptyList())
    }

    Observable.combineLatest(
      firstTenIds.map { Recipient.observable(it) }
    ) { objects ->
      objects.toList() as List<Recipient>
    }
  }

  private val _conversationThreadState: Subject<ConversationThreadState> = BehaviorSubject.create()
  val conversationThreadState: Single<ConversationThreadState> = _conversationThreadState.firstOrError()

  val pagingController = ProxyPagingController<ConversationElementKey>()

  /** Set once the thread has scrolled to its start position, so a recreated view restores its scroll state instead. */
  var hasAppliedStartPosition = false

  val groupMemberServiceIds: Observable<List<ServiceId>> = recipientRepository
    .groupRecord
    .filter { it.isPresent && it.get().hasV2GroupProperties }
    .map { it.get().requireV2GroupProperties().getMemberServiceIds() }
    .distinctUntilChanged()
    .observeOn(AndroidSchedulers.mainThread())

  private val chatBounds: BehaviorSubject<Rect> = BehaviorSubject.create()
  private val chatColors: RxStore<ChatColorsDrawable.ChatColorsData> = RxStore(ChatColorsDrawable.ChatColorsData(null, null))
  val chatColorsSnapshot: ChatColorsDrawable.ChatColorsData get() = chatColors.state

  val recipientId = recipientRepository.recipientId

  @Volatile
  var recipientSnapshot: Recipient? = null
    private set

  @Volatile
  var titleViewParticipantsSnapshot: List<Recipient> = emptyList()
    private set

  val isPushAvailable: Boolean
    get() = recipientSnapshot?.isRegistered == true && Recipient.self().isRegistered

  val wallpaper: Flow<ChatWallpaper?> = recipient.asFlow().map { it.wallpaper }.distinctUntilChanged()

  val wallpaperSnapshot: ChatWallpaper?
    get() = recipientSnapshot?.wallpaper

  private val _inputReadyState: Observable<InputReadyState>
  val inputReadyState: Observable<InputReadyState>

  private val hasMessageRequestStateSubject: BehaviorSubject<MessageRequestState> = BehaviorSubject.createDefault(MessageRequestState())
  val hasMessageRequestState: Boolean
    get() = hasMessageRequestStateSubject.value?.state != MessageRequestState.State.NONE
  val messageRequestState: MessageRequestState
    get() = hasMessageRequestStateSubject.value ?: MessageRequestState()

  val groupRecordFlow: Flow<GroupRecord>

  private val internalGroupTerminatedEvents = MutableSharedFlow<String?>()

  /** Emits the display name of who ended the group (null if unknown) when someone other than self ends it while this conversation is open. */
  val groupTerminatedEvents: SharedFlow<String?> = internalGroupTerminatedEvents.asSharedFlow()

  private val refreshIdentityRecords: Subject<Unit> = PublishSubject.create()
  private val identityRecordsStore: RxStore<IdentityRecordsState> = RxStore(IdentityRecordsState())
  val identityRecordsObservable: Observable<IdentityRecordsState> = identityRecordsStore.stateFlowable.toObservable()
  val identityRecordsState: IdentityRecordsState
    get() = identityRecordsStore.state

  private val _searchQuery = BehaviorSubject.createDefault("")
  val searchQuery: Observable<String> = _searchQuery

  val storyRingState = recipient
    .switchMap { StoryViewState.getForRecipientId(it.id) }
    .subscribeOn(Schedulers.io())
    .distinctUntilChanged()
    .observeOn(AndroidSchedulers.mainThread())

  private val startExpiration = BehaviorSubject.create<MessageTable.ExpirationInfo>()

  private val internalBackPressedState = MutableStateFlow(BackPressedState())
  val backPressedState: StateFlow<BackPressedState> = internalBackPressedState

  private val internalPinnedMessages = MutableStateFlow<List<ConversationMessage>>(emptyList())
  val pinnedMessages: StateFlow<List<ConversationMessage>> = internalPinnedMessages

  private val _plaintextExportState = MutableStateFlow<PlaintextExportState>(PlaintextExportState.None)
  val plaintextExportState: StateFlow<PlaintextExportState> = _plaintextExportState

  private val plaintextExportCancelled = AtomicBoolean(false)

  init {
    disposables += recipient
      .subscribeBy {
        recipientSnapshot = it
      }

    disposables += titleViewParticipants
      .subscribeBy {
        titleViewParticipantsSnapshot = it
      }

    val chatColorsDataObservable: Observable<ChatColorsDrawable.ChatColorsData> = Observable.combineLatest(
      recipient.map { it.chatColors }.distinctUntilChanged(),
      chatBounds.distinctUntilChanged()
    ) { chatColors, bounds ->
      val chatMask = chatColors.chatBubbleMask

      chatMask.bounds = bounds

      ChatColorsDrawable.ChatColorsData(chatColors, chatMask)
    }

    disposables += chatColors.update(chatColorsDataObservable.toFlowable(BackpressureStrategy.LATEST)) { c, _ -> c }

    disposables += repository.getConversationThreadState(threadId, requestedStartingPosition)
      .subscribeOn(Schedulers.io())
      .subscribeBy(onSuccess = {
        pagingController.set(it.items.controller)
        _conversationThreadState.onNext(it)
      })

    getPinnedMessages()

    disposables += conversationThreadState.flatMapObservable { threadState ->
      Observable.create<Unit> { emitter ->
        val controller = threadState.items.controller
        val messageUpdateObserver = DatabaseObserver.MessageObserver {
          controller.onDataItemChanged(ConversationElementKey.forMessage(it.id))
        }
        val messageInsertObserver = DatabaseObserver.MessageObserver {
          controller.onDataItemInserted(ConversationElementKey.forMessage(it.id), 0)
        }
        val conversationObserver = DatabaseObserver.Observer {
          controller.onDataInvalidated()
          getPinnedMessages()
        }

        AppDependencies.databaseObserver.registerMessageUpdateObserver(messageUpdateObserver)
        AppDependencies.databaseObserver.registerMessageInsertObserver(threadId, messageInsertObserver)
        AppDependencies.databaseObserver.registerConversationObserver(threadId, conversationObserver)

        emitter.setCancellable {
          AppDependencies.databaseObserver.unregisterObserver(messageUpdateObserver)
          AppDependencies.databaseObserver.unregisterObserver(messageInsertObserver)
          AppDependencies.databaseObserver.unregisterObserver(conversationObserver)
        }
      }
    }.subscribeOn(Schedulers.io()).subscribe()

    recipientRepository
      .conversationRecipient
      .filter { it.isRegistered }
      .take(1)
      .subscribeBy { RetrieveProfileJob.enqueue(it.id, skipDebounce = false) }
      .addTo(disposables)

    disposables += recipientRepository
      .conversationRecipient
      .skip(1) // We can safely skip the first emission since this is used for updating the header on future changes
      .subscribeBy { pagingController.onDataItemChanged(ConversationElementKey.threadHeader) }

    disposables += scrollButtonStateStore.update(
      repository.getMessageCounts(threadId)
    ) { counts, state ->
      state.copy(
        unreadCount = counts.unread,
        hasMentions = counts.mentions != 0
      )
    }

    disposables += recipientRepository
      .groupRecord
      .filter { it.isPresent && it.get().hasV2GroupProperties }
      .map { it.get().requireV2GroupProperties().memberLabelsByAci() }
      .distinctUntilChanged()
      .skip(1)
      .subscribeBy(onNext = {
        pagingController.onDataInvalidated()
      })

    disposables += conversationThreadState.flatMapObservable { threadState ->
      threadState.sharedContactMessages.hasAny.switchMap { hasAny ->
        if (hasAny) {
          Observable.combineLatest(
            recipientRepository.groupRecord.filter { it.isPresent && it.get().hasV2GroupProperties }.map { it.get().requireV2GroupProperties().groupRevision },
            recipientRepository.conversationRecipient.map { it.isProfileSharing }
          ) { revision, isProfileSharing -> revision to isProfileSharing }
            .distinctUntilChanged()
            .skip(1)
            .map { threadState }
        } else {
          Observable.empty()
        }
      }
    }.subscribeBy(onNext = { threadState ->
      threadState.sharedContactMessages.messageIds.forEach { threadState.items.controller.onDataItemChanged(ConversationElementKey.forMessage(it)) }
    })

    _inputReadyState = Observable.combineLatest(
      recipientRepository.conversationRecipient,
      recipientRepository.groupRecord
    ) { recipient, groupRecord ->
      InputReadyState(
        conversationRecipient = recipient,
        messageRequestState = messageRequestRepository.getMessageRequestState(recipient, threadId),
        groupRecord = groupRecord.orNull(),
        isClientExpired = SignalStore.misc.isClientDeprecated,
        isUnauthorized = SignalStore.account.isUnauthorizedReceived,
        threadContainsSms = !recipient.isRegistered && !recipient.isPushGroup && !recipient.isSelf && messageRequestRepository.threadContainsSms(threadId)
      )
    }.doOnNext {
      hasMessageRequestStateSubject.onNext(it.messageRequestState)
    }
    inputReadyState = _inputReadyState.observeOn(AndroidSchedulers.mainThread())

    groupRecordFlow = recipientRepository.groupRecord
      .subscribeOn(Schedulers.io())
      .observeOn(AndroidSchedulers.mainThread())
      .asFlow()
      .mapNotNull { it.orNull() }

    viewModelScope.launch {
      groupRecordFlow
        .distinctUntilChangedBy { it.isTerminated }
        .drop(1)
        .filter { it.isTerminated && it.terminatedByRecipientId != Recipient.self().id }
        .map { record -> record.terminatedByRecipientId?.let { withContext(Dispatchers.Default) { Recipient.resolved(it).getDisplayName(AppDependencies.application) } } }
        .collect { internalGroupTerminatedEvents.emit(it) }
    }

    Observable.combineLatest(
      refreshIdentityRecords.startWithItem(Unit).observeOn(Schedulers.io()),
      recipient,
      recipientRepository.groupRecord
    ) { _, r, g -> Pair(r, g) }
      .subscribeOn(Schedulers.io())
      .throttleLatest(250, TimeUnit.MILLISECONDS, true)
      .switchMapSingle { (r, g) -> repository.getIdentityRecords(r, g.orNull()) }
      .subscribeBy { newState ->
        identityRecordsStore.update { newState }
      }
      .addTo(disposables)

    startExpiration
      .buffer(startExpiration.throttleLast(1, TimeUnit.SECONDS))
      .observeOn(Schedulers.io())
      .subscribe(object : Observer<List<MessageTable.ExpirationInfo>> {
        override fun onNext(t: List<MessageTable.ExpirationInfo>) = repository.startExpirationTimeout(t.distinctBy { it.id })
        override fun onSubscribe(d: Disposable) = Unit
        override fun onError(e: Throwable) = Unit
        override fun onComplete() = Unit
      })
  }

  fun onAvatarDownloadFailed() {
    viewModelScope.launch(Dispatchers.Default) {
      val recipient = recipientSnapshot
      if (recipient != null) {
        recipients.manuallyUpdateShowAvatar(recipient.id, false)
      }
      pagingController.onDataItemChanged(ConversationElementKey.threadHeader)
    }
  }

  private fun getPinnedMessages() {
    viewModelScope.launch(Dispatchers.Default) {
      val threadRecipient = SignalDatabase.threads.getRecipientForThreadId(threadId)
      internalPinnedMessages.value = repository.getPinnedMessages(threadId).map {
        ConversationMessage.ConversationMessageFactory.createWithUnresolvedData(AppDependencies.application, it, threadRecipient!!)
      }
    }
  }

  fun addSharedContactToGroup(contact: Contact, groupRecipient: Recipient): Single<GroupAddMembersResult> {
    return repository
      .addSharedContactToGroup(contact, groupRecipient)
      .observeOn(AndroidSchedulers.mainThread())
  }

  fun pinMessage(messageRecord: MessageRecord, duration: Duration, threadRecipient: Recipient): Completable {
    return if (!NetworkUtil.isConnected(AppDependencies.application)) {
      Completable.error(Exception("Connection required to pin message"))
    } else {
      repository
        .pinMessage(messageRecord, duration, threadRecipient)
        .observeOn(AndroidSchedulers.mainThread())
    }
  }

  fun unpinMessage(messageId: Long): Completable {
    return if (!NetworkUtil.isConnected(AppDependencies.application)) {
      Completable.error(Exception("Connection required to unpin message"))
    } else {
      repository
        .unpinMessage(messageId)
        .observeOn(AndroidSchedulers.mainThread())
    }
  }

  fun setMessageStarred(messageId: Long, starred: Boolean): Completable {
    return setMessagesStarred(setOf(messageId), starred)
  }

  fun setMessagesStarred(messageIds: Set<Long>, starred: Boolean): Completable {
    return repository
      .setMessagesStarred(messageIds, starred)
      .observeOn(AndroidSchedulers.mainThread())
  }

  fun deleteLocallyDeletedMessagesForEveryone(messages: List<LocallyDeletedMessage>) {
    viewModelScope.launch {
      repository.deleteLocallyDeletedMessagesForEveryone(messages)
    }
  }

  fun updateThreadHeader() {
    pagingController.onDataItemChanged(ConversationElementKey.threadHeader)
  }

  fun getBannerFlows(
    context: Context,
    groupJoinClickListener: () -> Unit,
    onSuggestionAddMembers: () -> Unit,
    onSuggestionNoThanks: () -> Unit,
    bubbleClickListener: (Boolean) -> Unit
  ): Flow<List<Banner<*>>> {
    val pendingGroupJoinFlow: Flow<PendingGroupJoinRequestsBanner> = groupRecordFlow
      .map {
        PendingGroupJoinRequestsBanner(
          suggestionsSize = if (it.isTerminated) 0 else it.actionableRequestingMembersCount,
          onViewClicked = groupJoinClickListener
        )
      }

    val groupV1SuggestionsFlow = groupRecordFlow
      .map {
        GroupsV1MigrationSuggestionsBanner(
          suggestionsSize = it.gv1MigrationSuggestions.size,
          onAddMembers = onSuggestionAddMembers,
          onNoThanks = onSuggestionNoThanks
        )
      }

    return combine(
      listOf(
        flowOf(OutdatedBuildBanner()),
        flowOf(UnauthorizedBanner(context)),
        flowOf(ServiceOutageBanner(context)),
        pendingGroupJoinFlow,
        groupV1SuggestionsFlow,
        flowOf(BubbleOptOutBanner(inBubble = repository.isInBubble, actionListener = bubbleClickListener))
      ),
      transform = { it.toList() }
    )
      .flowOn(Dispatchers.Default)
  }

  fun onCollapseEvents(messageId: Long) {
    viewModelScope.launch(Dispatchers.Default) {
      repository.collapseEvents(messageId)
      pagingController.onDataInvalidated()
    }
  }

  fun onExpandEvents(messageId: Long) {
    viewModelScope.launch(Dispatchers.Default) {
      repository.expandEvents(messageId)
      pagingController.onDataInvalidated()
    }
  }

  fun onChatBoundsChanged(bounds: Rect) {
    chatBounds.onNext(bounds)
  }

  fun setSearchQuery(query: String?) {
    _searchQuery.onNext(query ?: "")
  }

  fun onDismissReview() {
    val recipientId = recipientSnapshot?.id ?: return
    repository.dismissRequestReviewState(recipientId)
  }

  override fun onCleared() {
    disposables.clear()
    startExpiration.onComplete()
  }

  fun setShowScrollButtonsForScrollPosition(showScrollButtons: Boolean, willScrollToBottomOnNewMessage: Boolean) {
    scrollButtonStateStore.update {
      it.copy(
        showScrollButtonsForScrollPosition = showScrollButtons,
        willScrollToBottomOnNewMessage = willScrollToBottomOnNewMessage
      )
    }
  }

  fun setHideScrollButtonsForReactionOverlay(hide: Boolean) {
    scrollButtonStateStore.update {
      it.copy(hideScrollButtonsForReactionOverlay = hide)
    }
  }

  fun getQuotedMessagePosition(quoteId: Long, authorId: RecipientId): Single<Int> {
    return repository.getQuotedMessagePosition(threadId, quoteId, authorId)
  }

  suspend fun getQuotedMessageLocationInGroup(groupRecipientId: RecipientId, quoteId: Long, authorId: RecipientId): ConversationRepository.QuotedMessageLocation? {
    return repository.getQuotedMessageLocationInGroup(groupRecipientId, quoteId, authorId)
  }

  suspend fun getMessageLocation(messageRecord: MessageRecord): ConversationRepository.MessageLocation? {
    return repository.getMessageLocation(messageRecord)
  }

  fun moveToDate(receivedTimestamp: Long): Single<Int> {
    return repository.getMessageResultPosition(threadId, receivedTimestamp)
  }

  fun getNextMentionPosition(): Single<Int> {
    return repository.getNextMentionPosition(threadId)
  }

  fun moveToMessage(messageId: Long): Single<Int> {
    return repository.getMessagePosition(threadId, messageId)
      .observeOn(AndroidSchedulers.mainThread())
  }

  fun moveToMessage(dateReceived: Long, author: RecipientId): Single<Int> {
    return repository.getMessagePosition(threadId, dateReceived, author)
      .observeOn(AndroidSchedulers.mainThread())
  }

  fun moveToMessage(messageRecord: MessageRecord): Single<Int> {
    return repository.getMessagePosition(threadId, messageRecord.dateReceived, messageRecord.fromRecipient.id)
      .observeOn(AndroidSchedulers.mainThread())
  }

  fun setLastScrolled(lastScrolledTimestamp: Long) {
    repository.setLastVisibleMessageTimestamp(
      threadId,
      lastScrolledTimestamp
    )
  }

  fun markGiftBadgeRevealed(messageRecord: MessageRecord) {
    if (messageRecord.isOutgoing && messageRecord.hasGiftBadge()) {
      repository.markGiftBadgeRevealed(messageRecord.id)
    }
  }

  fun muteConversation(until: Long) {
    recipient.firstOrError()
      .subscribeBy {
        repository.setConversationMuted(it.id, until)
      }
      .addTo(disposables)
  }

  fun getContactPhotoIcon(context: Context, requestManager: RequestManager): Single<ShortcutInfoCompat> {
    return recipient.firstOrError().flatMap {
      repository.getRecipientContactPhotoBitmap(context, requestManager, it)
    }
  }

  fun startExpirationTimeout(messageRecord: MessageRecord) {
    startExpiration.onNext(
      MessageTable.ExpirationInfo(
        id = messageRecord.id,
        expiresIn = messageRecord.expiresIn,
        expireStarted = System.currentTimeMillis(),
        isMms = messageRecord.isMms
      )
    )
  }

  fun updateReaction(messageRecord: MessageRecord, emoji: String): Completable {
    val oldRecord = messageRecord.oldReactionRecord()

    return if (oldRecord != null && oldRecord.emoji == emoji) {
      repository.sendReactionRemoval(messageRecord, oldRecord)
    } else {
      repository.sendNewReaction(messageRecord, emoji)
    }
  }

  /**
   * @return Maybe which only emits if the "React with any" sheet should be displayed.
   */
  fun updateCustomReaction(messageRecord: MessageRecord, hasAddedCustomEmoji: Boolean): Maybe<Unit> {
    val oldRecord = messageRecord.oldReactionRecord()

    return if (oldRecord != null && hasAddedCustomEmoji) {
      repository.sendReactionRemoval(messageRecord, oldRecord).toMaybe()
    } else {
      Maybe.just(Unit)
    }
  }

  fun getKeyboardImageDetails(uri: Uri): Maybe<KeyboardUtil.ImageDetails> {
    return repository.getKeyboardImageDetails(uri)
  }

  private fun MessageRecord.oldReactionRecord(): ReactionRecord? {
    return reactions.firstOrNull { it.author == Recipient.self().id }
  }

  fun sendPoll(threadRecipient: Recipient, poll: Poll): Completable {
    return repository
      .sendPoll(threadRecipient, poll)
      .observeOn(AndroidSchedulers.mainThread())
  }

  fun endPoll(pollId: Long): Completable {
    return if (!NetworkUtil.isConnected(AppDependencies.application)) {
      Completable.error(Exception("Connection required to end poll"))
    } else {
      repository
        .endPoll(pollId)
        .observeOn(AndroidSchedulers.mainThread())
    }
  }

  fun sendMessage(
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
    preUploadResults: List<MessageSender.PreUploadResult>,
    isViewOnce: Boolean
  ): Completable {
    return repository.sendMessage(
      threadId = threadId,
      threadRecipient = recipientSnapshot ?: Recipient.resolved(recipientId),
      metricId = metricId,
      body = body,
      slideDeck = slideDeck,
      scheduledDate = scheduledDate,
      messageToEdit = messageToEdit,
      quote = quote,
      mentions = mentions,
      bodyRanges = bodyRanges,
      contacts = contacts,
      linkPreviews = linkPreviews,
      preUploadResults = preUploadResults,
      isViewOnce = isViewOnce
    ).observeOn(AndroidSchedulers.mainThread())
  }

  fun resetVerifiedStatusToDefault(unverifiedIdentities: List<IdentityRecord>) {
    disposables += repository.resetVerifiedStatusToDefault(unverifiedIdentities)
      .subscribe {
        refreshIdentityRecords.onNext(Unit)
      }
  }

  fun updateIdentityRecordsInBackground() {
    refreshIdentityRecords.onNext(Unit)
  }

  fun refreshInputReadyState() {
    val recipientId = recipientSnapshot?.id ?: return
    viewModelScope.launch(Dispatchers.Default) {
      Recipient.live(recipientId).refresh()
    }
  }

  fun updateIdentityRecords(): Completable {
    val state: IdentityRecordsState = identityRecordsStore.state
    if (state.recipient == null) {
      return Completable.error(IllegalStateException("No recipient in records store"))
    }

    return repository.getIdentityRecords(state.recipient, state.group)
      .doOnSuccess { newState ->
        identityRecordsStore.update { newState }
      }
      .flatMapCompletable { Completable.complete() }
      .observeOn(AndroidSchedulers.mainThread())
  }

  fun getTemporaryViewOnceUri(mmsMessageRecord: MmsMessageRecord): Maybe<Uri> {
    return repository.getTemporaryViewOnceUri(mmsMessageRecord).observeOn(AndroidSchedulers.mainThread())
  }

  fun canShowAsBubble(context: Context): Observable<Boolean> {
    return recipient
      .map { Build.VERSION.SDK_INT >= ConversationUtil.CONVERSATION_SUPPORT_VERSION && BubbleUtil.canBubble(context, it, threadId) }
      .observeOn(AndroidSchedulers.mainThread())
  }

  fun copyToClipboard(context: Context, messageParts: Set<MultiselectPart>): Maybe<CharSequence> {
    return repository.copyToClipboard(context, messageParts)
  }

  fun resendMessage(conversationMessage: ConversationMessage): Completable {
    return repository.resendMessage(conversationMessage.messageRecord)
  }

  fun getRequestReviewState(): Observable<RequestReviewState> {
    return _inputReadyState
      .flatMapSingle { state -> repository.getRequestReviewState(state.conversationRecipient, state.groupRecord, state.messageRequestState) }
      .distinctUntilChanged()
      .observeOn(AndroidSchedulers.mainThread())
  }

  fun getSlideDeckAndBodyForReply(context: Context, conversationMessage: ConversationMessage): Pair<SlideDeck, CharSequence> {
    return repository.getSlideDeckAndBodyForReply(context, conversationMessage)
  }

  fun resolveMessageToEdit(conversationMessage: ConversationMessage): Single<ConversationMessage> {
    return repository.resolveMessageToEdit(conversationMessage)
  }

  fun deleteSlideData(slides: List<Slide>) {
    repository.deleteSlideData(slides)
  }

  fun updateStickerLastUsedTime(stickerRecord: StickerRecord, timestamp: Duration) {
    repository.updateStickerLastUsedTime(stickerRecord, timestamp)
  }

  fun deleteScheduledMessage(messageId: Long) {
    scheduledMessagesRepository.deleteScheduledMessage(messageId)
  }

  fun getScheduledMessagesCount(): Observable<Int> {
    return scheduledMessagesRepository
      .getScheduledMessageCount(threadId)
      .observeOn(AndroidSchedulers.mainThread())
  }

  fun getDaysWithMessages(): Single<Set<Long>> {
    return repository
      .getDaysWithMessages(threadId)
      .observeOn(AndroidSchedulers.mainThread())
  }

  fun setIsReactionDelegateShowing(isReactionDelegateShowing: Boolean) {
    internalBackPressedState.update {
      it.copy(isReactionDelegateShowing = isReactionDelegateShowing)
    }
  }

  fun setIsSearchRequested(isSearchRequested: Boolean) {
    internalBackPressedState.update {
      it.copy(isSearchRequested = isSearchRequested)
    }
  }

  fun setIsInActionMode(isInActionMode: Boolean) {
    internalBackPressedState.update {
      it.copy(isInActionMode = isInActionMode)
    }
  }

  fun resetBackPressedState() {
    internalBackPressedState.value = BackPressedState()
  }

  fun toggleVote(poll: PollRecord, pollOption: PollOption, isChecked: Boolean) {
    viewModelScope.launch(Dispatchers.Default) {
      val voteCount = if (isChecked) {
        SignalDatabase.polls.insertVote(poll, pollOption)
      } else {
        SignalDatabase.polls.removeVote(poll, pollOption)
      }
      val pollVoteJob = PollVoteJob.create(
        messageId = poll.messageId,
        voteCount = voteCount,
        isRemoval = !isChecked,
        optionId = pollOption.id
      )

      if (pollVoteJob != null) {
        AppDependencies.jobManager.add(pollVoteJob)
      } else {
        Log.w(TAG, "Unable to create poll vote job, ignoring.")
      }
    }
  }

  fun startPlaintextExport(context: Context, includeMedia: Boolean) {
    val recipient = recipientSnapshot ?: return
    val chatName = if (recipient.isSelf) context.getString(R.string.note_to_self) else recipient.getDisplayName(context)

    val exportDir = File(context.externalCacheDir, "chat_exports")
    exportDir.mkdirs()
    exportDir.listFiles()?.forEach { it.delete() }

    val sanitizedName = PlaintextExportRepository.sanitizeFileName(chatName)
    val outputFile = File(exportDir, "$sanitizedName.zip")

    plaintextExportCancelled.set(false)
    _plaintextExportState.value = PlaintextExportState.Preparing

    viewModelScope.launch(Dispatchers.IO) {
      val success = PlaintextExportRepository.export(
        context = context,
        threadId = threadId,
        outputFile = outputFile,
        chatName = chatName,
        includeMedia = includeMedia,
        progressListener = { messagesProcessed, messageCount, attachmentsProcessed, attachmentCount ->
          val percent = if (includeMedia) {
            val messagePercent = if (messageCount > 0) (messagesProcessed * 25) / messageCount else 25
            val attachmentPercent = if (attachmentCount > 0) (attachmentsProcessed * 75) / attachmentCount else 75
            messagePercent + attachmentPercent
          } else {
            if (messageCount > 0) (messagesProcessed * 100) / messageCount else 100
          }

          val status = if (includeMedia && (attachmentsProcessed > 0 || messagesProcessed >= messageCount)) {
            "Exporting media ($attachmentsProcessed/$attachmentCount)..."
          } else {
            "Exporting messages ($messagesProcessed/$messageCount)..."
          }

          _plaintextExportState.value = PlaintextExportState.InProgress(percent = percent, status = status)
        },
        cancellationSignal = { plaintextExportCancelled.get() }
      )

      _plaintextExportState.value = when {
        plaintextExportCancelled.get() -> {
          outputFile.delete()
          PlaintextExportState.Cancelled
        }
        success -> PlaintextExportState.Complete(outputFile)
        else -> PlaintextExportState.Failed
      }
    }
  }

  fun cancelExport() {
    plaintextExportCancelled.set(true)
  }

  fun clearPlaintextExportState() {
    _plaintextExportState.value = PlaintextExportState.None
  }

  fun collapseAllEvents() {
    viewModelScope.launch(SignalDispatchers.Default) {
      repository.collapseAllEvents()
    }
  }

  sealed interface PlaintextExportState {
    data object None : PlaintextExportState
    data object Preparing : PlaintextExportState
    data class InProgress(val percent: Int, val status: String) : PlaintextExportState
    data class Complete(val zipFile: File) : PlaintextExportState
    data object Failed : PlaintextExportState
    data object Cancelled : PlaintextExportState
  }

  /** A media keyboard is absent by design: KeyboardSheetScaffold registers its own back handler. */
  data class BackPressedState(
    val isReactionDelegateShowing: Boolean = false,
    val isSearchRequested: Boolean = false,
    val isInActionMode: Boolean = false
  ) {
    fun shouldHandleBackPressed() = isSearchRequested || isReactionDelegateShowing || isInActionMode
  }
}
