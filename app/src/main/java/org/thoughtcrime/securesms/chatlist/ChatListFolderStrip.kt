/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.DropdownMenus
import org.signal.core.ui.compose.SignalPreviewWrapper
import org.signal.emoji.EmojiText
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.main.ScrollTint
import org.thoughtcrime.securesms.main.rememberScrollTint
import org.signal.core.ui.R as CoreUiR

private const val UNREAD_COUNT_ANIMATION_MS = 250
private const val MAX_UNREAD_COUNT = 99
private const val SELECTION_ANIMATION_MS = 350
private const val SELECTION_EDGE_STAGGER = 0.25f

/** Matches the decelerating settle of the `LinearSmoothScroller` that `ConversationListFragment` scrolls its folders with. */
private const val STRIP_SCROLL_MS = 447
private val StripScrollEasing = Easing { fraction -> 1f - (1f - fraction) * (1f - fraction) }

/**
 * The chat folders as a row of chips above the chat list, with a pill behind the selected one.
 *
 * @param scrollTint The tint the top of the pane takes on as the chat list scrolls under it, shared with the toolbar.
 */
@Composable
internal fun ChatListFolderStrip(
  folders: List<ChatListFolder>,
  menuFolderId: Long?,
  scrollTint: ScrollTint,
  onEvent: (ChatListEvent) -> Unit,
  modifier: Modifier = Modifier
) {
  val stripState = rememberLazyListState()
  val selectedIndex = folders.indexOfFirst { it.isSelected }
  // Only the effect reads this, so it has no need to be snapshot state.
  val previousSelectedIndex = remember { IndexHolder(selectedIndex) }
  LaunchedEffect(selectedIndex) {
    val previous = previousSelectedIndex.index
    previousSelectedIndex.index = selectedIndex

    if (selectedIndex >= 0 && previous >= 0 && previous != selectedIndex) {
      val neighbour = if (previous < selectedIndex) minOf(selectedIndex + 1, folders.lastIndex) else maxOf(selectedIndex - 1, 0)
      stripState.reveal(neighbour)
    }
  }

  val selectedFolderId = folders.firstOrNull { it.isSelected }?.id
  val selection = remember { FolderSelection() }
  SideEffect { selection.select(selectedFolderId) }
  LaunchedEffect(selectedFolderId) { selection.animate() }

  LazyRow(
    state = stripState,
    verticalAlignment = Alignment.CenterVertically,
    contentPadding = PaddingValues(start = 16.dp),
    modifier = modifier
      .fillMaxWidth()
      .onGloballyPositioned { selection.strip = it }
      .drawBehind {
        drawRect(scrollTint.barColor)

        selection.bounds()?.let { bounds ->
          clipRect {
            drawRoundRect(color = scrollTint.onBarColor, topLeft = bounds.topLeft, size = bounds.size, cornerRadius = CornerRadius(bounds.height / 2f))
          }
        }
      }
      .heightIn(min = 52.dp)
      .testTag(ChatListTestTags.FOLDER_STRIP)
  ) {
    items(items = folders, key = { it.id }) { folder ->
      DisposableEffect(folder.id) {
        onDispose { selection.chips.remove(folder.id) }
      }

      FolderChip(
        folder = folder,
        isMenuOpen = folder.id == menuFolderId,
        onEvent = onEvent,
        modifier = Modifier
          .padding(top = 8.dp, bottom = 8.dp, end = 16.dp)
          .onGloballyPositioned { chip -> selection.place(folder.id, chip) }
      )
    }
  }
}

private class IndexHolder(var index: Int)

/**
 * The pill behind the selected folder. It slides to a newly selected chip from the previous one, or from wherever it
 * had reached if it was already moving, and jumps when the previous chip is not on screen.
 */
private class FolderSelection {
  val chips = mutableStateMapOf<Long, Rect>()
  var strip: LayoutCoordinates? = null

  private val progress = Animatable(1f)
  private var selectedId by mutableStateOf<Long?>(null)
  private var isStarting by mutableStateOf(false)
  private var startId: Long? = null
  private var startFromTarget: Rect? = null
  private var drawn: Rect? = null

  fun place(folderId: Long, chip: LayoutCoordinates) {
    val strip = strip?.takeIf { it.isAttached } ?: return
    if (!chip.isAttached) {
      return
    }

    val bounds = strip.localBoundingBoxOf(chip, clipBounds = false)
    if (chips[folderId] != bounds) {
      chips[folderId] = bounds
    }
  }

  /**
   * Runs as the selection is applied rather than from [animate], so that the pill is right in the same frame as the
   * chips are.
   */
  fun select(folderId: Long?) {
    val previousId = selectedId
    if (folderId == previousId) {
      return
    }

    val target = folderId?.let { chips[it] }
    val current = drawn
    selectedId = folderId

    when {
      (isStarting || progress.value < 1f) && current != null && target != null -> {
        startId = null
        startFromTarget = current.translate(-target.left, -target.top)
        isStarting = true
      }
      previousId != null && chips.containsKey(previousId) && folderId != null -> {
        startId = previousId
        startFromTarget = null
        isStarting = true
      }
      else -> {
        startId = null
        startFromTarget = null
        isStarting = false
      }
    }
  }

