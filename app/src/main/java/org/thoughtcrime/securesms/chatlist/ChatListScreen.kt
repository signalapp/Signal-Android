/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.Buttons
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.Dialogs
import org.signal.core.ui.compose.SignalPreviewWrapper
import org.signal.core.ui.compose.horizontalGutters
import org.signal.core.ui.getWindowSizeClass
import org.signal.core.ui.isHeightCompact
import org.signal.uicomponents.styledtext.StyledString
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.components.menu.ActionItem
import org.thoughtcrime.securesms.components.menu.SignalBottomActionBar
import org.thoughtcrime.securesms.conversationlist.model.ConversationFilter
import org.thoughtcrime.securesms.main.ScrollTint
import org.thoughtcrime.securesms.main.rememberScrollTint

private const val MOVE_ANIMATION_MS = 200
private const val REMOVE_ANIMATION_MS = 120

/** The gap the selection bar keeps beneath itself, which the navigation bar stands in for in a short window. */
private val SelectionBarBottomMargin = 16.dp

private val MovePlacement = tween<IntOffset>(durationMillis = MOVE_ANIMATION_MS)

/** The rows closing the gap left by a swipe wait a moment before they move, as they did when the row faded out first. */
private val SwipedAwayPlacement = tween<IntOffset>(durationMillis = MOVE_ANIMATION_MS, delayMillis = REMOVE_ANIMATION_MS)

/**
 * A row that was swiped away keeps showing the archive colour it uncovered while the rows below slide up over it,
 * instead of fading out from under them.
 */
private val SwipedAwayFadeOut = keyframes {
  durationMillis = REMOVE_ANIMATION_MS + MOVE_ANIMATION_MS
  1f at 0
  1f at REMOVE_ANIMATION_MS + MOVE_ANIMATION_MS - 1
}

/**
 * The rows last shown, to tell whether the next ones should slide into place.
 */
private class RowsHistory {
  var rows: List<ChatListRow?> = emptyList()
  var generation: Int = -1
  val animateMoves = mutableStateOf(false)
}

/**
 * Fades out the rows that have left the list before the rest close up. The rows that were showing stay up for as long
 * as that takes, and whatever the list has become by then is shown once it is over.
 */
private class RowRemovalFade {
  private var latest: List<ChatListRow?> = emptyList()
  private var shown: List<ChatListRow?> = emptyList()
  private val held = mutableStateOf<List<ChatListRow?>?>(null)

  val fading = mutableStateOf<Set<Long>>(emptySet())
  val alpha = Animatable(1f)

  val isHolding: Boolean get() = held.value != null

  /**
   * @param canFade Whether rows that have gone should fade out. A row that was swiped away has left already, and a
   *   list that has been swapped for another, as when a different folder is chosen, changes without any animation.
   * @param hold Whether to keep showing the rows that are up, for a row that is still sliding off to finish doing so.
   */
  fun rowsToShow(rows: List<ChatListRow?>, canFade: Boolean, hold: Boolean): List<ChatListRow?> {
    if (rows !== latest) {
      if (held.value == null && canFade) {
        val removed = ChatListRowMoves.removedKeys(latest, rows)
        if (removed.isNotEmpty()) {
          held.value = latest
          fading.value = removed
        }
      }
      latest = rows
    }

    if (!hold || shown.isEmpty()) {
      shown = held.value ?: rows
    }

    return shown
  }

  suspend fun fadeOut() {
    alpha.snapTo(1f)
    alpha.animateTo(0f, tween(durationMillis = REMOVE_ANIMATION_MS))
    held.value = null
    fading.value = emptySet()
    alpha.snapTo(1f)
  }
}

/** Room to scroll the end of the list clear of the buttons and megaphone that the main screen floats over it. */
internal val ListBottomPadding = 160.dp

/**
 * The list of chats, or of archived chats, along with the headers, footers and empty states the list is paged with.
 * A list that is showing its start stays there when chats arrive ahead of it. The chat folders sit above the list,
 * and choosing one starts its chats from the top.
 *
 * @param listState Hoisted so that the host can scroll the list and react to how far it has been scrolled.
 * @param header Sits between the chat folders and the list, for what the host has to say that is not about chats.
 * @param searchResults Takes the place of the list while a search has something typed into it.
 */
