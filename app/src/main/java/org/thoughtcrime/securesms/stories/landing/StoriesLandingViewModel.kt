/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.stories.landing

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.EventDrivenViewModel
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.database.model.StoryViewState
import org.thoughtcrime.securesms.stories.StoryViewerArgs
import org.thoughtcrime.securesms.stories.landing.StoriesLandingState.StoryRow
import org.thoughtcrime.securesms.stories.landing.StoriesLandingState.Thumbnail
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Drives [StoriesLandingScreen].
 */
class StoriesLandingViewModel(
  private val timeSource: TimeSource = TimeSource.Monotonic
) : EventDrivenViewModel<StoriesLandingEvent>(TAG) {

  companion object {
    private val TAG = Log.tag(StoriesLandingViewModel::class)
    private val ACTIVITY_LAUNCH_DEBOUNCE = 1.seconds
  }

  private val _state = MutableStateFlow(StoriesLandingState(selfRecipientId = StoriesLandingRepository.getSelfRecipientId()))
  private val _actions = Channel<StoriesLandingAction>(Channel.BUFFERED)

  val state: StateFlow<StoriesLandingState> = _state.asStateFlow()
  val actions: Flow<StoriesLandingAction> = _actions.receiveAsFlow()

  /**
   * When we last launched an activity, so a second tap before it covers the screen doesn't launch another.
   * Cleared when the screen resumes, and expires on its own in case the launch never pauses this screen.
   */
  private var lastActivityLaunch: TimeMark? = null

  init {
    viewModelScope.launch {
      StoriesLandingRepository.getStories().collect { stories ->
        _state.update { it.copy(stories = stories, isLoaded = true) }
      }
    }
  }

  override suspend fun processEvent(event: StoriesLandingEvent) {
    when (event) {
      StoriesLandingEvent.ScreenResumed -> {
        lastActivityLaunch = null
        StoriesLandingRepository.markStoriesRead()
        StoriesLandingRepository.markFailedStoriesNotified()
        StoriesLandingRepository.scheduleStoryExpiration()
      }
      is StoriesLandingEvent.SearchQueryChanged -> {
        _state.update { it.copy(searchQuery = event.query) }
      }
      is StoriesLandingEvent.StoryClicked -> {
        openStory(event.recipientId, isFromInfoContextMenuAction = false)
      }
      is StoriesLandingEvent.StoryLongClicked -> {
        _state.update { it.copy(contextMenuRecipientId = event.recipientId) }
      }
      StoriesLandingEvent.ContextMenuDismissed -> {
        dismissContextMenu()
      }
      StoriesLandingEvent.AddStoryClicked -> {
        _actions.send(StoriesLandingAction.OpenStoryCapture)
      }
      StoriesLandingEvent.HiddenStoriesHeaderClicked -> {
        _state.update { it.copy(isHiddenContentVisible = !it.isHiddenContentVisible) }
      }
      is StoriesLandingEvent.HideStoryClicked -> {
        dismissContextMenu()
        val row = findRow(event.recipientId) ?: return
        _state.update { it.copy(dialog = StoriesLandingState.Dialog.ConfirmHide(row.recipientId, row.shortName)) }
      }
      StoriesLandingEvent.HideStoryConfirmed -> {
        val dialog = _state.value.dialog as? StoriesLandingState.Dialog.ConfirmHide ?: return
        _state.update { it.copy(dialog = StoriesLandingState.Dialog.None) }
        StoriesLandingRepository.setHideStory(dialog.recipientId, hideStory = true)
        _actions.send(StoriesLandingAction.ShowStoryHidden)
      }
      is StoriesLandingEvent.UnhideStoryClicked -> {
        dismissContextMenu()
        StoriesLandingRepository.setHideStory(event.recipientId, hideStory = false)
      }
      is StoriesLandingEvent.ForwardStoryClicked -> {
        dismissContextMenu()
        val row = findRow(event.recipientId) ?: return
        val message = StoriesLandingRepository.getConversationMessage(row.primaryStory.messageId, row.recipientId) ?: return
        _actions.send(StoriesLandingAction.ForwardStory(message))
      }
      is StoriesLandingEvent.ShareStoryClicked -> {
        sendForPrimaryStory(event.recipientId) { (it as? MmsMessageRecord)?.let(StoriesLandingAction::ShareStory) }
      }
      is StoriesLandingEvent.DeleteStoryClicked -> {
        sendForPrimaryStory(event.recipientId) { StoriesLandingAction.DeleteStory(it) }
      }
      is StoriesLandingEvent.SaveStoryClicked -> {
        sendForPrimaryStory(event.recipientId) { StoriesLandingAction.SaveStory(it) }
      }
      is StoriesLandingEvent.GoToChatClicked -> {
        dismissContextMenu()
        launchActivity(StoriesLandingAction.OpenConversation(event.recipientId))
      }
      is StoriesLandingEvent.InfoClicked -> {
        dismissContextMenu()
        openStory(event.recipientId, isFromInfoContextMenuAction = true)
      }
      StoriesLandingEvent.ResendConfirmed -> {
        val dialog = _state.value.dialog as? StoriesLandingState.Dialog.ConfirmResend ?: return
        _state.update { it.copy(dialog = StoriesLandingState.Dialog.None) }
        val record = StoriesLandingRepository.getMessageRecord(dialog.messageId) ?: return
        StoriesLandingRepository.resend(record)
      }
      StoriesLandingEvent.DialogDismissed -> {
        _state.update { it.copy(dialog = StoriesLandingState.Dialog.None) }
      }
    }
  }

  private suspend fun openStory(recipientId: RecipientId, isFromInfoContextMenuAction: Boolean) {
    val row = findRow(recipientId) ?: return
    val story = row.primaryStory

    when {
      row.kind == StoryRow.Kind.MY_STORY -> {
        _actions.send(StoriesLandingAction.OpenMyStories)
      }
      story.isOutgoing && story.isFailed && story.isIdentityMismatchFailure -> {
        val record = StoriesLandingRepository.getMessageRecord(story.messageId) ?: return
        _actions.send(StoriesLandingAction.ShowSafetyNumberChange(record))
      }
      story.isOutgoing && story.isFailed -> {
        _state.update { it.copy(dialog = StoriesLandingState.Dialog.ConfirmResend(story.messageId)) }
      }
      else -> {
        launchActivity(StoriesLandingAction.OpenStoryViewer(row.recipientId, createViewerArgs(row, isFromInfoContextMenuAction)))
      }
    }
  }

  private fun createViewerArgs(row: StoryRow, isFromInfoContextMenuAction: Boolean): StoryViewerArgs {
    val isUnviewed = row.viewState == StoryViewState.UNVIEWED
    val thumbnail = row.primaryStory.thumbnail

    return StoryViewerArgs(
      recipientId = row.recipientId,
      storyId = -1L,
      isInHiddenStoryMode = row.isHidden,
      storyThumbTextModel = (thumbnail as? Thumbnail.Text)?.model,
      storyThumbUri = (thumbnail as? Thumbnail.Media)?.uri,
      storyThumbBlur = (thumbnail as? Thumbnail.Media)?.blur,
      recipientIds = _state.value.stories
        .filter { it.isHidden == row.isHidden }
        .filter { !isUnviewed || it.viewState == StoryViewState.UNVIEWED }
        .map { it.recipientId },
      isFromInfoContextMenuAction = isFromInfoContextMenuAction,
      isJumpToUnviewed = isUnviewed
    )
  }

  private suspend fun sendForPrimaryStory(recipientId: RecipientId, createAction: (MessageRecord) -> StoriesLandingAction?) {
    dismissContextMenu()
    val row = findRow(recipientId) ?: return
    val record = StoriesLandingRepository.getMessageRecord(row.primaryStory.messageId) ?: return
    val action = createAction(record) ?: return
    _actions.send(action)
  }

  private suspend fun launchActivity(action: StoriesLandingAction) {
    val lastLaunch = lastActivityLaunch
    if (lastLaunch != null && lastLaunch.elapsedNow() < ACTIVITY_LAUNCH_DEBOUNCE) {
      return
    }

    lastActivityLaunch = timeSource.markNow()
    _actions.send(action)
  }

  private fun dismissContextMenu() {
    _state.update { it.copy(contextMenuRecipientId = null) }
  }

  private fun findRow(recipientId: RecipientId): StoryRow? {
    return _state.value.stories.firstOrNull { it.recipientId == recipientId }
  }
}