  suspend fun animate() {
    if (isStarting) {
      progress.snapTo(0f)
      isStarting = false
      progress.animateTo(1f, tween(durationMillis = SELECTION_ANIMATION_MS, easing = LinearEasing))
    } else {
      progress.snapTo(1f)
    }
  }

  /** Read in the draw phase, so that animating and scrolling the strip only redraw it. */
  fun bounds(): Rect? {
    val target = selectedId?.let { chips[it] } ?: return null
    val fraction = if (isStarting) 0f else progress.value
    val startChip = startId?.let { chips[it] }
    if (startChip != null) {
      startFromTarget = startChip.translate(-target.left, -target.top)
    }

    val start = startChip ?: startFromTarget?.translate(target.left, target.top)

    val bounds = if (fraction >= 1f || start == null) target else folderSelectionBounds(start, target, fraction)
    drawn = bounds
    return bounds
  }
}

/**
 * The leading edge sets off first and the trailing edge catches up, so the pill stretches toward its destination.
 */
internal fun folderSelectionBounds(start: Rect, target: Rect, fraction: Float): Rect {
  val leading = FastOutSlowInEasing.transform((fraction / (1f - SELECTION_EDGE_STAGGER)).coerceIn(0f, 1f))
  val trailing = FastOutSlowInEasing.transform(((fraction - SELECTION_EDGE_STAGGER) / (1f - SELECTION_EDGE_STAGGER)).coerceIn(0f, 1f))
  val vertical = FastOutSlowInEasing.transform(fraction.coerceIn(0f, 1f))
  val isMovingRight = target.center.x >= start.center.x

  return Rect(
    left = lerp(start.left, target.left, if (isMovingRight) trailing else leading),
    top = lerp(start.top, target.top, vertical),
    right = lerp(start.right, target.right, if (isMovingRight) leading else trailing),
    bottom = lerp(start.bottom, target.bottom, vertical)
  )
}

/**
 * Scrolls just far enough to bring the chip at [index] wholly into view, and not at all if it already is.
 *
 * A chip that is far enough off screen has not been laid out, so how far away it is cannot be read. The strip is
 * stepped towards it until it has been, and put back, all before anything is drawn, and only then scrolled for real.
 */
private suspend fun LazyListState.reveal(index: Int) {
  scroll {
    val step = layoutInfo.viewportSize.width / 2f * if (index > firstVisibleItemIndex) 1 else -1
    var probed = 0f
    while (distanceTo(index) == null) {
      val moved = scrollBy(step)
      if (moved == 0f) {
        break
      }
      probed += moved
    }

    val distance = distanceTo(index, scrolledBy = probed) ?: 0f
    scrollBy(-probed)

    if (distance != 0f) {
      var scrolled = 0f
      animate(initialValue = 0f, targetValue = distance, animationSpec = tween(durationMillis = STRIP_SCROLL_MS, easing = StripScrollEasing)) { value, _ ->
        scrolled += scrollBy(value - scrolled)
      }
    }
  }
}

/**
 * How far the strip has to scroll for the chip at [index] to be wholly in view, or null if the chip is not laid out.
 *
 * @param scrolledBy How far the strip has been moved from where the distance should be measured from.
 */
private fun LazyListState.distanceTo(index: Int, scrolledBy: Float = 0f): Float? {
  val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return null
  val start = item.offset + scrolledBy
  val overshootEnd = start + item.size - layoutInfo.viewportEndOffset

  return when {
    start < 0f -> start
    overshootEnd > 0f -> overshootEnd
    else -> 0f
  }
}

@Composable
private fun FolderChip(
  folder: ChatListFolder,
  isMenuOpen: Boolean,
  onEvent: (ChatListEvent) -> Unit,
  modifier: Modifier = Modifier
) {
  val haptics = LocalHapticFeedback.current

  Box(modifier = modifier) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier
        .combinedClickable(
          interactionSource = null,
          indication = null,
          onClick = { onEvent(ChatListEvent.FolderClicked(folder.id)) },
          onLongClick = {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            onEvent(ChatListEvent.FolderLongClicked(folder.id))
          }
        )
        .semantics { selected = folder.isSelected }
        .heightIn(min = 36.dp)
        .padding(horizontal = 16.dp)
        .testTag(ChatListTestTags.folder(folder.id))
    ) {
      EmojiText(
        text = if (folder.isAllChats) stringResource(R.string.ChatFoldersFragment__all_chats) else folder.name,
        style = MaterialTheme.typography.labelLarge,
        color = if (folder.isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier.testTag(ChatListTestTags.FOLDER_NAME)
      )

      // The animation is only composed while a count is on its way in, which leaves a chip at rest with either the
      // badge alone or nothing at all.
      val unreadBadge = remember { MutableTransitionState(folder.unreadCount > 0) }
      unreadBadge.targetState = folder.unreadCount > 0

      if (unreadBadge.isIdle && unreadBadge.currentState) {
        FolderUnreadCount(folder.unreadCount)
      } else if (unreadBadge.currentState || unreadBadge.targetState) {
        AnimatedVisibility(
          visibleState = unreadBadge,
          enter = expandHorizontally(tween(UNREAD_COUNT_ANIMATION_MS, easing = FastOutSlowInEasing)) +
            fadeIn(tween(UNREAD_COUNT_ANIMATION_MS, easing = FastOutSlowInEasing)) +
            scaleIn(tween(UNREAD_COUNT_ANIMATION_MS, easing = FastOutSlowInEasing), initialScale = 0.6f),
          exit = ExitTransition.None
        ) {
          FolderUnreadCount(folder.unreadCount)
        }
      }
    }

    var hasShownMenu by remember { mutableStateOf(false) }
    if (isMenuOpen) {
      hasShownMenu = true
    }

    if (hasShownMenu) {
      FolderMenu(folder = folder, isMenuOpen = isMenuOpen, onEvent = onEvent)
    }
  }
}

