/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import android.content.Context
import androidx.lifecycle.asFlow
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.core.Observable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.reactive.asFlow
import kotlinx.coroutines.rx3.asFlow
import kotlinx.coroutines.withContext
import org.signal.core.models.badges.Badge
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.concurrent.SignalDispatchers
import org.signal.core.util.concurrent.SignalExecutors
import org.signal.core.util.logging.Log
import org.signal.paging.PagedData
import org.signal.paging.PagingConfig
import org.signal.paging.StateFlowPagedData
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.backup.v2.ArchiveRestoreProgress
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderRecord
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFoldersRepository
import org.thoughtcrime.securesms.components.settings.app.subscription.errors.UnexpectedSubscriptionCancellation
import org.thoughtcrime.securesms.components.spoiler.SpoilerAnnotation
import org.thoughtcrime.securesms.conversationlist.ConversationListDataSource
import org.thoughtcrime.securesms.conversationlist.chatfilter.ConversationFilterRequest
import org.thoughtcrime.securesms.conversationlist.chatfilter.ConversationFilterSource
import org.thoughtcrime.securesms.conversationlist.model.Conversation
import org.thoughtcrime.securesms.conversationlist.model.ConversationFilter
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.RxDatabaseObserver
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.ThreadWithRecipient
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobs.RefreshOwnProfileJob
import org.thoughtcrime.securesms.keyvalue.AccountValues
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.megaphone.Megaphones
import org.thoughtcrime.securesms.notifications.MarkReadReceiver
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.storage.StorageSyncHelper
import org.thoughtcrime.securesms.util.ConversationUtil
import org.thoughtcrime.securesms.util.SignalProxyUtil
import org.thoughtcrime.securesms.util.SignalTrace
import org.whispersystems.signalservice.api.websocket.WebSocketConnectionState
import java.util.concurrent.TimeUnit

/**
 * Reads and changes the chats for [ChatListViewModel].
 */
object ChatListRepository {

  private val TAG = Log.tag(ChatListRepository::class)

  private const val INVALIDATION_THROTTLE_MS = 500L
  private const val FOLDER_CHAT_CHANGE_DEBOUNCE_MS = 250L

  private var isColdStart = true

  private val pagingConfig = PagingConfig.Builder()
    .setPageSize(15)
    .setBufferPages(2)
    .build()

  /** What the list is filtered by until the user asks for something else. */
  val UNFILTERED = ConversationFilterRequest(ConversationFilter.OFF, ConversationFilterSource.DRAG)

  private val context: Context
    get() = AppDependencies.application

  /**
   * The user's chat folders, in order. What is in each is only worked out when there is more than one to choose from.
   */
  suspend fun getFolders(): List<ChatListFolderData> {
    return withContext(SignalDispatchers.Default) {
      SignalTrace.beginSection("ConversationListViewModel#loadCurrentFolders")
      try {
        val folders = ChatFoldersRepository.getCurrentFolders()
        val contents = if (folders.size > 1) ChatFoldersRepository.getUnreadCountAndEmptyAndMutedStatusForFolders(folders) else emptyMap()

        folders.map { folder ->
          val (unreadCount, isEmpty, isMuted) = contents[folder.id] ?: Triple(0, false, false)
          ChatListFolderData(record = folder, unreadCount = unreadCount, isEmpty = isEmpty, isMuted = isMuted)
        }
      } finally {
        SignalTrace.endSection()
      }
    }
  }

  /**
   * Emits whenever the chat folders, or what is in them, may have changed. The database's observers report once as they
   * are subscribed to, which is left out: whoever asks has only just loaded the folders.
   */
  fun getFolderChanges(): Flow<Unit> {
    val chatChanges = RxDatabaseObserver.conversationList
      .skip(1)
      .debounce(FOLDER_CHAT_CHANGE_DEBOUNCE_MS, TimeUnit.MILLISECONDS)
    val folderChanges = RxDatabaseObserver.chatFolders
      .skip(1)
      .throttleLatest(INVALIDATION_THROTTLE_MS, TimeUnit.MILLISECONDS)

    return Flowable.merge(chatChanges, folderChanges).asFlow()
  }

