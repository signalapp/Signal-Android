/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.mediasend.gallery

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import kotlinx.coroutines.flow.MutableStateFlow
import org.signal.core.models.media.Media
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.Previews
import org.signal.core.ui.compose.ensureWidthIsAtLeastHeight
import org.signal.core.ui.compose.list.DragSelectEvent
import org.signal.core.ui.compose.list.DragToSelectState
import org.signal.core.ui.compose.list.dragToSelect
import org.signal.core.ui.compose.list.rememberDragToSelectState
import org.signal.core.ui.compose.theme.SignalTheme
import org.signal.core.util.ContentTypeUtil
import org.signal.glide.compose.GlideImage
import org.signal.mediasend.screens.edit.rememberPreviewMedia
import org.signal.mediasend.util.formatAsClock
import kotlin.time.Duration.Companion.milliseconds

private const val MEDIA_TILE_CONTENT_TYPE = "media"

/**
 * Positions of tiles picked out of a [PagedMediaGrid] in grid order, mapped to their media or to null where the page
 * had not loaded. A drag can cover tiles faster than their pages load, so those have to be looked up before the
 * selection can change.
 */
typealias GridMedia = Map<Int, Media?>

/**
 * Grid of paged media, numbering each tile by its place in [selectedMedia]. Unloaded tiles show as placeholders.
 *
 * @param dragToSelectState Enables drag-to-select, see [rememberDragToSelectMediaState].
 * @param recipientChatColor Color for the selection badges, or null to use the theme.
 */
@Composable
internal fun PagedMediaGrid(
  mediaItems: LazyPagingItems<Media>,
  selectedMedia: List<Media>,
  onMediaClick: (Media) -> Unit,
  columns: GridCells,
  modifier: Modifier = Modifier,
  spacing: Dp = 4.dp,
  recipientChatColor: Color? = null,
  gridState: LazyGridState = rememberLazyGridState(),
  dragToSelectState: DragToSelectState? = null
) {
  LazyVerticalGrid(
    state = gridState,
    columns = columns,
    horizontalArrangement = spacedBy(spacing),
    verticalArrangement = spacedBy(spacing),
    userScrollEnabled = dragToSelectState?.isActive != true,
    modifier = modifier.then(
      if (dragToSelectState != null) {
        Modifier.dragToSelect(dragToSelectState)
      } else {
        Modifier
      }
    )
  ) {
    items(count = mediaItems.itemCount, contentType = { MEDIA_TILE_CONTENT_TYPE }) { index ->
      val media = mediaItems[index]
      if (media != null) {
        MediaTile(
          media = media,
          selectionIndex = selectedMedia.indexOfFirst { it.uri == media.uri },
          recipientChatColor = recipientChatColor,
          onClick = { onMediaClick(media) }
        )
      } else {
        MediaTilePlaceholder()
      }
    }
  }
}

/**
 * Range selection for a [PagedMediaGrid] sharing [gridState].
 */
@Composable
internal fun rememberDragToSelectMediaState(
  gridState: LazyGridState,
  mediaItems: LazyPagingItems<Media>,
  selectedMedia: List<Media>,
  onSelect: (GridMedia) -> Unit,
  onUnselect: (GridMedia) -> Unit
): DragToSelectState {
  return rememberDragToSelectState(gridState) { event ->
    when (event) {
      is DragSelectEvent.Started -> {
        // A range only ever grows out from an unselected tile. Long pressing one that is already selected unselects it
        // and stops there, which is how the v2 gallery behaved.
        val media = mediaItems.peekOrNull(event.index)
        if (media != null && selectedMedia.any { it.uri == media.uri }) {
          onUnselect(mapOf(event.index to media))
          cancel()
        }
      }

      is DragSelectEvent.RangeSelected -> {
        val media = mediaItems.gridMediaAt(event.indices)
        if (media.isNotEmpty()) {
          onSelect(media)
        }
      }

      is DragSelectEvent.RangeUnselected -> {
        val media = mediaItems.gridMediaAt(event.indices)
        if (media.isNotEmpty()) {
          onUnselect(media)
        }
      }
    }
  }
}

/**
 * Empty tile standing in for media whose page has not loaded yet. Also usable for a gallery we are not allowed to see,
 * so a call to action over it reads as a gallery we could be looking at rather than a blank screen.
 */
@Composable
internal fun MediaTilePlaceholder() {
  Box(
    modifier = Modifier
      .fillMaxWidth()
      .aspectRatio(1f)
      .background(color = MaterialTheme.colorScheme.surfaceVariant)
  )
}

private fun LazyPagingItems<Media>.peekOrNull(index: Int): Media? {
  return if (index in 0 until itemCount) peek(index) else null
}