@Composable
private fun FolderUnreadCount(unreadCount: Int) {
  Box(
    contentAlignment = Alignment.Center,
    modifier = Modifier
      .padding(start = 4.dp)
      .background(color = MaterialTheme.colorScheme.primary, shape = RoundedCornerShape(12.5.dp))
      .defaultMinSize(minWidth = 16.dp)
      .padding(horizontal = 4.dp, vertical = 2.dp)
      .testTag(ChatListTestTags.FOLDER_UNREAD_COUNT)
  ) {
    Text(
      text = if (unreadCount > MAX_UNREAD_COUNT) stringResource(R.string.ChatFolderAdapter__99p) else unreadCount.toString(),
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.background,
      maxLines = 1
    )
  }
}

@Composable
private fun FolderMenu(
  folder: ChatListFolder,
  isMenuOpen: Boolean,
  onEvent: (ChatListEvent) -> Unit
) {
  DropdownMenus.Menu(
    expanded = isMenuOpen,
    onDismissRequest = { onEvent(ChatListEvent.FolderMenuDismissed) },
    offsetY = 8.dp
  ) {
    if (folder.unreadCount > 0) {
      FolderMenuItem(R.drawable.symbol_chat_check, R.string.ChatFoldersFragment__mark_all_read, ChatListTestTags.FOLDER_MENU_MARK_ALL_READ) {
        onEvent(ChatListEvent.FolderMarkAllReadClicked(folder.id))
      }
    }

    if (!folder.isEmpty) {
      if (folder.isMuted) {
        FolderMenuItem(R.drawable.symbol_bell_24, R.string.ChatFoldersFragment__unmute_all, ChatListTestTags.FOLDER_MENU_UNMUTE_ALL) {
          onEvent(ChatListEvent.FolderUnmuteAllClicked(folder.id))
        }
      } else {
        FolderMenuItem(R.drawable.symbol_bell_slash_24, R.string.ChatFoldersFragment__mute_all, ChatListTestTags.FOLDER_MENU_MUTE_ALL) {
          onEvent(ChatListEvent.FolderMuteAllClicked(folder.id))
        }
      }
    }

    if (folder.isAllChats) {
      FolderMenuItem(R.drawable.symbol_folder_settings, R.string.conversation_list_fragment__folder_settings, ChatListTestTags.FOLDER_MENU_SETTINGS) {
        onEvent(ChatListEvent.FolderSettingsClicked)
      }
    } else {
      FolderMenuItem(CoreUiR.drawable.symbol_edit_24, R.string.ChatFoldersFragment__edit_folder, ChatListTestTags.FOLDER_MENU_EDIT) {
        onEvent(ChatListEvent.FolderEditClicked(folder.id))
      }
    }
  }
}

@Composable
private fun FolderMenuItem(@DrawableRes iconRes: Int, @StringRes textRes: Int, testTag: String, onClick: () -> Unit) {
  DropdownMenus.Item(
    leadingIconResId = iconRes,
    leadingIconSpacing = 8.dp,
    text = { Text(text = stringResource(textRes)) },
    onClick = onClick,
    modifier = Modifier.testTag(testTag)
  )
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun FolderStripPreview() {
  ChatListFolderStrip(folders = previewFolders(), menuFolderId = null, scrollTint = rememberScrollTint(isScrolled = false), onEvent = {})
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun FolderStripScrolledPreview() {
  ChatListFolderStrip(folders = previewFolders(), menuFolderId = null, scrollTint = rememberScrollTint(isScrolled = true), onEvent = {})
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun FolderStripMenuPreview() {
  ChatListFolderStrip(folders = previewFolders(), menuFolderId = 2, scrollTint = rememberScrollTint(isScrolled = false), onEvent = {})
}

private fun previewFolders(): List<ChatListFolder> {
  return listOf(
    ChatListFolder(id = 1, name = "", isAllChats = true, unreadCount = 12, isSelected = true),
    ChatListFolder(id = 2, name = "Family", isAllChats = false, unreadCount = 3),
    ChatListFolder(id = 3, name = "Work", isAllChats = false, unreadCount = 150, isMuted = true),
    ChatListFolder(id = 4, name = "Climbing gym", isAllChats = false, isEmpty = true)
  )
}
