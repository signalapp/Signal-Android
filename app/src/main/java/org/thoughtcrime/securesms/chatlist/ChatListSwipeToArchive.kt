/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorPainter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.thoughtcrime.securesms.R
import kotlin.math.abs
import org.signal.core.ui.R as CoreUiR

internal const val SWIPE_SETTLE_DURATION_MS = 175
private const val SWIPE_DISTANCE_THRESHOLD = 0.5f
private const val COLOR_RAMP_FRACTION = 0.25f
private const val MIN_ICON_SCALE = 0.85f
private const val MAX_ICON_SCALE = 1f

/** How long a swiped row waits to be taken out of the list before it gives up and comes back. */
internal const val SWIPED_AWAY_TIMEOUT_MS = 1000L

private val EscapeVelocity = 1000.dp
private val IconScaleStart = 48.dp
private val IconScaleEnd = 96.dp
private val SwipingElevation = 4.dp
private val SwipingShape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp)

/**
 * What a swiped row uncovers. It is the same for every row, so the list works it out once and hands it to each of them
 * instead of every row looking it all up for itself.
 */
internal class SwipeToArchiveDecor(
  val icon: VectorPainter,
  val iconTint: ColorFilter,
  val colorStart: Color,
  val colorEnd: Color,
  val iconInset: Dp,
  val rowBackground: Color
)

/**
 * @param isUnarchive Whether swiping takes chats out of the archive, as it does in the archive, instead of into it.
 */
@Composable
internal fun rememberSwipeToArchiveDecor(isUnarchive: Boolean): SwipeToArchiveDecor {
  val icon = rememberVectorPainter(ImageVector.vectorResource(if (isUnarchive) R.drawable.symbol_archive_up_24 else R.drawable.symbol_archive_24))
  val iconTint = MaterialTheme.colorScheme.onPrimary
  val colorStart = colorResource(R.color.conversation_list_archive_background_start)
  val colorEnd = colorResource(R.color.conversation_list_archive_background_end)
  val iconInset = dimensionResource(CoreUiR.dimen.gutter) + dimensionResource(R.dimen.conversation_list_fragment_archive_padding)
  val rowBackground = MaterialTheme.colorScheme.background

  return remember(icon, iconTint, colorStart, colorEnd, iconInset, rowBackground) {
    SwipeToArchiveDecor(icon, ColorFilter.tint(iconTint), colorStart, colorEnd, iconInset, rowBackground)
  }
}

/**
 * Lets [content] be swiped towards the end of the row to archive it, or to unarchive it in the archive. The row slides
 * off to uncover the archive colour and icon beneath it, and stays off until the list drops it.
 *
 * @param onSwiped Called as soon as a swipe is certain to complete, while the row is still sliding off.
 */
@Composable
internal fun SwipeToArchive(
  enabled: Boolean,
  decor: SwipeToArchiveDecor,
  onSwiped: () -> Unit,
  modifier: Modifier = Modifier,
  content: @Composable () -> Unit
) {
  val offset = remember { Animatable(0f) }
  var isSwiping by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val currentOnSwiped by rememberUpdatedState(onSwiped)
  val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr

  val icon = decor.icon
  val iconTint = decor.iconTint
  val colorStart = decor.colorStart
  val colorEnd = decor.colorEnd
  val iconInset = decor.iconInset
  val rowBackground = decor.rowBackground

  Box(
    modifier = modifier
      .testTag(ChatListTestTags.SWIPE_TO_ARCHIVE)
      .then(
        if (enabled) {
          Modifier.pointerInput(isLtr) {
            val escapeVelocity = EscapeVelocity.toPx()

            awaitEachGesture {
              val down = awaitFirstDown(requireUnconsumed = false)
              var isTowardsEnd = false
              val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, overSlop ->
                if (if (isLtr) overSlop > 0 else overSlop < 0) {
                  change.consume()
                  isTowardsEnd = true
                }
              }

              if (drag == null || !isTowardsEnd) {
                return@awaitEachGesture
              }

              val velocityTracker = VelocityTracker()
              var dragged = 0f
              isSwiping = true

              val finished = horizontalDrag(drag.id) { change ->
                velocityTracker.addPosition(change.uptimeMillis, change.position)
                dragged = (dragged + change.positionChange().x).let { if (isLtr) it.coerceAtLeast(0f) else it.coerceAtMost(0f) }
                change.consume()
                scope.launch { offset.snapTo(dragged) }
              }

              val velocityTowardsEnd = velocityTracker.calculateVelocity().x * if (isLtr) 1 else -1
              val isSwiped = finished && (abs(dragged) > size.width * SWIPE_DISTANCE_THRESHOLD || velocityTowardsEnd >= escapeVelocity)
              val fullWidth = size.width.toFloat() * if (isLtr) 1 else -1

              scope.launch {
                if (isSwiped) {
                  currentOnSwiped()
                  offset.animateTo(fullWidth, tween(SWIPE_SETTLE_DURATION_MS))
                  delay(SWIPED_AWAY_TIMEOUT_MS)
                } else {
                  offset.animateTo(0f, tween(SWIPE_SETTLE_DURATION_MS))
                }

                offset.snapTo(0f)
                isSwiping = false
              }
            }
          }
        } else {
          Modifier
        }
      )
      .then(
        if (isSwiping) {
          Modifier.drawBehind {
            val distance = abs(offset.value)
            if (distance == 0f) {
              return@drawBehind
            }

            drawRect(lerp(colorStart, colorEnd, (distance / size.width / COLOR_RAMP_FRACTION).coerceAtMost(1f)))

            val scaleProgress = ((distance - IconScaleStart.toPx()) / (IconScaleEnd.toPx() - IconScaleStart.toPx())).coerceIn(0f, 1f)
            val iconScale = MIN_ICON_SCALE + (MAX_ICON_SCALE - MIN_ICON_SCALE) * scaleProgress
            val iconSize = icon.intrinsicSize
            val left = if (isLtr) iconInset.toPx() else size.width - iconInset.toPx() - iconSize.width
            val top = (size.height - iconSize.height) / 2f

            translate(left = left, top = top) {
              scale(scale = iconScale, pivot = Offset(iconSize.width / 2f, iconSize.height / 2f)) {
                with(icon) { draw(size = iconSize, colorFilter = iconTint) }
              }
            }
          }
        } else {
          Modifier
        }
      )
  ) {
    Box(
      modifier = if (isSwiping) {
        Modifier
          .graphicsLayer {
            translationX = offset.value
            shadowElevation = if (offset.value == 0f) 0f else SwipingElevation.toPx()
            shape = SwipingShape
            clip = true
          }
          .background(rowBackground)
      } else {
        Modifier
      }
    ) {
      content()
    }
  }
}
