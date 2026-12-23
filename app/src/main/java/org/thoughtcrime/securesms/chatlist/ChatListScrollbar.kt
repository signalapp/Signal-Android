/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private val ScrollbarWidth = 4.dp
private val ScrollbarMinLength = 24.dp
private const val SCROLLBAR_ALPHA = 0.4f
private const val SCROLLBAR_LINGER_MS = 300L
private const val SCROLLBAR_FADE_MS = 250

/**
 * Draws a scroll indicator down the trailing edge of a list while it is being scrolled, which fades away shortly after
 * the list comes to rest. Its position and length are worked out from the rows on screen, taking them as typical of
 * the rest.
 */
internal fun Modifier.verticalScrollbar(listState: LazyListState): Modifier = composed {
  val alpha = remember { Animatable(0f) }
  val color = MaterialTheme.colorScheme.onSurfaceVariant

  LaunchedEffect(listState.isScrollInProgress) {
    if (listState.isScrollInProgress) {
      alpha.snapTo(SCROLLBAR_ALPHA)
    } else {
      delay(SCROLLBAR_LINGER_MS)
      alpha.animateTo(0f, tween(SCROLLBAR_FADE_MS))
    }
  }

  drawWithContent {
    drawContent()

    val layoutInfo = listState.layoutInfo
    val visible = layoutInfo.visibleItemsInfo
    val total = layoutInfo.totalItemsCount

    if (alpha.value > 0f && visible.isNotEmpty() && total > visible.size) {
      val averageSize = visible.sumOf { it.size }.toFloat() / visible.size
      val contentLength = averageSize * total
      val scrolled = visible.first().index * averageSize - visible.first().offset
      val length = (size.height * size.height / contentLength).coerceIn(ScrollbarMinLength.toPx(), size.height)
      val travel = size.height - length
      val top = (scrolled / (contentLength - size.height).coerceAtLeast(1f)).coerceIn(0f, 1f) * travel
      val width = ScrollbarWidth.toPx()

      drawRoundRect(
        color = color,
        topLeft = Offset(x = if (layoutDirection == LayoutDirection.Rtl) 0f else size.width - width, y = top),
        size = Size(width, length),
        cornerRadius = CornerRadius(width / 2),
        alpha = alpha.value
      )
    }
  }
}
