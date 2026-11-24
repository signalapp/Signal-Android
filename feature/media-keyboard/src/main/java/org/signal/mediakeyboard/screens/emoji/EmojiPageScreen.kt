/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.mediakeyboard.screens.emoji

import android.graphics.drawable.Drawable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.google.accompanist.drawablepainter.rememberDrawablePainter
import org.signal.core.ui.compose.CollapsingBarsState
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.IconButtons
import org.signal.core.ui.compose.SignalIcons
import org.signal.core.ui.compose.SignalPreviewWrapper
import org.signal.core.ui.compose.plus
import org.signal.mediakeyboard.R
import org.signal.mediakeyboard.data.EmojiCategoryPage
import org.signal.mediakeyboard.data.EmojiKeyboardCategory
import org.signal.mediakeyboard.data.KeyboardEmoji
import org.signal.mediakeyboard.screens.CollapsingHeaderLayout
import org.signal.mediakeyboard.screens.GRID_CONTENT_PADDING
import org.signal.mediakeyboard.screens.MediaKeyboardSearchField
import org.signal.mediakeyboard.screens.PinnedRailLayout
import org.signal.mediakeyboard.screens.SEARCH_FIELD_SPACING
import java.text.BreakIterator

/**
 * Emoji are drawn at the size the design calls for, in cells big enough to tap. The gutters the design shows are the
 * room left over in each cell around its emoji rather than gaps between the cells, so the whole cell takes the tap
 * while the emoji still sit the designed distance apart.
 */
private val EMOJI_SIZE = 36.dp
private val EMOJI_CELL_MIN_SIZE = 48.dp

/**
 * @param onSearchClicked Opens search in place, which the host owns since it needs the system keyboard.
 * @param onSearchFieldRevealedChange Reports whether the grid is scrolled far enough up to show the
 *   search field, so the top bar can drop its now-redundant search icon.
 * @param barsState For a host with its own chrome and search field, which collapse with the category rail.
 * @param contentPadding Padding the grid scrolls behind, clear of the host's chrome.
 * @param gridState The emoji grid's scroll state.
 * @param searchResultsGridState The search results grid's scroll state.
 * @param railLeadingContent Shown at the start of the category rail.
 * @param searchFieldFocused Whether the host's search field has focus. The variation selector then leaves focus with
 *   it, so the system keyboard stays up.
 */
@Composable
fun EmojiPageScreen(
  state: EmojiPageState,
  onEvent: (EmojiPageScreenEvents) -> Unit,
  modifier: Modifier = Modifier,
  getEmojiDrawable: (String) -> Drawable? = { null },
  onSearchClicked: () -> Unit = {},
  onSearchFieldRevealedChange: (Boolean) -> Unit = {},
  barsState: CollapsingBarsState? = null,
  contentPadding: PaddingValues = PaddingValues(),
  gridState: LazyGridState = rememberLazyGridState(),
  searchResultsGridState: LazyGridState = rememberLazyGridState(),
  railLeadingContent: (@Composable () -> Unit)? = null,
  searchFieldFocused: Boolean = false
) {
  val searching = state.searchResults != null

  PinnedRailLayout(
    rail = if (searching) {
      null
    } else {
      { EmojiCategoryRail(state = state, onEvent = onEvent, leadingContent = railLeadingContent) }
    },
    modifier = modifier,
    barsState = barsState
  ) { railPadding ->
    if (searching) {
      EmojiSearchResults(
        state = state,
        onEvent = onEvent,
        getEmojiDrawable = getEmojiDrawable,
        variationSelectorFocusable = !searchFieldFocused,
        contentPadding = contentPadding + railPadding,
        gridState = searchResultsGridState
      )
    } else {
      EmojiGrid(
        state = state,
        onEvent = onEvent,
        getEmojiDrawable = getEmojiDrawable,
        onSearchClicked = onSearchClicked,
        onSearchFieldRevealedChange = onSearchFieldRevealedChange,
        hostOwnsSearch = barsState != null,
        variationSelectorFocusable = !searchFieldFocused,
        contentPadding = contentPadding + railPadding,
        gridState = gridState
      )
    }
  }
}