@Composable
fun ChatListScreen(
  state: ChatListState,
  onEvent: (ChatListEvent) -> Unit,
  modifier: Modifier = Modifier,
  listState: LazyListState = rememberLazyListState(),
  header: @Composable () -> Unit = {},
  scrollTint: ScrollTint = rememberScrollTint(isScrolled = listState.canScrollBackward),
  searchResults: @Composable () -> Unit = {},
  searchOverlay: @Composable () -> Unit = {}
) {
  val currentOnEvent by rememberUpdatedState(onEvent)

  LaunchedEffect(listState) {
    snapshotFlow {
      val visibleItems = listState.layoutInfo.visibleItemsInfo
      (visibleItems.firstOrNull()?.index ?: 0) to (visibleItems.lastOrNull()?.index ?: 0)
    }
      .distinctUntilChanged()
      .collect { (first, last) -> currentOnEvent(ChatListEvent.VisibleRowsChanged(first, last)) }
  }

  val swipedAway = remember { mutableStateListOf<Long>() }
  val swipeDecor = rememberSwipeToArchiveDecor(isUnarchive = state.isArchived)
  val removalFade = remember { RowRemovalFade() }
  var settlingSwipes by remember { mutableIntStateOf(0) }
  val rowsHistory = remember { RowsHistory() }
  val isSameList = rowsHistory.generation == state.rowsGeneration
  val rows = removalFade.rowsToShow(state.rows, canFade = swipedAway.isEmpty() && isSameList, hold = settlingSwipes > 0)

  LaunchedEffect(removalFade.isHolding) {
    if (removalFade.isHolding) {
      removalFade.fadeOut()
    }
  }

  val firstKey = rows.firstOrNull()?.key
  remember(firstKey) {
    Snapshot.withoutReadObservation {
      if (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) {
        listState.requestScrollToItem(0)
      }
    }
    firstKey
  }

  if (rowsHistory.rows !== rows) {
    rowsHistory.animateMoves.value = isSameList && ChatListRowMoves.changedRowMoved(rowsHistory.rows, rows)
    rowsHistory.rows = rows
    rowsHistory.generation = state.rowsGeneration
  }

  val density = LocalDensity.current
  var viewportHeight by remember { mutableIntStateOf(0) }
  val fillHeight = { with(density) { viewportHeight.toDp() } - ListBottomPadding }

  val scope = rememberCoroutineScope()
  val selectedFolderId = state.folders.firstOrNull { it.isSelected }?.id
  var shownFolderId by remember { mutableStateOf(selectedFolderId) }

  LaunchedEffect(selectedFolderId) {
    if (selectedFolderId != shownFolderId) {
      shownFolderId = selectedFolderId
      if (!listState.isScrollInProgress) {
        listState.scrollToItem(0)
      }
    }
  }

  Box(modifier = modifier.fillMaxSize()) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .background(MaterialTheme.colorScheme.background)
    ) {
      if (state.folders.isNotEmpty()) {
        ChatListFolderStrip(
          folders = state.folders,
          menuFolderId = state.folderMenuId,
          scrollTint = scrollTint,
          onEvent = { event ->
            if (event is ChatListEvent.FolderClicked && listState.canScrollBackward) {
              scope.launch { listState.animateScrollToItem(0) }
            }
            onEvent(event)
          }
        )
      }

      header()

      Box(modifier = Modifier.weight(1f)) {
        PullToFilter(
          isFiltered = state.filter != ConversationFilter.OFF,
          enabled = !state.isSearchOpen || state.filter != ConversationFilter.OFF,
          onEvent = onEvent,
          modifier = Modifier.fillMaxSize()
        ) {
          if (state.isShowingSearchResults) {
            Box(
              modifier = Modifier
                .fillMaxSize()
                .testTag(ChatListTestTags.SEARCH_RESULTS)
            ) {
              searchResults()
            }
          } else {
            LazyColumn(
              state = listState,
              contentPadding = PaddingValues(bottom = ListBottomPadding),
              modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { viewportHeight = it.height }
                .verticalScrollbar(listState)
                .testTag(ChatListTestTags.LIST)
            ) {
              itemsIndexed(
                items = rows,
                key = { index, row -> row?.key ?: "placeholder-$index" },
                contentType = { _, row -> row?.let { it::class } }
              ) { _, row ->
                val isSwipedAway = row != null && row.key in swipedAway

                val isFadingOut = row != null && row.key in removalFade.fading.value

                Box(
                  modifier = Modifier
                    .animateItem(
                      fadeInSpec = null,
                      placementSpec = when {
                        swipedAway.isNotEmpty() -> SwipedAwayPlacement
                        rowsHistory.animateMoves.value -> MovePlacement
                        else -> null
                      },
                      fadeOutSpec = if (isSwipedAway) SwipedAwayFadeOut else null
                    )
                    .then(if (isFadingOut) Modifier.graphicsLayer { alpha = removalFade.alpha.value } else Modifier)
                    .then(
                      when {
                        isSwipedAway -> Modifier.zIndex(-1f)
                        swipedAway.isNotEmpty() -> Modifier.background(MaterialTheme.colorScheme.background)
                        else -> Modifier
                      }
                    )
                ) {
                  when (row) {
                    null -> Spacer(modifier = Modifier.height(100.dp))
                    is ChatListRow.Thread -> SwipeToArchive(
                      enabled = !state.isSelecting && row.threadId != state.contextMenuThreadId,
                      decor = swipeDecor,
                      onSwiped = {
                        swipedAway += row.threadId
                        settlingSwipes++
                        scope.launch {
                          delay(SWIPE_SETTLE_DURATION_MS.toLong())
                          settlingSwipes--
                        }
                        scope.launch {
                          delay(SWIPED_AWAY_TIMEOUT_MS)
                          swipedAway -= row.threadId
                        }
                        onEvent(ChatListEvent.ThreadSwiped(row.threadId))
                      }
                    ) {
                      ChatListThreadRow(
                        row = row,
                        isTyping = row.threadId in state.typingThreadIds,
                        isActive = row.recipientId == state.activeRecipientId,
                        isSelecting = state.isSelecting,
                        isSelected = row.threadId in state.selection,
                        menuActions = if (row.threadId == state.contextMenuThreadId) {
                          ChatListMenus.contextMenu(row, isAllChatsFolder = state.isAllChatsFolder, isIncognitoEnabled = state.isIncognitoEnabled)
                        } else {
                          null
                        },
                        timestampTick = state.timestampTick,
                        onEvent = onEvent
                      )
                    }
                    ChatListRow.PinnedHeader -> SectionHeader(
                      text = stringResource(R.string.conversation_list__pinned),
                      modifier = Modifier.testTag(ChatListTestTags.PINNED_HEADER)
                    )
                    ChatListRow.ChatsHeader -> SectionHeader(
                      text = stringResource(R.string.conversation_list__chats),
                      modifier = Modifier.testTag(ChatListTestTags.CHATS_HEADER)
                    )
                    is ChatListRow.ArchivedFooter -> ArchivedFooterRow(row = row, onEvent = onEvent)
                    is ChatListRow.ClearFilterFooter -> ClearFilterFooterRow(row = row, onEvent = onEvent)
                    is ChatListRow.FilterEmpty -> FilterEmptyRow(row = row, fillHeight = fillHeight, onEvent = onEvent)
                    ChatListRow.FolderEmpty -> FolderEmptyRow(fillHeight = fillHeight, onEvent = onEvent)
                    ChatListRow.ArchivedEmpty -> EmptyNotice(
                      text = stringResource(R.string.conversation_list_fragment__archived_chats_will_appear_here),
                      modifier = Modifier.testTag(ChatListTestTags.ARCHIVED_EMPTY)
                    )
                    ChatListRow.Empty -> EmptyNotice(
                      text = stringResource(R.string.conversation_list_fragment__no_chats_yet_get_started_by_messaging_a_friend),
                      modifier = Modifier.testTag(ChatListTestTags.EMPTY)
                    )
                  }
                }
              }
            }
          }
        }

        if (state.isShowingSearchResults) {
          Box(modifier = Modifier.align(Alignment.TopCenter)) {
            searchOverlay()
          }
        }
      }
    }

    val selectionBar = remember { MutableTransitionState(false) }
    selectionBar.targetState = state.selectionActions.isNotEmpty()

    if (selectionBar.currentState || selectionBar.targetState) {
      SelectionBar(
        visibleState = selectionBar,
        actions = state.selectionActions,
        selectedCount = state.selection.size,
        onEvent = onEvent,
        modifier = Modifier.align(Alignment.BottomCenter)
      )
    }
  }

  ChatListDialogs(dialog = state.dialog, onEvent = onEvent)
}

