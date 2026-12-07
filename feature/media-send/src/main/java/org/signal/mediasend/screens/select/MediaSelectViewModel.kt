/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.mediasend.screens.select

import androidx.lifecycle.viewModelScope
import androidx.paging.InvalidatingPagingSourceFactory
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.signal.core.models.media.Media
import org.signal.core.models.media.MediaFolder
import org.signal.core.ui.compose.EventDrivenViewModel
import org.signal.core.ui.compose.Snackbars
import org.signal.core.util.logging.Log
import org.signal.mediasend.MediaSendDependencies
import org.signal.mediasend.MediaSendFlowEvent
import org.signal.mediasend.MediaSendFlowState
import org.signal.mediasend.MediaSendRepository
import org.signal.mediasend.R
import org.signal.mediasend.SnackbarEvent
import org.signal.mediasend.gallery.GridMedia

/**
 * Drives the select screen, for one appearance of it: either the list of folders, or the contents of a single folder.
 *
 * The gallery and how much of it we are allowed to read are only of interest to this screen, so they live here. The
 * selection is not -- the rest of the flow sends it -- so it arrives as [MediaSelectScreenEvents.ParentStateChanged] and
 * is rendered from a copy in this screen's own state. Anything this screen wants done to it goes back out as a
 * [MediaSendFlowEvent].
 *
 * @param mediaFolder The folder whose contents to show, or null for the list of folders.
 */
