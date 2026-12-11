/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.mediakeyboard.screens.gif

import androidx.annotation.OptIn
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import androidx.media3.ui.compose.modifiers.resizeWithContentScale
import androidx.media3.ui.compose.state.rememberPresentationState
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.IconButtons
import org.signal.core.ui.compose.SignalIcons
import org.signal.core.ui.compose.SignalPreviewWrapper
import org.signal.core.ui.compose.plus
import org.signal.core.ui.compose.theme.NameColors
import org.signal.glide.compose.GlideImage
import org.signal.glide.compose.GlideImageScaleType
import org.signal.mediakeyboard.R
import org.signal.mediakeyboard.data.KeyboardGif
import org.signal.mediakeyboard.screens.CollapsingHeaderLayout
import org.signal.mediakeyboard.screens.MediaKeyboardSearchField
import org.signal.mediakeyboard.screens.PinnedRailLayout
import org.signal.mediakeyboard.screens.SEARCH_FIELD_SPACING

/**
 * @param onSearchFieldRevealedChange Reports whether the grid is scrolled far enough up to show the
 *   search field, so the top bar can drop its now-redundant search icon.
 */
private val GIF_SPACING = 8.dp
private const val GIF_FADE_IN_DURATION_MILLIS = 200

/** Its own, rather than the shared grid padding, because the design insets the gifs further than the other pages. */
private val GIF_GRID_HORIZONTAL_PADDING = 16.dp
private val GIF_GRID_CONTENT_PADDING = PaddingValues(horizontal = GIF_GRID_HORIZONTAL_PADDING, vertical = 8.dp)

/** Sized so a 640dp wide grid, the default bottom sheet max width, fits exactly four columns. */
private const val GIF_BASELINE_COLUMNS = 4
private val GIF_MIN_CELL_WIDTH = (640.dp - GIF_GRID_HORIZONTAL_PADDING * 2 - GIF_SPACING * (GIF_BASELINE_COLUMNS - 1)) / GIF_BASELINE_COLUMNS

/** Column counts the grid steps between, so a window gets the largest that fits rather than every count in between. */
private val GIF_COLUMN_BUCKETS = listOf(2, 4, 8)

@Composable
fun GifPageScreen(
  state: GifPageState,
  onEvent: (GifPageScreenEvents) -> Unit,
  modifier: Modifier = Modifier,
  onSearchFieldRevealedChange: (Boolean) -> Unit = {}
) {
  // Only the grid carries the field, so nothing is revealed while loading, retrying or empty.
  val showingGrid = !state.isLoading && !state.loadFailed && state.gifs.isNotEmpty()

  LaunchedEffect(showingGrid) {
    if (!showingGrid) {
      onSearchFieldRevealedChange(false)
    }
  }

  val content: @Composable (Modifier, PaddingValues) -> Unit = { contentModifier, contentPadding ->
    Box(modifier = contentModifier.fillMaxSize()) {
      when {
        state.isLoading -> {
          CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        }

        state.loadFailed -> {
          GifLoadError(onEvent = onEvent)
        }

        state.gifs.isEmpty() -> {
          Text(
            text = stringResource(R.string.MediaKeyboard__no_results_found),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.Center)
          )
        }

        else -> {
          GifGrid(
            state = state,
            contentPadding = contentPadding,
            onEvent = onEvent,
            onSearchFieldRevealedChange = onSearchFieldRevealedChange
          )
        }
      }
    }
  }

  // Without a rail there is nothing for PinnedRailLayout to pin, and its inset handling is left to the host.
  if (state.showQuickSearchRail) {
    PinnedRailLayout(
      rail = { GifQuickSearchRail(state = state, onEvent = onEvent) },
      modifier = modifier
    ) { contentPadding ->
      content(Modifier, contentPadding)
    }
  } else {
    content(modifier, PaddingValues())
  }
}

@Composable
private fun GifQuickSearchRail(
  state: GifPageState,
  onEvent: (GifPageScreenEvents) -> Unit
) {
  LazyRow(
    horizontalArrangement = Arrangement.spacedBy(4.dp),
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 8.dp)
  ) {
    items(GifQuickSearchOption.entries, key = { it.name }) { option ->
      QuickSearchButton(
        option = option,
        selected = option == state.selectedQuickSearch,
        onClick = { onEvent(GifPageScreenEvents.QuickSearchSelected(option)) }
      )
    }
  }
}

@Composable
private fun QuickSearchButton(
  option: GifQuickSearchOption,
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
      imageVector = option.icon(),
      contentDescription = stringResource(option.label)
    )
  }
}

@Composable
private fun GifQuickSearchOption.icon(): ImageVector {
  return when (this) {
    GifQuickSearchOption.TRENDING -> SignalIcons.Trending.imageVector
    GifQuickSearchOption.CELEBRATE -> SignalIcons.Tada.imageVector
    GifQuickSearchOption.LOVE -> SignalIcons.Heart.imageVector
    GifQuickSearchOption.THUMBS_UP -> SignalIcons.ThumbsUp.imageVector
    GifQuickSearchOption.SURPRISED -> SignalIcons.Eyes.imageVector
    GifQuickSearchOption.EXCITED -> SignalIcons.FaceExcited.imageVector
    GifQuickSearchOption.SAD -> SignalIcons.FaceSad.imageVector
    GifQuickSearchOption.ANGRY -> SignalIcons.FaceAngry.imageVector
  }
}