  suspend fun markAllRead() {
    withContext(SignalDispatchers.Default) {
      markRead(SignalDatabase.threads.setAllThreadsRead())
    }
  }

  suspend fun markFolderRead(folder: ChatFolderRecord) {
    withContext(SignalDispatchers.Default) {
      markRead(SignalDatabase.threads.setRead(SignalDatabase.threads.getThreadIdsByChatFolder(folder)))
    }
  }

  /**
   * Mutes every chat in [folder] until [until], or unmutes them all when it is zero.
   */
  suspend fun setFolderMutedUntil(folder: ChatFolderRecord, until: Long) {
    setMutedUntil(withContext(SignalDispatchers.Default) { SignalDatabase.threads.getRecipientIdsByChatFolder(folder) }, until)
  }

  private fun markRead(messages: List<MessageTable.MarkedMessageInfo>) {
    AppDependencies.messageNotifier.updateNotification(context)
    MarkReadReceiver.process(messages)
  }

  /**
   * Pages the chats in [folder] that pass [filterRequest]. The list starts out as [initialRows], so that swapping one
   * source for another keeps what is on screen until the new source's first page arrives.
   */
  fun createPagedData(
    folder: ChatFolderRecord,
    filterRequest: ConversationFilterRequest,
    isArchived: Boolean,
    initialRows: List<ChatListRow?>
  ): StateFlowPagedData<Long, ChatListRow?> {
    val mapper = createRowMapper()
    val dataSource = ChatListRowDataSource(
      delegate = ConversationListDataSource.create(folder, filterRequest.filter, isArchived, showsPullToFilterTip(filterRequest)),
      map = mapper::map
    )

    return PagedData.createForStateFlow(dataSource, pagingConfig, initialRows)
  }

  /**
   * Someone who turned the filter on from the menu is told that pulling the list down does the same, until they have
   * done that enough times to know.
   */
  private fun showsPullToFilterTip(filterRequest: ConversationFilterRequest): Boolean {
    return SignalStore.uiHints.canDisplayPullToFilterTip() && filterRequest.source == ConversationFilterSource.OVERFLOW
  }

  /**
   * Notes that the user turned the filter on by pulling the list down, which counts towards no longer telling them how.
   */
  fun onFilterPulledOpen() {
    SignalStore.uiHints.incrementNeverDisplayPullToFilterTip()
  }

  /**
   * Emits whenever what the chat list shows may have changed, leaving out the report the database's observer makes as
   * it is subscribed to: whoever asks has only just loaded the list.
   */
  fun getChatListChanges(): Flow<Unit> {
    return RxDatabaseObserver.conversationList
      .skip(1)
      .throttleLatest(INVALIDATION_THROTTLE_MS, TimeUnit.MILLISECONDS)
      .asFlow()
  }

  fun getWebSocketState(): Flow<WebSocketConnectionState> {
    return AppDependencies.webSocketObserver.asFlow()
  }

  /**
   * Lets a backup restore that is waiting for Wi-Fi carry on over mobile data.
   */
  suspend fun resumeRestoreOverCellular() {
    withContext(SignalDispatchers.Default) {
      SignalStore.backup.restoreWithCellular = true
      ArchiveRestoreProgress.forceUpdate()
    }
  }

  fun getTypingThreads(): Flow<Set<Long>> {
    return AppDependencies.typingStatusRepository.typingThreads.asFlow()
  }

  /**
   * Emits when any of [recipientIds] changes: a new name, a mute, a badge. These do not count as chat list changes.
   * A recipient that is refreshed and comes out the same, as most are when the app starts, is not a change.
   */
  fun getRecipientChanges(recipientIds: Set<RecipientId>): Flow<Unit> {
    if (recipientIds.isEmpty()) {
      return emptyFlow()
    }

    return Observable.merge(recipientIds.map { recipientId -> Recipient.observable(recipientId).filter { !it.isResolving }.distinctUntilChanged(Recipient::hasSameContent).skip(1) })
      .throttleLatest(INVALIDATION_THROTTLE_MS, TimeUnit.MILLISECONDS)
      .map { }
      .asFlow()
  }