internal class MediaSelectViewModel(
  private val parentState: StateFlow<MediaSendFlowState>,
  private val parentEventEmitter: (MediaSendFlowEvent) -> Unit,
  private val mediaFolder: MediaFolder?,
  /** Passed straight through: the rail follows it, and nothing about it is this screen's to decide. */
  val selectionAdditions: Flow<Media>,
  private val repository: MediaSendRepository = MediaSendDependencies.mediaSendRepository
) : EventDrivenViewModel<MediaSelectScreenEvents>(TAG, shouldLogEvents = false) {

  companion object {
    private val TAG = Log.tag(MediaSelectViewModel::class)

    private const val PAGE_SIZE = 60
    private const val INITIAL_LOAD_SIZE = PAGE_SIZE * 2
    private const val MAX_LOADED_ITEMS = 600
  }

  private val _state: MutableStateFlow<MediaSelectState> = MutableStateFlow(
    if (mediaFolder != null) {
      MediaSelectState.Files(
        selectedMediaFolder = mediaFolder,
        selectedMedia = emptyList(),
        recipientId = parentState.value.recipientId
      )
    } else {
      MediaSelectState.Folders(
        mediaFolders = emptyList(),
        selectedMedia = emptyList(),
        recipientId = parentState.value.recipientId
      )
    }
  )

  private val mediaSourceFactory: InvalidatingPagingSourceFactory<Int, Media>? = mediaFolder?.let { folder ->
    InvalidatingPagingSourceFactory { MediaSelectPagingSource(repository, folder.bucketId) }
  }

  private var mayBeStale = false
  private var refreshJob: Job? = null

  val state: StateFlow<MediaSelectState> = _state.asStateFlow()

  /** Selected folder's paged data, or nothing when showing the list of folders. */
  val media: Flow<PagingData<Media>> = if (mediaSourceFactory != null) pagedMedia(mediaSourceFactory) else emptyFlow()

  /** Hosted here, since this is the only screen that asks for the gallery's permissions. */
  val readMediaPermission = MediaPermissionController()

  init {
    parentState
      .distinctUntilChangedBy { it.selectedMedia to it.isSelectionRejected }
      .onEach { onEvent(MediaSelectScreenEvents.ParentStateChanged(it)) }
      .launchIn(viewModelScope)

    refresh()
  }

  override suspend fun processEvent(event: MediaSelectScreenEvents) {
    when (event) {
      is MediaSelectScreenEvents.ParentStateChanged -> _state.update { it.withParentState(event.parentState.selectedMedia, event.parentState.isSelectionRejected) }
      MediaSelectScreenEvents.SelectionRejectionShown -> parentEventEmitter(MediaSendFlowEvent.SelectionRejectionShown)
      is MediaSelectScreenEvents.FolderClick -> event.mediaFolder?.let { parentEventEmitter(MediaSendFlowEvent.NavigateToFiles(it)) }
      is MediaSelectScreenEvents.MediaClick -> applyMediaClickEvent(event.media)
      is MediaSelectScreenEvents.MediaSelected -> {
        val media = fillInUnloadedTiles(event.media)
        if (media.isNotEmpty()) {
          parentEventEmitter(MediaSendFlowEvent.AddMedia(media))
        }
      }
      is MediaSelectScreenEvents.MediaUnselected -> {
        val media = fillInUnloadedTiles(event.media)
        if (media.isNotEmpty()) {
          parentEventEmitter(MediaSendFlowEvent.RemoveMedia(media))
        }
      }
      is MediaSelectScreenEvents.SetFocusedMedia -> parentEventEmitter(MediaSendFlowEvent.SetFocusedMedia(event.media))
      is MediaSelectScreenEvents.ReorderSelectedMedia -> parentEventEmitter(MediaSendFlowEvent.ReorderSelectedMedia(event.fromIndex, event.toIndex))
      MediaSelectScreenEvents.NavigateToEdit -> parentEventEmitter(MediaSendFlowEvent.NavigateToEdit)
      MediaSelectScreenEvents.NavigateToCamera -> parentEventEmitter(MediaSendFlowEvent.NavigateToCamera)
      MediaSelectScreenEvents.NavigateBack -> parentEventEmitter(MediaSendFlowEvent.NavigateBackFromSelect)
      MediaSelectScreenEvents.Paused -> mayBeStale = true
      MediaSelectScreenEvents.Resumed -> {
        if (mayBeStale) {
          refresh()
        }
      }
      MediaSelectScreenEvents.RequestMediaPermissions -> requestReadMediaPermissions(reportDenial = true)
      MediaSelectScreenEvents.SelectMorePhotos -> requestReadMediaPermissions(reportDenial = false)
    }
  }

  override fun onCleared() {
    mediaSourceFactory?.invalidate()
  }

  private fun pagedMedia(sourceFactory: InvalidatingPagingSourceFactory<Int, Media>): Flow<PagingData<Media>> {
    return Pager(
      config = PagingConfig(
        pageSize = PAGE_SIZE,
        initialLoadSize = INITIAL_LOAD_SIZE,
        maxSize = MAX_LOADED_ITEMS,
        enablePlaceholders = true,
        jumpThreshold = PAGE_SIZE * 3
      ),
      pagingSourceFactory = sourceFactory
    ).flow.cachedIn(viewModelScope)
  }

  private fun applyMediaClickEvent(media: Media) {
    if (_state.value.selectedMedia.any { it.uri == media.uri }) {
      parentEventEmitter(MediaSendFlowEvent.RemoveMedia(setOf(media)))
    } else {
      parentEventEmitter(MediaSendFlowEvent.AddMedia(setOf(media)))
    }
  }

  private suspend fun fillInUnloadedTiles(tiles: GridMedia): Set<Media> {
    val unloaded = tiles.filterValues { it == null }.keys
    if (unloaded.isEmpty() || mediaFolder == null) {
      return tiles.values.filterNotNullTo(LinkedHashSet())
    }

    val start = unloaded.min()
    val page = try {
      repository.getMediaPage(mediaFolder.bucketId, start, unloaded.max() - start + 1)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Failed to load the unloaded tiles of a drag, using only the loaded ones.", e)
      emptyList()
    }

    return tiles.mapNotNullTo(LinkedHashSet()) { (position, media) -> media ?: page.getOrNull(position - start) }
  }

  /**
   * Re-reads what this screen shows from the media store, along with the level of access we currently have. Widening
   * selected-photos access adds items to a folder without changing which folder it is, so the contents have to be
   * re-read even when it looks like nothing about the folder has changed.
   */
  private fun refresh() {
    mayBeStale = false

    refreshJob?.cancel()
    refreshJob = viewModelScope.launch {
      val mediaPermissions = MediaPermissions.current()

      val reloaded: MediaSelectState = when (val snapshot = _state.value) {
        is MediaSelectState.Folders -> snapshot.copy(mediaFolders = repository.getFolders())
        is MediaSelectState.Files -> {
          // The paging source follows changes to the media itself, but not permissions changes.
          if (snapshot.mediaPermissions != MediaPermissions.FULL || mediaPermissions != MediaPermissions.FULL) {
            mediaSourceFactory?.invalidate()
          }
          snapshot
        }
      }

      // Only what the parent reports can have changed while we were reading, and that is not ours to overwrite.
      _state.update { current ->
        reloaded
          .withMediaPermissions(mediaPermissions)
          .withParentState(current.selectedMedia, current.isSelectionRejected)
      }
    }
  }

  /**
   * Prompts for the gallery's read permissions and refreshes on any result, granted or not: selected-photos access
   * comes back as a denial of the broad permissions but still changes what we can see.
   */
  private fun requestReadMediaPermissions(reportDenial: Boolean) {
    viewModelScope.launch {
      val denied = readMediaPermission.request(permanentDenialSheet = reportDenial)

      if (reportDenial && denied) {
        parentEventEmitter(
          MediaSendFlowEvent.ShowSnackbar(
            SnackbarEvent(
              message = R.string.MediaSelectScreen__signal_needs_access_to_show_your_photos_and_videos,
              duration = Snackbars.Duration.LONG
            )
          )
        )
      }

      refresh()
    }
  }
}