@Composable
private fun GifLoadError(onEvent: (GifPageScreenEvents) -> Unit) {
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    modifier = Modifier
      .fillMaxSize()
      .padding(24.dp)
  ) {
    Text(
      text = stringResource(R.string.MediaKeyboard__couldnt_load_gifs),
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = TextAlign.Center,
      modifier = Modifier.padding(top = 24.dp)
    )

    TextButton(onClick = { onEvent(GifPageScreenEvents.RetryClicked) }) {
      Text(text = stringResource(R.string.MediaKeyboard__retry))
    }
  }
}

@Composable
private fun GifGrid(
  state: GifPageState,
  contentPadding: PaddingValues,
  onEvent: (GifPageScreenEvents) -> Unit,
  onSearchFieldRevealedChange: (Boolean) -> Unit
) {
  val gridState = rememberLazyStaggeredGridState()
  val gifPlayers = rememberGifPlayers()
  val maxSimultaneous = rememberMaxSimultaneousGifs()
  val playbackSet = rememberGifPlaybackSet(gridState, maxSimultaneous)

  LaunchedEffect(playbackSet, state.gifs) {
    gifPlayers.setPlaying(
      playbackSet
        .mapNotNull { itemIndex ->
          val gif = state.gifs.getOrNull(itemIndex)
          gif?.mp4PreviewUri?.let { gif.id to it }
        }
        .toMap()
    )
  }

  // Keyed on the quick search, since switching one empties the grid and takes the scroll back to
  // the top with it.
  val shouldLoadMore by remember(state.gifs.size) {
    derivedStateOf {
      val lastVisibleGif = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
      lastVisibleGif >= state.gifs.size - 8
    }
  }

  LaunchedEffect(shouldLoadMore, state.gifs.size) {
    if (shouldLoadMore) {
      onEvent(GifPageScreenEvents.LoadMoreRequested)
    }
  }

  val grid = @Composable {
    LazyVerticalStaggeredGrid(
      columns = GifColumns,
      state = gridState,
      verticalItemSpacing = GIF_SPACING,
      horizontalArrangement = Arrangement.spacedBy(GIF_SPACING),
      contentPadding = GIF_GRID_CONTENT_PADDING + contentPadding,
      modifier = Modifier.fillMaxSize()
    ) {
      items(
        count = state.gifs.size,
        key = { index -> "${state.gifs[index].id}:$index" }
      ) { index ->
        val gif = state.gifs[index]
        GifCell(
          gif = gif,
          player = gifPlayers.playerFor(gif.id),
          onClick = { onEvent(GifPageScreenEvents.GifClicked(gif)) }
        )
      }

      if (state.isLoadingMore) {
        item(key = "loading-more", span = StaggeredGridItemSpan.FullLine) {
          Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
              .fillMaxWidth()
              .padding(16.dp)
          ) {
            CircularProgressIndicator()
          }
        }
      }
    }
  }

  if (state.showSearchField) {
    CollapsingHeaderLayout(
      header = {
        MediaKeyboardSearchField(
          hint = stringResource(R.string.MediaKeyboard__search_gifs),
          onClick = { onEvent(GifPageScreenEvents.SearchClicked) },
          modifier = Modifier.padding(bottom = SEARCH_FIELD_SPACING)
        )
      },
      onRevealedChange = onSearchFieldRevealedChange,
      resetKey = state.selectedQuickSearch,
      content = grid
    )
  } else {
    grid()
  }
}

private object GifColumns : StaggeredGridCells {
  override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): IntArray {
    val fits = (availableSize + spacing) / (GIF_MIN_CELL_WIDTH.roundToPx() + spacing)
    val count = GIF_COLUMN_BUCKETS.lastOrNull { it <= fits } ?: GIF_COLUMN_BUCKETS.first()
    val cellsWidth = availableSize - spacing * (count - 1)
    return IntArray(count) { index -> cellsWidth / count + if (index < cellsWidth % count) 1 else 0 }
  }
}

@OptIn(UnstableApi::class)
@Composable
private fun GifCell(
  gif: KeyboardGif,
  player: Player?,
  onClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  val placeholderColor = remember(gif.id) { NameColors.forKey(gif.id) }.resolve()

  Box(
    modifier = modifier
      .fillMaxWidth()
      .aspectRatio(gif.aspectRatio)
      .clip(MaterialTheme.shapes.small)
      .background(placeholderColor)
      .clickable(onClick = onClick)
  ) {
    GlideImage(
      model = gif.still,
      scaleType = GlideImageScaleType.CENTER_CROP,
      fadeIn = true,
      modifier = Modifier.fillMaxSize()
    )

    if (player != null) {
      val presentationState = rememberPresentationState(player)
      val surfaceAlpha by animateFloatAsState(
        targetValue = if (presentationState.coverSurface) 0f else 1f,
        animationSpec = tween(GIF_FADE_IN_DURATION_MILLIS),
        label = "gif-surface-alpha"
      )

      PlayerSurface(
        player = player,
        surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
        modifier = Modifier
          .resizeWithContentScale(ContentScale.Crop, presentationState.videoSizeDp)
          .alpha(surfaceAlpha)
      )
    }
  }
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun GifQuickSearchRailPreview() {
  GifQuickSearchRail(
    state = GifPageState(selectedQuickSearch = GifQuickSearchOption.LOVE),
    onEvent = {}
  )
}