  /**
   * Whether this is the first time the chat list has been asked this since the app started.
   */
  fun consumeColdStart(): Boolean {
    val wasColdStart = isColdStart
    isColdStart = false
    return wasColdStart
  }

  fun notifyChatListChanged() {
    AppDependencies.databaseObserver.notifyConversationListListeners()
  }

  /**
   * A user with no chats at all, archived or not, is shown the prompts that help them start their first ones.
   */
  suspend fun startOnboardingIfNoChats() {
    withContext(SignalDispatchers.Default) {
      val chatCount = SignalDatabase.threads.getArchivedConversationListCount(ConversationFilter.OFF) + SignalDatabase.threads.getUnarchivedConversationListCount(ConversationFilter.OFF)
      if (chatCount == 0) {
        SignalStore.onboarding.setShowNewGroup(true)
        SignalStore.onboarding.setShowInviteFriends(true)
      }
    }
  }

  /**
   * Once the user has a few chats going, they no longer need the prompts that help them start their first ones.
   */
  suspend fun finishOnboardingIfNeeded() {
    withContext(SignalDispatchers.Default) {
      if (SignalStore.onboarding.shouldShowInviteFriends() || SignalStore.onboarding.shouldShowNewGroup()) {
        SignalStore.onboarding.clearAll()
        AppDependencies.megaphoneRepository.markFinished(Megaphones.Event.ONBOARDING)
      }
    }
  }

  /**
   * How many chats are pinned, across every folder.
   */
  fun getPinnedCount(): Flow<Int> {
    return RxDatabaseObserver.conversationList
      .map { SignalDatabase.threads.getPinnedConversationListCount(ConversationFilter.OFF) }
      .distinctUntilChanged()
      .asFlow()
  }

  fun getPinLimit(): Int = RemoteConfig.pinnedChatLimit

  fun isIncognitoEnabled(): Boolean = SignalStore.labs.incognito

  fun isMultiDevice(): Boolean = SignalStore.account.isMultiDevice

  /**
   * Every chat in [folder] that passes [filterRequest], for selecting them all at once.
   */
  suspend fun getAllThreads(folder: ChatFolderRecord, filterRequest: ConversationFilterRequest, isArchived: Boolean): List<ChatListRow.Thread> {
    return withContext(SignalDispatchers.Default) {
      val mapper = createRowMapper()
      val dataSource = ConversationListDataSource.create(folder, filterRequest.filter, isArchived, false)
      val size = dataSource.size()

      dataSource.load(0, size, size) { false }.map(mapper::map).filterIsInstance<ChatListRow.Thread>()
    }
  }

  suspend fun markRead(threadIds: Set<Long>) {
    withContext(SignalDispatchers.Default) {
      markRead(SignalDatabase.threads.setRead(threadIds))
    }
  }

  suspend fun markUnread(threadIds: Set<Long>) {
    withContext(SignalDispatchers.Default) {
      SignalDatabase.threads.setForcedUnread(threadIds)
    }
  }

  suspend fun setArchived(threadIds: Set<Long>, isArchived: Boolean) {
    withContext(SignalDispatchers.Default) {
      SignalDatabase.threads.setArchived(threadIds, isArchived)
    }
  }

  suspend fun delete(threadIds: Set<Long>) {
    withContext(SignalDispatchers.Default) {
      Log.d(TAG, "[delete] Deleting ${threadIds.size} chats")
      SignalDatabase.threads.deleteConversations(threadIds, true)
      AppDependencies.messageNotifier.updateNotification(context)
      Log.d(TAG, "[delete] Delete complete")
    }
  }