/**
 * What can be done to the selected chats, floating over the end of the list for as long as any are selected.
 */
@Composable
private fun SelectionBar(
  visibleState: MutableTransitionState<Boolean>,
  actions: List<ChatListMenuAction>,
  selectedCount: Int,
  onEvent: (ChatListEvent) -> Unit,
  modifier: Modifier = Modifier
) {
  val currentOnEvent by rememberUpdatedState(onEvent)

  // The bar keeps what it last offered while it slides away, when there is no longer anything selected to offer.
  var shownActions by remember { mutableStateOf(actions) }
  var shownCount by remember { mutableIntStateOf(selectedCount) }
  if (actions.isNotEmpty()) {
    shownActions = actions
    shownCount = selectedCount
  }

  val labels = shownActions.map { it.label(count = shownCount) }
  val items = remember(shownActions, labels) {
    shownActions.mapIndexed { index, action ->
      ActionItem(action.iconRes, labels[index]) { currentOnEvent(ChatListEvent.SelectionActionClicked(action)) }
    }
  }
  val isHeightCompact = LocalResources.current.getWindowSizeClass().isHeightCompact

  SignalBottomActionBar(
    visibleState = visibleState,
    items = items,
    modifier = modifier
      .then(
        if (isHeightCompact) {
          Modifier
            .windowInsetsPadding(WindowInsets.navigationBars)
            .offset(y = SelectionBarBottomMargin)
        } else {
          Modifier
        }
      )
      .testTag(ChatListTestTags.SELECTION_BAR)
  )
}