@Composable
private fun EmojiCategoryRail(
  state: EmojiPageState,
  onEvent: (EmojiPageScreenEvents) -> Unit,
  leadingContent: (@Composable () -> Unit)?
) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 8.dp)
  ) {
    leadingContent?.invoke()

    LazyRow(
      horizontalArrangement = Arrangement.spacedBy(4.dp),
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier.weight(1f)
    ) {
      items(state.pages, key = { it.category.key }) { page ->
        CategoryButton(
          category = page.category,
          selected = page.category == state.selectedCategory,
          onClick = { onEvent(EmojiPageScreenEvents.CategorySelected(page.category)) }
        )
      }
    }
  }
}

@Composable
private fun CategoryButton(
  category: EmojiKeyboardCategory,
  selected: Boolean,
  onClick: () -> Unit
) {
  IconButtons.IconToggleButton(
    checked = selected,
    onCheckedChange = { onClick() },
    size = 36.dp,
    shape = RoundedCornerShape(12.dp),
    modifier = Modifier.padding(vertical = 8.dp).size(32.dp),
    colors = IconButtons.iconToggleButtonColors(
      checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
      checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
      containerColor = Color.Transparent,
      contentColor = MaterialTheme.colorScheme.onSurface
    )
  ) {
    Icon(
      imageVector = category.icon(),
      contentDescription = stringResource(category.label)
    )
  }
}

@Composable
private fun EmojiGrid(
  state: EmojiPageState,
  onEvent: (EmojiPageScreenEvents) -> Unit,
  getEmojiDrawable: (String) -> Drawable?,
  onSearchClicked: () -> Unit,
  onSearchFieldRevealedChange: (Boolean) -> Unit,
  hostOwnsSearch: Boolean,
  variationSelectorFocusable: Boolean,
  contentPadding: PaddingValues,
  gridState: LazyGridState,
  modifier: Modifier = Modifier
) {
  val headerIndices = remember(state.pages) {
    var index = 0
    buildMap {
      state.pages.forEach { page ->
        put(page.category, index)
        index += 1 + page.emoji.size
      }
    }
  }

  // Start scrolled just past the first section header so more content is visible; scrolling up
  // still reveals it. A host with its own chrome has room to show it.
  LaunchedEffect(state.pages.isNotEmpty()) {
    if (state.pages.isNotEmpty() && !hostOwnsSearch) {
      gridState.scrollToItem(1)
    }
  }

  LaunchedEffect(state.scrollTarget) {
    val target = state.scrollTarget ?: return@LaunchedEffect
    headerIndices[target]?.let { gridState.scrollToItem(it) }
    onEvent(EmojiPageScreenEvents.ScrollTargetConsumed)
  }

  val visibleCategory by remember(state.pages, headerIndices) {
    derivedStateOf {
      val firstVisible = gridState.firstVisibleItemIndex
      state.pages
        .lastOrNull { page -> (headerIndices[page.category] ?: Int.MAX_VALUE) <= firstVisible }
        ?.category
    }
  }

  LaunchedEffect(visibleCategory) {
    visibleCategory?.let { onEvent(EmojiPageScreenEvents.VisibleCategoryChanged(it)) }
  }

  CollapsingHeaderLayout(
    header = {
      if (!hostOwnsSearch) {
        MediaKeyboardSearchField(
          hint = stringResource(R.string.MediaKeyboard__search_emoji),
          onClick = onSearchClicked,
          modifier = Modifier.padding(bottom = SEARCH_FIELD_SPACING)
        )
      }
    },
    onRevealedChange = onSearchFieldRevealedChange,
    modifier = modifier
  ) {
    LazyVerticalGrid(
      columns = GridCells.Adaptive(minSize = EMOJI_CELL_MIN_SIZE),
      state = gridState,
      contentPadding = GRID_CONTENT_PADDING + contentPadding,
      modifier = Modifier.fillMaxWidth()
    ) {
      state.pages.forEach { page ->
        item(key = "header:${page.category.key}", span = { GridItemSpan(maxLineSpan) }) {
          Text(
            text = stringResource(page.category.label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp)
          )
        }

        page.emoji.forEachIndexed { index, emoji ->
          val cellKey = "${page.category.key}:$index"
          item(key = cellKey) {
            EmojiCell(
              emoji = emoji,
              display = state.displayEmoji(emoji),
              cellKey = cellKey,
              showVariationSelector = state.isVariationSelectorShownFor(cellKey, emoji),
              variationSelectorFocusable = variationSelectorFocusable,
              onEvent = onEvent,
              getEmojiDrawable = getEmojiDrawable,
              modifier = Modifier.aspectRatio(1f)
            )
          }
        }
      }
    }
  }
}