  suspend fun pin(threadIds: Set<Long>) {
    withContext(SignalDispatchers.Default) {
      SignalDatabase.threads.pinConversations(threadIds)
      ConversationUtil.refreshRecipientShortcuts()
    }
  }

  suspend fun unpin(threadIds: Set<Long>) {
    withContext(SignalDispatchers.Default) {
      SignalDatabase.threads.unpinConversations(threadIds)
      ConversationUtil.refreshRecipientShortcuts()
    }
  }

  /**
   * Mutes [recipientIds] until [until], or unmutes them when it is zero. Those already muted until then are left alone.
   */
  suspend fun setMutedUntil(recipientIds: Collection<RecipientId>, until: Long) {
    withContext(SignalDispatchers.Default) {
      val toUpdate = recipientIds.filter { Recipient.resolved(it).muteUntil != until }
      if (toUpdate.isEmpty()) {
        Log.i(TAG, "All ${recipientIds.size} conversation(s) already muted until $until, skipping.")
      } else {
        SignalDatabase.recipients.setMuted(toUpdate, until)
      }
    }
  }

  suspend fun removeFromFolder(folderId: Long, threadId: Long) {
    withContext(SignalDispatchers.Default) {
      SignalDatabase.chatFolders.removeFromFolder(folderId, threadId)
      SignalDatabase.chatFolders.markNeedsSync(folderId)
      StorageSyncHelper.scheduleSyncForDataChange()
    }
  }

  /**
   * Adds [threadIds] to a folder, skipping any it already holds. This outlives whatever asked for it, as the sheet that
   * does is gone by the time the work starts.
   */
  fun addToFolder(folderId: Long, threadIds: List<Long>) {
    SignalExecutors.BOUNDED.execute {
      val included = SignalDatabase.chatFolders.getCurrentChatFolders().firstOrNull { it.id == folderId }?.includedChats.orEmpty()
      SignalDatabase.chatFolders.addToFolder(folderId, threadIds.filterNot { it in included })
      SignalDatabase.chatFolders.markNeedsSync(folderId)
      StorageSyncHelper.scheduleSyncForDataChange()
    }
  }

  /**
   * @return The chats that were pinned beforehand, so that undoing this can pin them again.
   */
  suspend fun archive(threadId: Long): List<Long> {
    return withContext(SignalDispatchers.Default) {
      val pinnedThreadIds = SignalDatabase.threads.getPinnedThreadIds()
      SignalDatabase.threads.archiveConversation(threadId)
      ConversationUtil.refreshRecipientShortcuts()
      pinnedThreadIds
    }
  }

  /**
   * @param pinnedThreadIds The chats to pin again, when this is undoing an [archive].
   */
  suspend fun unarchive(threadId: Long, pinnedThreadIds: List<Long>? = null) {
    withContext(SignalDispatchers.Default) {
      SignalDatabase.threads.unarchiveConversation(threadId)
      if (pinnedThreadIds != null) {
        SignalDatabase.threads.restorePins(pinnedThreadIds)
      }
      ConversationUtil.refreshRecipientShortcuts()
    }
  }

  /**
   * Where in its chat a message sits, counting back from the newest, so that the chat can be opened at it.
   */
  suspend fun getMessagePosition(threadId: Long, receivedTimestamp: Long): Int {
    return withContext(SignalDispatchers.Default) {
      SignalDatabase.messages.getMessagePositionInConversation(threadId, receivedTimestamp).coerceAtLeast(0)
    }
  }

  /**
   * The chat with [recipientId], or -1 when there is not one yet.
   */
  suspend fun getThreadIdFor(recipientId: RecipientId): Long {
    return withContext(SignalDispatchers.Default) {
      SignalDatabase.threads.getThreadIdIfExistsFor(recipientId)
    }
  }

  /**
   * A chat found by searching, in the form the actions on chats work with.
   */
  suspend fun toRow(thread: ThreadWithRecipient): ChatListRow.Thread {
    return withContext(SignalDispatchers.Default) {
      ChatListRowMapper(context = context, showPins = false).map(Conversation(thread)) as ChatListRow.Thread
    }
  }