@Composable
private fun ChatListDialogs(dialog: ChatListState.Dialog, onEvent: (ChatListEvent) -> Unit) {
  when (dialog) {
    ChatListState.Dialog.None -> Unit
    is ChatListState.Dialog.ConfirmDelete -> {
      val count = dialog.threadIds.size
      val body = when {
        dialog.isMultiDevice && dialog.containsActiveGroup -> R.plurals.ConversationListFragment_this_will_permanently_delete_all_n_selected_conversations_linked_device_group
        dialog.isMultiDevice -> R.plurals.ConversationListFragment_this_will_permanently_delete_all_n_selected_conversations_linked_device
        dialog.containsActiveGroup -> R.plurals.ConversationListFragment_this_will_permanently_delete_all_n_selected_conversations_group
        else -> R.plurals.ConversationListFragment_this_will_permanently_delete_all_n_selected_conversations
      }

      Dialogs.SimpleAlertDialog(
        title = pluralStringResource(R.plurals.ConversationListFragment_delete_selected_conversations, count, count),
        body = pluralStringResource(body, count, count),
        confirm = stringResource(R.string.delete),
        dismiss = stringResource(android.R.string.cancel),
        onConfirm = { onEvent(ChatListEvent.DeleteConfirmed) },
        onDeny = { onEvent(ChatListEvent.DialogDismissed) },
        onDismissRequest = { onEvent(ChatListEvent.DialogDismissed) },
        modifier = Modifier.testTag(ChatListTestTags.DELETE_DIALOG)
      )
    }
    is ChatListState.Dialog.Deleting -> {
      Dialogs.IndeterminateProgressDialog(
        title = stringResource(R.string.ConversationListFragment_deleting),
        message = pluralStringResource(R.plurals.ConversationListFragment_deleting_selected_conversations, dialog.count),
        modifier = Modifier.testTag(ChatListTestTags.PROGRESS_DIALOG)
      )
    }
    ChatListState.Dialog.Working -> Dialogs.IndeterminateProgressDialog()
  }
}

@Composable
private fun SectionHeader(text: String, modifier: Modifier = Modifier) {
  Box(
    contentAlignment = Alignment.CenterStart,
    modifier = modifier
      .fillMaxWidth()
      .heightIn(min = 48.dp)
      .horizontalGutters()
      .padding(top = 16.dp, bottom = 12.dp)
  ) {
    Text(
      text = text,
      style = MaterialTheme.typography.titleSmall,
      color = MaterialTheme.colorScheme.onSurface
    )
  }
}

@Composable
private fun ArchivedFooterRow(
  row: ChatListRow.ArchivedFooter,
  onEvent: (ChatListEvent) -> Unit
) {
  Box(
    contentAlignment = Alignment.Center,
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = 70.dp)
      .clickable { onEvent(ChatListEvent.ArchivedChatsClicked) }
      .horizontalGutters()
      .testTag(ChatListTestTags.ARCHIVED_FOOTER)
  ) {
    Text(
      text = stringResource(R.string.ConversationListItemAction_archived_conversations_d, row.archivedCount),
      style = MaterialTheme.typography.labelLarge,
      color = MaterialTheme.colorScheme.onSurface,
      textAlign = TextAlign.Center
    )
  }
}

@Composable
private fun ClearFilterFooterRow(
  row: ChatListRow.ClearFilterFooter,
  onEvent: (ChatListEvent) -> Unit
) {
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = 88.dp)
  ) {
    ClearFilterButton(showTip = row.showTip, onEvent = onEvent)
  }
}