@Composable
private fun EmojiSearchResults(
  state: EmojiPageState,
  onEvent: (EmojiPageScreenEvents) -> Unit,
  getEmojiDrawable: (String) -> Drawable?,
  variationSelectorFocusable: Boolean,
  contentPadding: PaddingValues,
  gridState: LazyGridState
) {
  val results = state.searchResults ?: return

  LaunchedEffect(results) {
    gridState.requestScrollToItem(0)
  }

  if (results.isEmpty()) {
    Box(
      contentAlignment = Alignment.Center,
      modifier = Modifier
        .fillMaxSize()
        .padding(contentPadding)
    ) {
      if (state.searchQuery.isNotBlank()) {
        Text(
          text = stringResource(R.string.MediaKeyboard__no_results_found),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center
        )
      }
    }
  } else {
    LazyVerticalGrid(
      columns = GridCells.Adaptive(minSize = EMOJI_CELL_MIN_SIZE),
      state = gridState,
      contentPadding = GRID_CONTENT_PADDING + contentPadding,
      modifier = Modifier.fillMaxSize()
    ) {
      results.forEachIndexed { index, emoji ->
        val cellKey = "search:$index"
        item(key = cellKey) {
          EmojiCell(
            emoji = emoji,
            display = state.displayEmoji(emoji),
            cellKey = cellKey,
            showVariationSelector = state.isVariationSelectorShownFor(cellKey, emoji),
            variationSelectorFocusable = variationSelectorFocusable,
            onEvent = onEvent,
            getEmojiDrawable = getEmojiDrawable,
            modifier = Modifier.aspectRatio(1f)
          )
        }
      }
    }
  }
}

/**
 * A single row of emoji search results, for a search that shares the screen with the system keyboard. With nothing
 * searched for yet, offers recents instead.
 */