  private fun createRowMapper(): ChatListRowMapper = ChatListRowMapper(context = context, showPins = RemoteConfig.inlinePinnedChats)

  /**
   * Whether to tell the user that checking their own account's keys failed, which they are only told once.
   */
  fun shouldShowSelfVerificationFailure(): Boolean {
    return SignalStore.account.isRegistered &&
      SignalStore.registration.isRegistrationComplete &&
      !SignalStore.account.isUnauthorizedReceived &&
      SignalStore.settings.automaticVerificationEnabled &&
      SignalStore.misc.hasKeyTransparencyFailure &&
      !SignalStore.misc.hasSeenKeyTransparencyFailure
  }

  /**
   * A username that has fallen out of step with the server is fetched again.
   */
  fun refreshOwnProfileIfUsernameOutOfSync() {
    when (SignalStore.account.usernameSyncState) {
      AccountValues.UsernameSyncState.USERNAME_AND_LINK_CORRUPTED, AccountValues.UsernameSyncState.LINK_CORRUPTED -> AppDependencies.jobManager.add(RefreshOwnProfileJob())
      AccountValues.UsernameSyncState.IN_SYNC -> Unit
    }
  }

  /**
   * What has to happen each time the chat list comes to the foreground: spoilers the user revealed are hidden again,
   * and the connection is watched for the proxy indicator.
   */
  fun onScreenResumed() {
    SpoilerAnnotation.resetRevealedSpoilers()
    SignalProxyUtil.startListeningToWebsocket()
  }

  fun needsRecaptcha(): Boolean {
    val needsRecaptcha = SignalStore.rateLimit.needsRecaptcha()
    if (needsRecaptcha) {
      Log.i(TAG, "Recaptcha required.")
    }
    return needsRecaptcha
  }

  /**
   * Whether to tell the user that their monthly donation was cancelled without them asking. Each cancellation is only
   * considered once, whether or not they end up being told about it.
   */
  fun consumeUnexpectedDonationCancellation(): Boolean {
    val cancellation = UnexpectedSubscriptionCancellation.fromStatus(SignalStore.inAppPayments.unexpectedSubscriptionCancelationReason) ?: return false
    val timestamp = SignalStore.inAppPayments.unexpectedSubscriptionCancelationTimestamp
    val isNew = SignalStore.inAppPayments.unexpectedSubscriptionCancelationWatermark < timestamp

    return when {
      !SignalStore.inAppPayments.isDonationSubscriptionManuallyCancelled() && SignalStore.inAppPayments.showMonthlyDonationCanceledDialog && isNew -> {
        Log.w(TAG, "Displaying bottom sheet for unexpected cancellation: $cancellation", true)
        SignalStore.inAppPayments.unexpectedSubscriptionCancelationWatermark = timestamp
        true
      }
      SignalStore.inAppPayments.isDonationSubscriptionManuallyCancelled() -> {
        Log.w(TAG, "Unexpected cancellation detected but not displaying dialog because user manually cancelled their subscription: $cancellation", true)
        SignalStore.inAppPayments.unexpectedSubscriptionCancelationWatermark = timestamp
        false
      }
      !SignalStore.inAppPayments.showMonthlyDonationCanceledDialog -> {
        Log.w(TAG, "Unexpected cancellation detected but not displaying dialog because user has silenced it.", true)
        SignalStore.inAppPayments.unexpectedSubscriptionCancelationWatermark = timestamp
        false
      }
      else -> false
    }
  }

  /**
   * The badge from a one-time donation that has expired, if the user has not been told about it yet.
   */
  fun consumeExpiredBoostBadge(): Badge? {
    val badge = SignalStore.inAppPayments.getExpiredBadge()?.takeIf { it.isBoost() } ?: return null

    SignalStore.inAppPayments.setExpiredBadge(null)
    Log.w(TAG, "Displaying bottom sheet for an expired badge", true)
    return badge
  }
}