@Composable
private fun FilterEmptyRow(
  row: ChatListRow.FilterEmpty,
  fillHeight: () -> Dp,
  onEvent: (ChatListEvent) -> Unit
) {
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = fillHeight())
      .padding(vertical = 16.dp)
      .testTag(ChatListTestTags.FILTER_EMPTY)
  ) {
    Text(
      text = stringResource(R.string.ConversationListFragment__no_unread_chats),
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = TextAlign.Center,
      modifier = Modifier
        .horizontalGutters()
        .padding(bottom = 8.dp)
    )
    ClearFilterButton(showTip = row.showTip, onEvent = onEvent)
  }
}

@Composable
private fun ClearFilterButton(
  showTip: Boolean,
  onEvent: (ChatListEvent) -> Unit
) {
  Buttons.Small(
    onClick = { onEvent(ChatListEvent.ClearFilterClicked) },
    modifier = Modifier.testTag(ChatListTestTags.CLEAR_FILTER_BUTTON)
  ) {
    Text(text = stringResource(R.string.ConversationListFragment__clear_filter), color = MaterialTheme.colorScheme.onSurfaceVariant)
  }

  if (showTip) {
    Text(
      text = stringResource(R.string.ChatFilter__tip_pull_down),
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = TextAlign.Center,
      modifier = Modifier
        .padding(top = 12.dp)
        .horizontalGutters()
        .testTag(ChatListTestTags.CLEAR_FILTER_TIP)
    )
  }
}

@Composable
private fun FolderEmptyRow(
  fillHeight: () -> Dp,
  onEvent: (ChatListEvent) -> Unit
) {
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = fillHeight())
      .padding(vertical = 16.dp)
      .testTag(ChatListTestTags.FOLDER_EMPTY)
  ) {
    Text(
      text = stringResource(R.string.conversation_list_fragment__no_chats_to_display),
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = TextAlign.Center,
      modifier = Modifier
        .horizontalGutters()
        .padding(bottom = 8.dp)
    )
    Buttons.Small(
      onClick = { onEvent(ChatListEvent.FolderSettingsClicked) },
      modifier = Modifier.testTag(ChatListTestTags.FOLDER_SETTINGS_BUTTON)
    ) {
      Text(text = stringResource(R.string.conversation_list_fragment__folder_settings), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

@Composable
private fun EmptyNotice(text: String, modifier: Modifier = Modifier) {
  Text(
    text = text,
    style = MaterialTheme.typography.bodyLarge,
    color = MaterialTheme.colorScheme.onSurface,
    textAlign = TextAlign.Center,
    modifier = modifier
      .fillMaxWidth()
      .padding(top = 32.dp)
      .padding(horizontal = 32.dp, vertical = 20.dp)
  )
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun ChatListScreenPreview() {
  ChatListScreen(
    state = ChatListState(
      isLoaded = true,
      rows = listOf(
        ChatListRow.PinnedHeader,
        previewThread(1, title = "Parker Family", snippet = "Dinner on Sunday? I can bring dessert.", unreadCount = 3),
        ChatListRow.ChatsHeader,
        previewThread(2, title = "Miles Morales", snippet = "On my way."),
        previewThread(3, title = "", isSelf = true, snippet = "Groceries: eggs, flour, butter"),
        previewThread(4, title = "Gwen Stacy", snippet = "Band practice moved to seven", isForcedUnread = true),
        null,
        ChatListRow.ArchivedFooter(archivedCount = 4)
      )
    ),
    onEvent = {}
  )
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun ChatListScreenEmptyPreview() {
  ChatListScreen(
    state = ChatListState(isLoaded = true, rows = listOf(ChatListRow.Empty)),
    onEvent = {}
  )
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun ChatListScreenFilterEmptyPreview() {
  ChatListScreen(
    state = ChatListState(isLoaded = true, rows = listOf(ChatListRow.FilterEmpty(showTip = true))),
    onEvent = {}
  )
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun ChatListScreenFolderEmptyPreview() {
  ChatListScreen(
    state = ChatListState(isLoaded = true, rows = listOf(ChatListRow.FolderEmpty)),
    onEvent = {}
  )
}

private fun previewThread(
  id: Long,
  title: String,
  snippet: String,
  isSelf: Boolean = false,
  unreadCount: Int = 0,
  isForcedUnread: Boolean = false
): ChatListRow.Thread {
  return ChatListRow.Thread(
    threadId = id,
    recipientId = RecipientId.from(id),
    title = title,
    isSelf = isSelf,
    isPushGroup = false,
    snippet = ChatListSnippet(text = StyledString(snippet)),
    date = System.currentTimeMillis() - id * 3_600_000L,
    isRead = unreadCount == 0 && !isForcedUnread,
    unreadCount = unreadCount,
    distributionType = 0,
    showUnreadCount = unreadCount > 0 || isForcedUnread
  )
}
