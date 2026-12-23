/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import android.os.Parcelable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.EventDrivenViewModel
import org.signal.core.util.logging.Log
import org.signal.paging.PagingController
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderRecord
import org.thoughtcrime.securesms.conversationlist.chatfilter.ConversationFilterRequest
import org.thoughtcrime.securesms.conversationlist.chatfilter.ConversationFilterSource
import org.thoughtcrime.securesms.conversationlist.chatfilter.FilterPullState
import org.thoughtcrime.securesms.conversationlist.model.ConversationFilter
import org.thoughtcrime.securesms.database.ChatFolderQuery
import org.thoughtcrime.securesms.database.ThreadTable
import org.thoughtcrime.securesms.search.SearchFilter
import kotlin.time.AbstractLongTimeSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.DurationUnit
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Drives [ChatListScreen], for either the chat list or the archive.
 */
class ChatListViewModel(
  private val isArchived: Boolean,
  private val savedStateHandle: SavedStateHandle,
  private val timeSource: TimeSource = WallClockTimeSource
) : EventDrivenViewModel<ChatListEvent>(TAG) {

  companion object {
    private val TAG = Log.tag(ChatListViewModel::class)
    private val TIMESTAMP_TICK_INTERVAL = 1.minutes
    private const val SAVED_FOLDERS = "conversation_list_folders"

    /** How many rows the list has to hold before onboarding counts as finished. */
    private const val ONBOARDED_ROW_COUNT = 6
  }

  private val _state = MutableStateFlow(ChatListState(isArchived = isArchived, isIncognitoEnabled = ChatListRepository.isIncognitoEnabled()))
  private val _actions = Channel<ChatListAction>(Channel.BUFFERED)

  val state: StateFlow<ChatListState> = _state.asStateFlow()
  val actions: Flow<ChatListAction> = _actions.receiveAsFlow()

  private val query = MutableStateFlow<Query?>(null)
  private var pagingController: PagingController<Long>? = null
  private var timestampTicker: Job? = null

  /** When the dates in the list were last brought up to date, which a resume picks the minute up from. */
  private var lastTimestampTick: TimeMark? = null
  private var filterRequest: ConversationFilterRequest = ChatListRepository.UNFILTERED
  private var folders: List<ChatListFolderData> = emptyList()
  private var selectedFolderId: Long? = null
  private var pinnedCount = 0

  /** The rows last reported as on screen, so that a list that starts over can be asked for them straight away. */
  private var visibleRows = 0..0

  /** The chats the user is choosing how long to mute. They may be search results, which are not in the list. */
  private var muteTargets: List<ChatListRow.Thread> = emptyList()

  /** The selected chats as they were when last seen in the list, which is what the actions on them go by. */
  private var selected: Map<Long, ChatListRow.Thread> = emptyMap()

  private val loadedRecipientIds = MutableStateFlow<Set<RecipientId>>(emptySet())
  private var isOnboardingFinished = false

  init {
    savedStateHandle.get<SavedFolders>(SAVED_FOLDERS)?.let { saved ->
      folders = saved.folders
      selectedFolderId = saved.selectedFolderId
      filterRequest = saved.filterRequest
      applyFolders()
    }

    viewModelScope.launch {
      loadFolders()
      ChatListRepository.getFolderChanges().conflate().collect { loadFolders() }
    }

    viewModelScope.launch {
      query
        .filterNotNull()
        .distinctUntilChangedBy { it.filterRequest to ChatFolderQuery.from(it.folder) }
        .collectLatest { page(it) }
    }

    if (!isArchived) {
      viewModelScope.launch { ChatListRepository.startOnboardingIfNoChats() }
    }

    viewModelScope.launch {
      ChatListRepository.getPinnedCount().collect { count ->
        pinnedCount = count
        applySelection(selected)
      }
    }

    viewModelScope.launch {
      ChatListRepository.getTypingThreads().collect { typing ->
        _state.update { it.copy(typingThreadIds = typing) }
      }
    }
  }

  /** Events are launched rather than handled in turn, so that a slow database write does not hold up the ones behind it. */
  override suspend fun processEvent(event: ChatListEvent) {
    viewModelScope.launch { handle(event) }
  }

  private suspend fun handle(event: ChatListEvent) {
    when (event) {
      ChatListEvent.ScreenShown -> {
        ChatListRepository.refreshOwnProfileIfUsernameOutOfSync()

        if (ChatListRepository.shouldShowSelfVerificationFailure()) {
          _actions.send(ChatListAction.ShowSelfVerificationFailureSheet)
        }

        _actions.send(ChatListAction.ShowRatingPromptIfDue)
      }
      ChatListEvent.ScreenResumed -> {
        ChatListRepository.onScreenResumed()

        if (ChatListRepository.needsRecaptcha()) {
          _actions.send(ChatListAction.ShowRecaptchaSheet)
        }

        if (ChatListRepository.consumeUnexpectedDonationCancellation()) {
          _actions.send(ChatListAction.ShowDonationCanceledSheet)
        }

        ChatListRepository.consumeExpiredBoostBadge()?.let { badge ->
          _actions.send(ChatListAction.ShowExpiredBadgeSheet(badge))
        }

        _state.update { it.copy(isIncognitoEnabled = ChatListRepository.isIncognitoEnabled()) }

        timestampTicker?.cancel()
        timestampTicker = viewModelScope.launch {
          val sinceLastTick = lastTimestampTick?.elapsedNow()
          if (sinceLastTick == null) {
            lastTimestampTick = timeSource.markNow()
            delay(TIMESTAMP_TICK_INTERVAL)
          } else {
            delay((TIMESTAMP_TICK_INTERVAL - sinceLastTick).coerceIn(Duration.ZERO, TIMESTAMP_TICK_INTERVAL))
          }

          while (isActive) {
            _state.update { it.copy(timestampTick = it.timestampTick + 1) }
            lastTimestampTick = timeSource.markNow()
            delay(TIMESTAMP_TICK_INTERVAL)
          }
        }
      }
      ChatListEvent.ScreenPaused -> {
        timestampTicker?.cancel()
        timestampTicker = null
      }
      ChatListEvent.AppForegrounded -> {
        if (!ChatListRepository.consumeColdStart()) {
          ChatListRepository.notifyChatListChanged()
        }
      }
      ChatListEvent.SearchOpened -> {
        _state.update { it.copy(isSearchOpen = true) }
      }
      ChatListEvent.SearchClosed -> {
        clearSearch()
      }
      is ChatListEvent.SearchQueryChanged -> {
        _state.update { it.copy(searchQuery = event.query.trim()) }
      }
      ChatListEvent.SearchBackPressed, ChatListEvent.MessageSent -> {
        if (_state.value.isSearchOpen || _state.value.isShowingSearchResults) {
          clearSearch()
          _actions.send(ChatListAction.CloseToolbarSearch)
        }
      }
      ChatListEvent.SearchFilterClicked -> {
        _actions.send(ChatListAction.ShowSearchFilterSheet(_state.value.searchFilter))
      }
      is ChatListEvent.SearchFilterChanged -> {
        _state.update { it.copy(searchFilter = event.filter) }
      }
      is ChatListEvent.SearchThreadClicked -> {
        _actions.send(ChatListAction.OpenConversation(event.recipientId, event.threadId, event.distributionType, hideKeyboard = true))
      }
      is ChatListEvent.SearchMessageClicked -> {
        val position = ChatListRepository.getMessagePosition(event.threadId, event.receivedTimestamp)
        _actions.send(
          ChatListAction.OpenConversation(
            recipientId = event.recipientId,
            threadId = event.threadId,
            distributionType = ThreadTable.DistributionTypes.DEFAULT,
            startingPosition = position,
            hideKeyboard = true
          )
        )
      }
      is ChatListEvent.SearchContactClicked -> {
        val threadId = ChatListRepository.getThreadIdFor(event.recipientId)
        _actions.send(
          ChatListAction.OpenConversation(
            recipientId = event.recipientId,
            threadId = threadId,
            distributionType = ThreadTable.DistributionTypes.DEFAULT,
            hideKeyboard = true
          )
        )
      }
      is ChatListEvent.SearchContextMenuActionClicked -> {
        perform(event.action, listOf(event.thread))
      }
      is ChatListEvent.ThreadSwiped -> {
        if (isArchived) {
          ChatListRepository.unarchive(event.threadId)
          _actions.send(ChatListAction.ShowSwipeUnarchivedNotice(event.threadId))
        } else {
          val pinnedThreadIds = ChatListRepository.archive(event.threadId)
          _actions.send(ChatListAction.ShowSwipeArchivedNotice(event.threadId, pinnedThreadIds))
        }
      }
      is ChatListEvent.SwipeArchiveUndone -> {
        ChatListRepository.unarchive(event.threadId, event.pinnedThreadIds)
      }
      is ChatListEvent.SwipeUnarchiveUndone -> {
        ChatListRepository.archive(event.threadId)
      }
      is ChatListEvent.AvatarClicked -> {
        val thread = findThread(event.threadId) ?: return
        _actions.send(if (thread.isPushGroup) ChatListAction.OpenConversationSettings(thread.recipientId) else ChatListAction.ShowRecipientSheet(thread.recipientId))
      }
      is ChatListEvent.ActiveConversationChanged -> {
        _state.update { it.copy(activeRecipientId = event.recipientId) }
      }
      is ChatListEvent.ThreadClicked -> {
        val thread = findThread(event.threadId) ?: return
        if (_state.value.isSelecting) {
          toggleSelected(thread)
        } else {
          _actions.send(ChatListAction.OpenConversation(thread.recipientId, thread.threadId, thread.distributionType))
        }
      }
      is ChatListEvent.ThreadLongClicked -> {
        val thread = findThread(event.threadId) ?: return
        if (_state.value.isSelecting) {
          toggleSelected(thread)
        } else if (_state.value.contextMenuThreadId == null) {
          _state.update { it.copy(contextMenuThreadId = thread.threadId) }
        }
      }
      ChatListEvent.ContextMenuDismissed -> {
        dismissContextMenu()
      }
      is ChatListEvent.ContextMenuActionClicked -> {
        dismissContextMenu()
        val thread = findThread(event.threadId) ?: return
        perform(event.action, listOf(thread))
      }
      is ChatListEvent.SelectionActionClicked -> {
        perform(event.action, selected.values.toList())
      }
      ChatListEvent.SelectionClosed -> {
        endSelection()
      }
      is ChatListEvent.MuteUntilSelected -> {
        setMutedUntil(muteTargets.filter { it.threadId in event.threadIds }, event.until)
        muteTargets = emptyList()
      }
      ChatListEvent.DeleteConfirmed -> {
        val dialog = _state.value.dialog as? ChatListState.Dialog.ConfirmDelete ?: return
        _state.update { it.copy(dialog = ChatListState.Dialog.Deleting(dialog.threadIds.size)) }
        ChatListRepository.delete(dialog.threadIds)
        _state.update { it.copy(dialog = ChatListState.Dialog.None) }
        endSelection()
      }
      ChatListEvent.DialogDismissed -> {
        if (_state.value.dialog is ChatListState.Dialog.ConfirmDelete) {
          _state.update { it.copy(dialog = ChatListState.Dialog.None) }
        }
      }
      is ChatListEvent.ArchiveUndone -> {
        setArchived(event.threadIds, archive = false)
      }
      is ChatListEvent.UnarchiveUndone -> {
        setArchived(event.threadIds, archive = true)
      }
      ChatListEvent.AddToFolderSheetDismissed -> {
        endSelection()
      }
      ChatListEvent.ArchivedChatsClicked -> {
        if (!_state.value.isSelecting) {
          _actions.send(ChatListAction.OpenArchive)
        }
      }
      ChatListEvent.ClearFilterClicked -> {
        setFilter(ConversationFilter.OFF, ConversationFilterSource.OVERFLOW)
      }
      is ChatListEvent.FilterPullStateChanged -> {
        when (event.state) {
          FilterPullState.OPENING -> setFilter(ConversationFilter.UNREAD, event.source)
          FilterPullState.CLOSING -> setFilter(ConversationFilter.OFF, event.source)
          FilterPullState.OPEN_APEX -> {
            if (event.source == ConversationFilterSource.DRAG) {
              ChatListRepository.onFilterPulledOpen()
            }
          }
          FilterPullState.CLOSED, FilterPullState.CANCELING, FilterPullState.OPEN, FilterPullState.CLOSE_APEX -> Unit
        }
      }
      is ChatListEvent.ToolbarFilterChanged -> {
        setFilter(event.filter, ConversationFilterSource.OVERFLOW)
      }
      ChatListEvent.FolderSettingsClicked -> {
        dismissFolderMenu()
        _actions.send(ChatListAction.OpenChatFolderSettings)
      }
      is ChatListEvent.FolderClicked -> {
        if (folders.any { it.record.id == event.folderId }) {
          selectedFolderId = event.folderId
          applyFolders()
        }
      }
      is ChatListEvent.FolderLongClicked -> {
        _state.update { it.copy(folderMenuId = event.folderId) }
      }
      ChatListEvent.FolderMenuDismissed -> {
        dismissFolderMenu()
      }
      is ChatListEvent.FolderMarkAllReadClicked -> {
        dismissFolderMenu()
        val folder = findFolder(event.folderId) ?: return
        if (folder.folderType == ChatFolderRecord.FolderType.ALL) {
          ChatListRepository.markAllRead()
        } else {
          ChatListRepository.markFolderRead(folder)
        }
      }
      is ChatListEvent.FolderMuteAllClicked -> {
        dismissFolderMenu()
        _actions.send(ChatListAction.ShowMuteFolderDialog(event.folderId))
      }
      is ChatListEvent.FolderMuteUntilSelected -> {
        val folder = findFolder(event.folderId) ?: return
        ChatListRepository.setFolderMutedUntil(folder, event.until)
      }
      is ChatListEvent.FolderUnmuteAllClicked -> {
        dismissFolderMenu()
        val folder = findFolder(event.folderId) ?: return
        ChatListRepository.setFolderMutedUntil(folder, 0)
      }
      is ChatListEvent.FolderEditClicked -> {
        dismissFolderMenu()
        _actions.send(ChatListAction.OpenChatFolderEditor(event.folderId))
      }
      is ChatListEvent.VisibleRowsChanged -> {
        visibleRows = event.firstIndex..event.lastIndex
        requestVisibleRows()
      }
    }
  }

  private suspend fun perform(action: ChatListMenuAction, threads: List<ChatListRow.Thread>) {
    val threadIds = threads.mapTo(LinkedHashSet()) { it.threadId }

    when (action) {
      ChatListMenuAction.MARK_READ -> {
        ChatListRepository.markRead(threadIds)
        endSelection()
      }
      ChatListMenuAction.MARK_UNREAD -> {
        ChatListRepository.markUnread(threadIds)
        endSelection()
      }
      ChatListMenuAction.PIN -> {
        val toPin = threads.filterNot { it.isPinned }.mapTo(LinkedHashSet()) { it.threadId }
        val limit = ChatListRepository.getPinLimit()
        if (toPin.size + pinnedCount > limit) {
          _actions.send(ChatListAction.ShowPinLimitNotice(limit))
        } else {
          ChatListRepository.pin(toPin)
        }
        endSelection()
      }
      ChatListMenuAction.UNPIN -> {
        ChatListRepository.unpin(threadIds)
        endSelection()
      }
      ChatListMenuAction.MUTE -> {
        muteTargets = threads
        _actions.send(ChatListAction.ShowMuteDialog(threadIds))
      }
      ChatListMenuAction.UNMUTE -> {
        setMutedUntil(threads, until = 0)
      }
      ChatListMenuAction.OPEN_INCOGNITO -> {
        val thread = threads.firstOrNull() ?: return
        _actions.send(ChatListAction.OpenConversation(thread.recipientId, thread.threadId, thread.distributionType, isIncognito = true))
      }
      ChatListMenuAction.SELECT -> {
        applySelection(threads.associateBy { it.threadId })
      }
      ChatListMenuAction.SELECT_ALL -> {
        val current = query.value ?: return
        applySelection(ChatListRepository.getAllThreads(current.folder, current.filterRequest, isArchived).associateBy { it.threadId })
      }
      ChatListMenuAction.ARCHIVE -> {
        setArchived(threadIds, archive = true)
      }
      ChatListMenuAction.UNARCHIVE -> {
        setArchived(threadIds, archive = false)
      }
      ChatListMenuAction.ADD_TO_FOLDER -> {
        _actions.send(ChatListAction.ShowAddToFolderSheet(folders = folders.map { it.record }, threads = threads.filter(ChatListMenus::canAddToFolder)))
      }
      ChatListMenuAction.REMOVE_FROM_FOLDER -> {
        val folderId = selectedFolderId ?: return
        val thread = threads.firstOrNull() ?: return
        ChatListRepository.removeFromFolder(folderId, thread.threadId)
      }
      ChatListMenuAction.DELETE -> {
        _state.update {
          it.copy(
            dialog = ChatListState.Dialog.ConfirmDelete(
              threadIds = threadIds,
              isMultiDevice = ChatListRepository.isMultiDevice(),
              containsActiveGroup = threads.any { thread -> thread.isActiveGroup }
            )
          )
        }
      }
    }
  }

  /**
   * Archives or unarchives chats, holding the screen while it does when there is more than one, and offers to undo it.
   */
  private suspend fun setArchived(threadIds: Set<Long>, archive: Boolean) {
    if (threadIds.size > 1) {
      _state.update { it.copy(dialog = ChatListState.Dialog.Working) }
    }

    ChatListRepository.setArchived(threadIds, archive)

    dismissWorking()
    endSelection()
    _actions.send(if (archive) ChatListAction.ShowArchivedNotice(threadIds) else ChatListAction.ShowUnarchivedNotice(threadIds))
  }

  private suspend fun setMutedUntil(threads: List<ChatListRow.Thread>, until: Long) {
    _state.update { it.copy(dialog = ChatListState.Dialog.Working) }
    ChatListRepository.setMutedUntil(threads.map { it.recipientId }, until)
    endSelection()
    dismissWorking()
  }

  private fun dismissWorking() {
    if (_state.value.dialog == ChatListState.Dialog.Working) {
      _state.update { it.copy(dialog = ChatListState.Dialog.None) }
    }
  }

  private fun toggleSelected(thread: ChatListRow.Thread) {
    applySelection(if (thread.threadId in selected) selected - thread.threadId else selected + (thread.threadId to thread))
  }

  private fun endSelection() {
    applySelection(emptyMap())
  }

  private fun applySelection(selection: Map<Long, ChatListRow.Thread>) {
    selected = selection
    _state.update {
      it.copy(
        selection = selection.keys,
        selectionActions = if (selection.isEmpty()) {
          emptyList()
        } else {
          ChatListMenus.selectionBar(selection.values, isArchived = isArchived, pinnedCount = pinnedCount, pinLimit = ChatListRepository.getPinLimit())
        }
      )
    }
  }

  /**
   * Goes back to showing the list. The limits on which messages a search finds do not outlast the search they were for.
   */
  private fun clearSearch() {
    _state.update { it.copy(isSearchOpen = false, searchQuery = "", searchFilter = SearchFilter.EMPTY) }
  }

  private fun requestVisibleRows() {
    pagingController?.let { controller ->
      controller.onDataNeededAroundIndex(visibleRows.first)
      controller.onDataNeededAroundIndex(visibleRows.last)
    }
  }

  private fun dismissContextMenu() {
    _state.update { it.copy(contextMenuThreadId = null) }
  }

  private suspend fun loadFolders() {
    folders = ChatListRepository.getFolders()
    applyFolders()
  }

  private fun applyFolders() {
    val selectedFolder = folders.firstOrNull { it.record.id == selectedFolderId } ?: folders.firstOrNull()
    val selectedRecord = selectedFolder?.record ?: ChatFolderRecord.getAllChatsFolderForBackup()

    selectedFolderId = selectedFolder?.record?.id
    savedStateHandle[SAVED_FOLDERS] = SavedFolders(folders = folders, selectedFolderId = selectedFolderId, filterRequest = filterRequest)

    val chips = if (isArchived || folders.size <= 1) {
      emptyList()
    } else {
      folders.map { folder ->
        ChatListFolder(
          id = folder.record.id,
          name = folder.record.name,
          isAllChats = folder.record.folderType == ChatFolderRecord.FolderType.ALL,
          unreadCount = folder.unreadCount,
          isEmpty = folder.isEmpty,
          isMuted = folder.isMuted,
          isSelected = folder.record.id == selectedRecord.id
        )
      }
    }

    _state.update { state ->
      state.copy(
        folders = chips,
        folderMenuId = state.folderMenuId?.takeIf { id -> chips.any { it.id == id } },
        isAllChatsFolder = selectedRecord.folderType == ChatFolderRecord.FolderType.ALL,
        filter = filterRequest.filter,
        filterSource = filterRequest.source
      )
    }
    query.value = Query(folder = selectedRecord, filterRequest = filterRequest)
  }

  private fun setFilter(filter: ConversationFilter, source: ConversationFilterSource) {
    if (filterRequest.filter == filter) {
      return
    }

    filterRequest = ConversationFilterRequest(filter, source)

    if (query.value == null) {
      _state.update { it.copy(filter = filter, filterSource = source) }
    } else {
      applyFolders()
    }
  }

  private fun findThread(threadId: Long): ChatListRow.Thread? {
    return _state.value.rows.firstNotNullOfOrNull { row -> (row as? ChatListRow.Thread)?.takeIf { it.threadId == threadId } }
  }

  private fun findFolder(folderId: Long): ChatFolderRecord? = folders.firstOrNull { it.record.id == folderId }?.record

  private fun dismissFolderMenu() {
    _state.update { it.copy(folderMenuId = null) }
  }

  /**
   * Pages [query] into the state until it is replaced by another query, reloading whenever the chat list changes.
   */
  private suspend fun page(query: Query) {
    val seed = _state.value.rows
    val pagedData = ChatListRepository.createPagedData(
      folder = query.folder,
      filterRequest = query.filterRequest,
      isArchived = isArchived,
      initialRows = seed
    )

    pagingController = pagedData.controller
    requestVisibleRows()

    coroutineScope {
      launch {
        ChatListRepository.getChatListChanges().collect { pagedData.controller.onDataInvalidated() }
      }

      launch {
        loadedRecipientIds.collectLatest { recipientIds ->
          ChatListRepository.getRecipientChanges(recipientIds).collect { pagedData.controller.onDataInvalidated() }
        }
      }

      var isFirstPage = true

      pagedData.data.collect { rows ->
        if (rows === seed) {
          return@collect
        }

        _state.update {
          it.copy(
            rows = rows.withUniqueKeys(),
            rowsGeneration = if (isFirstPage) it.rowsGeneration + 1 else it.rowsGeneration,
            isLoaded = it.isLoaded || rows.any { row -> row != null }
          )
        }
        isFirstPage = false
        val threads = rows.filterIsInstance<ChatListRow.Thread>()
        loadedRecipientIds.value = threads.flatMapTo(HashSet()) { it.snippet.referencedRecipientIds + it.recipientId }

        val menuThreadId = _state.value.contextMenuThreadId
        if (menuThreadId != null && threads.none { it.threadId == menuThreadId }) {
          dismissContextMenu()
        }

        if (selected.isNotEmpty()) {
          val loaded = threads.associateBy { it.threadId }
          applySelection(selected.mapValues { (threadId, thread) -> loaded[threadId] ?: thread })
        }

        if (!isArchived && !isOnboardingFinished && rows.size >= ONBOARDED_ROW_COUNT) {
          isOnboardingFinished = true
          ChatListRepository.finishOnboardingIfNeeded()
        }
      }
    }
  }

  /**
   * Pages are loaded one at a time, so a chat that moves between two of them can briefly be in both. The list requires
   * that every row has its own key, so a repeat is treated as not loaded until the next reload sorts it out.
   */
  private fun List<ChatListRow?>.withUniqueKeys(): List<ChatListRow?> {
    val seen = HashSet<Long>(size)
    return map { row -> if (row == null || seen.add(row.key)) row else null }
  }

  @Parcelize
  private data class SavedFolders(
    val folders: List<ChatListFolderData>,
    val selectedFolderId: Long?,
    val filterRequest: ConversationFilterRequest
  ) : Parcelable

  private data class Query(val folder: ChatFolderRecord, val filterRequest: ConversationFilterRequest)
}

/**
 * Time as the wall clock tells it, so that time spent asleep counts towards how stale the dates on screen are.
 */
private object WallClockTimeSource : AbstractLongTimeSource(DurationUnit.MILLISECONDS) {
  override fun read(): Long = System.currentTimeMillis()
}
