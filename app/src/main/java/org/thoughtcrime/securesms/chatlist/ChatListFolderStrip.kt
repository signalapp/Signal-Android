/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.dp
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
private const val STRIP_SCROLL_MS = 150

/**
 * The chat folders as a row of chips above the chat list, with the selected one filled in.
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

  LazyRow(
    state = stripState,
    verticalAlignment = Alignment.CenterVertically,
    contentPadding = PaddingValues(start = 16.dp),
    modifier = modifier
      .fillMaxWidth()
      .drawBehind { drawRect(scrollTint.barColor) }
      .heightIn(min = 52.dp)
      .testTag(ChatListTestTags.FOLDER_STRIP)
  ) {
    items(items = folders, key = { it.id }) { folder ->
      FolderChip(
        folder = folder,
        isMenuOpen = folder.id == menuFolderId,
        selectedColor = scrollTint.onBarColor,
        onEvent = onEvent,
        modifier = Modifier.padding(top = 8.dp, bottom = 8.dp, end = 16.dp)
      )
    }
  }
}

private class IndexHolder(var index: Int)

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
      animate(initialValue = 0f, targetValue = distance, animationSpec = tween(durationMillis = STRIP_SCROLL_MS)) { value, _ ->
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
  selectedColor: Color,
  onEvent: (ChatListEvent) -> Unit,
  modifier: Modifier = Modifier
) {
  val haptics = LocalHapticFeedback.current

  Box(modifier = modifier) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier
        .clip(RoundedCornerShape(30.dp))
        .background(if (folder.isSelected) selectedColor else Color.Transparent)
        .combinedClickable(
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