@Composable
internal fun EmojiSearchResultsRow(
  state: EmojiPageState,
  onEvent: (EmojiPageScreenEvents) -> Unit,
  getEmojiDrawable: (String) -> Drawable?,
  modifier: Modifier = Modifier
) {
  val results = state.searchResults ?: state.pages.firstOrNull { it.category == EmojiKeyboardCategory.RECENTS }?.emoji.orEmpty()

  Box(
    contentAlignment = Alignment.CenterStart,
    modifier = modifier
      .fillMaxWidth()
      .height(EMOJI_CELL_MIN_SIZE + 8.dp)
  ) {
    if (results.isEmpty()) {
      if (state.searchQuery.isNotBlank()) {
        Text(
          text = stringResource(R.string.MediaKeyboard__no_results_found),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center,
          modifier = Modifier.fillMaxWidth()
        )
      }
    } else {
      LazyRow(
        contentPadding = PaddingValues(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        itemsIndexed(results, key = { index, _ -> "search-row:$index" }) { index, emoji ->
          val cellKey = "search-row:$index"
          EmojiCell(
            emoji = emoji,
            display = state.displayEmoji(emoji),
            cellKey = cellKey,
            showVariationSelector = state.isVariationSelectorShownFor(cellKey, emoji),
            variationSelectorFocusable = false,
            onEvent = onEvent,
            getEmojiDrawable = getEmojiDrawable,
            modifier = Modifier.size(EMOJI_CELL_MIN_SIZE)
          )
        }
      }
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EmojiCell(
  emoji: KeyboardEmoji,
  display: String,
  cellKey: String,
  showVariationSelector: Boolean,
  onEvent: (EmojiPageScreenEvents) -> Unit,
  getEmojiDrawable: (String) -> Drawable?,
  modifier: Modifier = Modifier,
  variationSelectorFocusable: Boolean = true
) {
  Box(
    contentAlignment = Alignment.Center,
    modifier = modifier
      .clip(CircleShape)
      .combinedClickable(
        onClick = { onEvent(EmojiPageScreenEvents.EmojiClicked(emoji)) },
        onLongClick = { onEvent(EmojiPageScreenEvents.EmojiLongPressed(cellKey, emoji)) }
      )
  ) {
    EmojiImage(emoji = display, getEmojiDrawable = getEmojiDrawable)

    if (emoji.hasVariations) {
      Box(
        modifier = Modifier
          .align(Alignment.BottomEnd)
          .padding(5.dp)
          .size(4.dp)
          .background(MaterialTheme.colorScheme.outline, CircleShape)
      )
    }

    if (showVariationSelector) {
      VariationSelectorPopup(
        emoji = emoji,
        focusable = variationSelectorFocusable,
        onEvent = onEvent,
        getEmojiDrawable = getEmojiDrawable
      )
    }
  }
}

@Composable
private fun VariationSelectorPopup(
  emoji: KeyboardEmoji,
  focusable: Boolean,
  onEvent: (EmojiPageScreenEvents) -> Unit,
  getEmojiDrawable: (String) -> Drawable?
) {
  val yOffset = with(LocalDensity.current) { -56.dp.roundToPx() }

  BackHandler(enabled = !focusable) {
    onEvent(EmojiPageScreenEvents.VariationSelectorDismissed)
  }

  Popup(
    alignment = Alignment.TopCenter,
    offset = IntOffset(0, yOffset),
    onDismissRequest = { onEvent(EmojiPageScreenEvents.VariationSelectorDismissed) },
    properties = PopupProperties(focusable = focusable)
  ) {
    Surface(
      shape = RoundedCornerShape(24.dp),
      color = MaterialTheme.colorScheme.surfaceContainerHigh,
      shadowElevation = 4.dp
    ) {
      Row(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
        emoji.variations.forEach { variation ->
          Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
              .size(44.dp)
              .clip(CircleShape)
              .clickable { onEvent(EmojiPageScreenEvents.VariationSelected(emoji, variation)) }
          ) {
            EmojiImage(emoji = variation, getEmojiDrawable = getEmojiDrawable)
          }
        }
      }
    }
  }
}

/**
 * While the variation selector is open, a tap anywhere on [content] closes it instead of landing on what's beneath.
 */
@Composable
internal fun VariationSelectorScrim(
  state: EmojiPageState,
  onEvent: (EmojiPageScreenEvents) -> Unit,
  modifier: Modifier = Modifier,
  content: @Composable () -> Unit
) {
  Box(modifier = modifier) {
    content()

    if (state.variationSelector != null) {
      Box(
        modifier = Modifier
          .matchParentSize()
          .pointerInput(onEvent) {
            detectTapGestures(onPress = { onEvent(EmojiPageScreenEvents.VariationSelectorDismissed) })
          }
      )
    }
  }
}

@Composable
private fun EmojiImage(
  emoji: String,
  getEmojiDrawable: (String) -> Drawable?,
  modifier: Modifier = Modifier
) {
  val drawable = remember(emoji) { getEmojiDrawable(emoji) }

  if (drawable != null) {
    Image(
      painter = rememberDrawablePainter(drawable),
      contentDescription = emoji,
      modifier = modifier.size(EMOJI_SIZE)
    )
  } else {
    val isEmoticon = remember(emoji) { emoji.isEmoticon() }

    if (isEmoticon) {
      Text(
        text = emoji,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        softWrap = false,
        autoSize = TextAutoSize.StepBased(
          minFontSize = 6.sp,
          maxFontSize = 13.sp
        ),
        modifier = modifier.padding(horizontal = 2.dp)
      )
    } else {
      // Fit to the same box as a drawn emoji, sized off the dp rather than the font scale, as the drawn ones are.
      val maxFontSize = with(LocalDensity.current) { EMOJI_SIZE.toSp() }

      Text(
        text = emoji,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        softWrap = false,
        textAlign = TextAlign.Center,
        style = LocalTextStyle.current.copy(lineHeight = TextUnit.Unspecified),
        autoSize = TextAutoSize.StepBased(
          minFontSize = 6.sp,
          maxFontSize = maxFontSize
        ),
        modifier = modifier.size(EMOJI_SIZE).wrapContentHeight()
      )
    }
  }
}

/**
 * A single emoji is one character cluster, while emoticons like `¯\_(ツ)_/¯` are made up of several, regardless of
 * whether they're plain ASCII.
 */
private fun String.isEmoticon(): Boolean {
  val characters = BreakIterator.getCharacterInstance().apply { setText(this@isEmoticon) }
  characters.first()
  val firstClusterEnd = characters.next()
  return firstClusterEnd != BreakIterator.DONE && firstClusterEnd < length
}

@Composable
private fun EmojiKeyboardCategory.icon(): ImageVector {
  return when (this) {
    EmojiKeyboardCategory.THIS_MESSAGE -> SignalIcons.Heart.imageVector
    EmojiKeyboardCategory.RECENTS -> SignalIcons.Recent.imageVector
    EmojiKeyboardCategory.PEOPLE -> SignalIcons.EmojiPeople.imageVector
    EmojiKeyboardCategory.NATURE -> SignalIcons.EmojiAnimal.imageVector
    EmojiKeyboardCategory.FOODS -> SignalIcons.EmojiFood.imageVector
    EmojiKeyboardCategory.ACTIVITY -> SignalIcons.EmojiActivity.imageVector
    EmojiKeyboardCategory.PLACES -> SignalIcons.EmojiTravel.imageVector
    EmojiKeyboardCategory.OBJECTS -> SignalIcons.EmojiObject.imageVector
    EmojiKeyboardCategory.SYMBOLS -> SignalIcons.EmojiSymbol.imageVector
    EmojiKeyboardCategory.FLAGS -> SignalIcons.EmojiFlag.imageVector
    EmojiKeyboardCategory.EMOTICONS -> SignalIcons.EmojiEmoticon.imageVector
  }
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun EmojiPageScreenPreview() {
  EmojiPageScreen(
    state = EmojiPageState(
      pages = listOf(
        EmojiCategoryPage(
          category = EmojiKeyboardCategory.PEOPLE,
          emoji = listOf("😀", "😂", "🥰", "😎", "🤔", "😢", "😡", "🥳").map { KeyboardEmoji(it) } +
            KeyboardEmoji("👍", listOf("👍", "👍🏻", "👍🏼", "👍🏽", "👍🏾", "👍🏿"))
        ),
        EmojiCategoryPage(
          category = EmojiKeyboardCategory.NATURE,
          emoji = listOf("🐶", "🐱", "🦊", "🌸", "🌈").map { KeyboardEmoji(it) }
        )
      ),
      selectedCategory = EmojiKeyboardCategory.PEOPLE
    ),
    onEvent = {}
  )
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun EmojiImageSystemEmojiPreview() {
  Row(
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier.padding(8.dp)
  ) {
    listOf("😀", "👍🏽", "🇨🇦", "🐶", ":-)", "¯\\_(ツ)_/¯").forEach { emoji ->
      Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
          .size(EMOJI_CELL_MIN_SIZE)
          .border(1.dp, MaterialTheme.colorScheme.outlineVariant)
      ) {
        EmojiImage(emoji = emoji, getEmojiDrawable = { null })
      }
    }
  }
}
