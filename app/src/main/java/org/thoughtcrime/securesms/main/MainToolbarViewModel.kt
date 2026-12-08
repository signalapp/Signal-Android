/*
 * Copyright 2025 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.main

import androidx.annotation.ColorInt
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.reactivex.rxjava3.core.Flowable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.rx3.asFlowable
import kotlinx.coroutines.withContext
import org.signal.core.util.concurrent.SignalDispatchers
import org.thoughtcrime.securesms.backup.v2.BackupRepository
import org.thoughtcrime.securesms.calls.log.CallLogFilter
import org.thoughtcrime.securesms.conversationlist.model.ConversationFilter
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.recipients.Recipient

class MainToolbarViewModel : ViewModel() {
  private val internalStateFlow = MutableStateFlow(MainToolbarState())
  private val internalEvents = MutableSharedFlow<Event>()

  val state: StateFlow<MainToolbarState> = internalStateFlow

  fun refresh() {
    viewModelScope.launch {
      val self = withContext(SignalDispatchers.Default) {
        Recipient.self().resolve()
      }

      internalStateFlow.update {
        it.copy(self = self)
      }
    }

    internalStateFlow.update {
      it.copy(
        hasFailedBackups = BackupRepository.shouldDisplayBackupFailedIndicator() || BackupRepository.shouldDisplayBackupAlreadyRedeemedIndicator(),
        isOutOfRemoteStorageSpace = BackupRepository.shouldDisplayOutOfRemoteStorageSpaceUx(),
        hasPassphrase = !SignalStore.settings.passphraseDisabled
      )
    }
  }

  fun emitEvent(event: Event) {
    viewModelScope.launch {
      internalEvents.emit(event)
    }
  }

  /**
   * Has the toolbar take its colour straight from [tint], so that it changes in the same frame as everything else
   * reading it.
   */
  fun setScrollTint(tint: ScrollTint) {
    internalStateFlow.update { it.copy(scrollTint = tint) }
  }

  /**
   * Stops following [tint], unless another pane has shared its own since. The toolbar keeps the colour it had.
   */
  fun clearScrollTint(tint: ScrollTint) {
    internalStateFlow.update {
      if (it.scrollTint === tint) it.copy(scrollTint = null, toolbarColor = tint.barColor) else it
    }
  }

  fun setToolbarColor(@ColorInt color: Int) {
    internalStateFlow.update {
      it.copy(toolbarColor = Color(color))
    }
  }

  fun setSearchQuery(query: String) {
    internalStateFlow.update {
      it.copy(searchQuery = query)
    }

    viewModelScope.launch {
      internalEvents.emit(Event.Search.Query(query))
    }
  }

  fun setActionModeCount(count: Int) {
    internalStateFlow.update {
      it.copy(actionModeCount = count)
    }
  }

  fun isInActionMode(): Boolean = state.value.mode == MainToolbarMode.ACTION_MODE

  fun presentToolbarForConversationListFragment() {
    setToolbarMode(MainToolbarMode.FULL, destination = MainListRoute.Chats, overwriteExtraMode = false)
  }

  fun presentToolbarForConversationListArchiveFragment() {
    setToolbarMode(MainToolbarMode.BASIC, destination = MainListRoute.Chats)
  }

  fun presentToolbarForStoriesLanding() {
    setToolbarMode(MainToolbarMode.FULL, destination = MainListRoute.Stories)
  }

  fun presentToolbarForCallLogFragment() {
    setToolbarMode(MainToolbarMode.FULL, destination = MainListRoute.Calls)
  }

  fun presentToolbarForMultiselect() {
    setToolbarMode(MainToolbarMode.ACTION_MODE)
  }

  fun presentToolbarForCurrentDestination() {
    when (state.value.destination) {
      MainListRoute.Archive -> setToolbarMode(MainToolbarMode.BASIC)
      else -> setToolbarMode(MainToolbarMode.FULL)
    }
  }

  @JvmOverloads
  fun setToolbarMode(
    mode: MainToolbarMode,
    destination: MainListRoute? = null,
    overwriteExtraMode: Boolean = true
  ) {
    val previousMode = internalStateFlow.value.mode
    val newMode = if ((previousMode == MainToolbarMode.SEARCH || previousMode == MainToolbarMode.ACTION_MODE) && !overwriteExtraMode) {
      previousMode
    } else {
      mode
    }

    val newSearchQuery = if (previousMode == MainToolbarMode.SEARCH && !overwriteExtraMode) {
      internalStateFlow.value.searchQuery
    } else {
      ""
    }

    internalStateFlow.update {
      it.copy(mode = newMode, destination = destination ?: it.destination, searchQuery = newSearchQuery)
    }

    emitPossibleSearchStateChangeEvent(previousMode, newMode)
  }

  fun setProxyState(proxyState: MainToolbarState.ProxyState) {
    internalStateFlow.update {
      it.copy(proxyState = proxyState)
    }
  }

  fun setNotificationProfileEnabled(hasEnabledNotificationProfile: Boolean) {
    internalStateFlow.update {
      it.copy(hasEnabledNotificationProfile = hasEnabledNotificationProfile)
    }
  }

  fun setShowNotificationProfilesTooltip(showNotificationProfilesTooltip: Boolean) {
    internalStateFlow.update {
      it.copy(showNotificationProfilesTooltip = showNotificationProfilesTooltip)
    }
  }

  fun setHasUnreadPayments(hasUnreadPayments: Boolean) {
    internalStateFlow.update {
      it.copy(hasUnreadPayments = hasUnreadPayments)
    }
  }

  fun setChatFilter(conversationFilter: ConversationFilter) {
    internalStateFlow.update {
      it.copy(chatFilter = conversationFilter)
    }

    viewModelScope.launch {
      when (conversationFilter) {
        ConversationFilter.UNREAD -> internalEvents.emit(Event.Chats.ApplyFilter)
        else -> internalEvents.emit(Event.Chats.ClearFilter)
      }
    }
  }

  fun setCallLogFilter(callLogFilter: CallLogFilter) {
    internalStateFlow.update {
      it.copy(callFilter = callLogFilter)
    }

    viewModelScope.launch {
      when (callLogFilter) {
        CallLogFilter.MISSED -> internalEvents.emit(Event.CallLog.ApplyFilter)
        else -> internalEvents.emit(Event.CallLog.ClearFilter)
      }
    }
  }

  fun getSearchEventsFlowable(): Flowable<Event.Search> {
    return internalEvents.filterIsInstance(Event.Search::class).asFlowable()
  }

  fun getCallLogEventsFlowable(): Flowable<Event.CallLog> {
    return internalEvents.filterIsInstance(Event.CallLog::class).asFlowable()
  }

  fun getChatEventsFlowable(): Flowable<Event.Chats> {
    return internalEvents.filterIsInstance(Event.Chats::class).asFlowable()
  }

  fun clearCallHistory() {
    viewModelScope.launch {
      internalEvents.emit(Event.CallLog.ClearHistory)
    }
  }

  fun markAllMessagesRead() {
    MainToolbarRepository.markAllMessagesRead()
  }

  fun setSearchHint(@StringRes hint: Int) {
    internalStateFlow.update {
      it.copy(searchHint = hint)
    }
  }

  fun setHasActiveSearchFilter(hasActiveSearchFilter: Boolean) {
    internalStateFlow.update {
      it.copy(hasActiveSearchFilter = hasActiveSearchFilter)
    }
  }

  private fun emitPossibleSearchStateChangeEvent(previousMode: MainToolbarMode, mode: MainToolbarMode) {
    if (previousMode == MainToolbarMode.SEARCH && mode != MainToolbarMode.SEARCH) {
      emitEvent(Event.Search.Close)
    } else if (mode == MainToolbarMode.SEARCH && previousMode != MainToolbarMode.SEARCH) {
      emitEvent(Event.Search.Open)
    }
  }

  sealed interface Event {
    sealed interface Search : Event {
      data object Open : Search
      data object Close : Search
      data class Query(val query: String) : Search
    }

    sealed interface Chats : Event {
      data object ApplyFilter : Chats
      data object ClearFilter : Chats
      data object CloseArchive : Chats
      data object CloseActionMode : Chats
      data object ShowSearchFilter : Chats
    }

    sealed interface CallLog : Event {
      data object ApplyFilter : CallLog
      data object ClearFilter : CallLog
      data object ClearHistory : CallLog
    }
  }
}
