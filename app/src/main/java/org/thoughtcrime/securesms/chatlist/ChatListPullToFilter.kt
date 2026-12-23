/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnLayout
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.thoughtcrime.securesms.conversationlist.chatfilter.ConversationListFilterPullView
import org.thoughtcrime.securesms.conversationlist.chatfilter.FilterLerp
import org.thoughtcrime.securesms.conversationlist.chatfilter.FilterPullState
import kotlin.math.roundToInt

private const val SETTLE_DURATION_MS = 250
private val PullHeight = 130.dp

/**
 * How much of the pull-to-filter latch is showing above the list, and how dragging the list changes that.
 *
 * @param maxPx The height of the whole latch.
 */
internal class PullToFilterReveal(val maxPx: Float) {

  /** The height showing right now. */
  var revealPx by mutableFloatStateOf(0f)

  /** The height that stays showing once the list is let go: nothing, or enough for the filter's chip while it is on. */
  var restPx by mutableFloatStateOf(0f)

  val progress: Float
    get() = revealPx / maxPx

  /**
   * Hides more of the latch as the list is dragged up, before the list itself scrolls.
   *
   * @return How much of [deltaY] that used up.
   */
  fun collapseBy(deltaY: Float): Float {
    if (deltaY >= 0f || revealPx <= restPx) {
      return 0f
    }

    val target = (revealPx + deltaY).coerceAtLeast(restPx)
    val consumed = target - revealPx
    revealPx = target
    return consumed
  }

  /**
   * Shows more of the latch as the list is dragged down past its start.
   *
   * @return How much of [deltaY] that used up.
   */
  fun expandBy(deltaY: Float): Float {
    if (deltaY <= 0f || revealPx >= maxPx) {
      return 0f
    }

    val target = (revealPx + deltaY).coerceAtMost(maxPx)
    val consumed = target - revealPx
    revealPx = target
    return consumed
  }
}

/**
 * Puts the pull-to-filter latch above [content]: pulling the list down past its start uncovers it, pulling all the way
 * and letting go turns the unread filter on, and doing the same again turns it off. While the filter is on, a chip
 * saying so stays showing above the list.
 *
 * @param isFiltered Whether the filter is on. When that changes from somewhere else, the latch opens or closes to match.
 * @param enabled Whether pulling the list can uncover the latch.
 */
@Composable
internal fun PullToFilter(
  isFiltered: Boolean,
  enabled: Boolean,
  onEvent: (ChatListEvent) -> Unit,
  modifier: Modifier = Modifier,
  content: @Composable () -> Unit
) {
  val density = LocalDensity.current
  val maxPx = with(density) { PullHeight.toPx() }
  val openPx = with(density) { FilterLerp.FILTER_OPEN_HEIGHT.dp.toPx() }

  val reveal = remember(maxPx) { PullToFilterReveal(maxPx) }
  val scope = rememberCoroutineScope()
  val currentOnEvent by rememberUpdatedState(onEvent)
  val currentEnabled by rememberUpdatedState(enabled)

  var pullView by remember { mutableStateOf<ConversationListFilterPullView?>(null) }

  // The latch's view is left out until the list is first pulled or the filter first turned on.
  var isViewNeeded by remember { mutableStateOf(isFiltered) }
  if (isFiltered) {
    isViewNeeded = true
  }
  var pullState by remember { mutableStateOf(FilterPullState.CLOSED) }
  var isFirstSync by remember { mutableStateOf(true) }
  var settling by remember { mutableStateOf<Job?>(null) }

  fun settle() {
    settling?.cancel()
    settling = scope.launch {
      animate(initialValue = reveal.revealPx, targetValue = reveal.restPx, animationSpec = tween(SETTLE_DURATION_MS)) { value, _ ->
        reveal.revealPx = value
      }
    }
  }

  val connection = remember(reveal) {
    object : NestedScrollConnection {
      override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) {
          return Offset.Zero
        }

        settling?.cancel()
        return Offset(0f, reveal.collapseBy(available.y))
      }

      override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput || !currentEnabled) {
          return Offset.Zero
        }

        val expanded = reveal.expandBy(available.y)
        if (expanded > 0f) {
          isViewNeeded = true
        }

        return Offset(0f, expanded)
      }

      override suspend fun onPreFling(available: Velocity): Velocity {
        val wasPulled = reveal.revealPx > reveal.restPx
        pullView?.onUserDragFinished()
        settle()
        return if (wasPulled) available else Velocity.Zero
      }
    }
  }

  LaunchedEffect(pullView, reveal) {
    val view = pullView ?: return@LaunchedEffect
    snapshotFlow { reveal.progress }.collect { view.onUserDrag(it) }
  }

  LaunchedEffect(reveal.restPx) {
    settle()
  }

  LaunchedEffect(isFiltered, pullState, pullView) {
    val view = pullView
    if (view == null) {
      isFirstSync = isFirstSync && isFiltered
      return@LaunchedEffect
    }

    if (isFiltered && pullState == FilterPullState.CLOSED) {
      if (isFirstSync) view.openAfterNextLayout() else view.doOnLayout { view.toggle() }
    } else if (!isFiltered && pullState == FilterPullState.OPEN) {
      view.toggle()
    }

    isFirstSync = false
  }

  Column(modifier = modifier.nestedScroll(connection)) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .clipToBounds()
        .layout { measurable, constraints ->
          val height = reveal.maxPx.roundToInt()
          val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth, height))
          val showing = reveal.revealPx.roundToInt()

          layout(placeable.width, showing) {
            placeable.place(0, showing - height)
          }
        }
        .background(MaterialTheme.colorScheme.background)
        .testTag(ChatListTestTags.PULL_TO_FILTER)
    ) {
      if (isViewNeeded) {
        AndroidView(
          factory = { context -> ConversationListFilterPullView(context).also { pullView = it } },
          update = { view ->
            view.onFilterStateChanged = ConversationListFilterPullView.OnFilterStateChanged { state, source ->
              when (state) {
                FilterPullState.OPENING -> reveal.restPx = openPx
                FilterPullState.CLOSE_APEX -> reveal.restPx = 0f
                else -> Unit
              }

              if (state != pullState) {
                pullState = state
                currentOnEvent(ChatListEvent.FilterPullStateChanged(state, source))
              }
            }
            view.onCloseClicked = ConversationListFilterPullView.OnCloseClicked {
              currentOnEvent(ChatListEvent.ClearFilterClicked)
            }
          }
        )
      }
    }

    Box(modifier = Modifier.weight(1f)) {
      content()
    }
  }
}