private fun LazyPagingItems<Media>.gridMediaAt(indices: Set<Int>): GridMedia {
  return indices.filter { it in 0 until itemCount }.associateWith { peek(it) }
}

@Composable
private fun MediaTile(
  media: Media,
  selectionIndex: Int,
  onClick: () -> Unit,
  recipientChatColor: Color? = null
) {
  val scale by animateFloatAsState(
    targetValue = if (selectionIndex >= 0) {
      0.8f
    } else {
      1f
    }
  )

  val outerCornerClip by animateDpAsState(
    if (selectionIndex >= 0) 0.dp else 2.dp
  )

  val cornerClip by animateDpAsState(
    if (selectionIndex >= 0) 12.dp else 2.dp
  )

  // Square regardless of what is in it. The thumbnail emits nothing until it has loaded, so a tile sized by its content
  // is zero-height until then: the row collapses, and the tile cannot be hit by a gesture that goes by item geometry.
  BoxWithConstraints(
    modifier = Modifier
      .fillMaxWidth()
      .aspectRatio(1f)
      .background(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(outerCornerClip))
      .clickable(
        onClick = onClick,
        onClickLabel = media.fileName,
        role = Role.Button
      )
  ) {
    val width = maxWidth
    val height = maxHeight

    Box(
      modifier = Modifier
        .aspectRatio(1f)
        .scale(scale)
        .clip(RoundedCornerShape(cornerClip))
    ) {
      if (LocalInspectionMode.current) {
        Box(
          modifier = Modifier
            .size(width = width, height = height)
            .background(color = Previews.rememberRandomColor(seed = media.uri))
        )
      } else {
        GlideImage(
          model = media.uri,
          imageSize = DpSize(width, height),
          modifier = Modifier.aspectRatio(1f)
        )
      }

      MediaTileVideoOverlay(media)
    }
  }

  if (selectionIndex >= 0) {
    Box(
      modifier = Modifier.padding(3.dp)
    ) {
      Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
          .border(width = 3.dp, color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(percent = 50))
          .padding(1.dp)
          .background(color = recipientChatColor ?: MaterialTheme.colorScheme.primary, shape = RoundedCornerShape(percent = 50))
          .ensureWidthIsAtLeastHeight()
          .padding(horizontal = 5.5.dp, vertical = 2.dp)
      ) {
        Text(
          text = "${selectionIndex + 1}",
          color = if (recipientChatColor != null) SignalTheme.colors.colorOnCustom else MaterialTheme.colorScheme.onPrimary
        )
      }
    }
  }
}

@Composable
private fun MediaTileVideoOverlay(
  media: Media
) {
  if (ContentTypeUtil.isVideo(media.contentType) && !media.isVideoGif) {
    Box(
      contentAlignment = Alignment.TopEnd,
      modifier = Modifier
        .fillMaxWidth()
        .background(
          brush = Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0.4f),
            1f to Color.Transparent
          )
        )
        .padding(top = 8.dp, end = 8.dp, bottom = 26.dp)
    ) {
      Text(
        text = remember(media.duration) { media.duration.milliseconds.formatAsClock() },
        style = MaterialTheme.typography.labelLarge,
        color = SignalTheme.colors.colorOnCustom
      )
    }
  }
}

@DayNightPreviews
@Composable
private fun PagedMediaGridPreview() {
  val media = rememberPreviewMedia(40)
  val selectedMedia: MutableList<Media> = remember { mutableStateListOf() }

  Previews.Preview {
    PagedMediaGrid(
      mediaItems = remember(media) { MutableStateFlow(PagingData.from(media)) }.collectAsLazyPagingItems(),
      selectedMedia = selectedMedia,
      onMediaClick = {
        if (it in selectedMedia) {
          selectedMedia.remove(it)
        } else {
          selectedMedia.add(it)
        }
      },
      columns = GridCells.Fixed(4),
      modifier = Modifier.fillMaxSize()
    )
  }
}

@DayNightPreviews
@Composable
private fun MediaTilePreview() {
  Previews.Preview {
    MediaTile(
      media = rememberPreviewMedia(1).first(),
      selectionIndex = -1,
      onClick = {}
    )
  }
}

@DayNightPreviews
@Composable
private fun MediaTileSelectedPreview() {
  var isSelected by remember { mutableStateOf(true) }

  Previews.Preview {
    MediaTile(
      media = rememberPreviewMedia(1).first(),
      selectionIndex = if (isSelected) 0 else -1,
      onClick = { isSelected = !isSelected }
    )
  }
}

@DayNightPreviews
@Composable
private fun MediaTileSelectedChatColorPreview() {
  Previews.Preview {
    MediaTile(
      media = rememberPreviewMedia(1).first(),
      selectionIndex = 0,
      onClick = {},
      recipientChatColor = Color(0xFF3B7845)
    )
  }
}
