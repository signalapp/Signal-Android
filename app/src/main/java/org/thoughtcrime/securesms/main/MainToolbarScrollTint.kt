/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.main

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.colorResource
import org.signal.core.ui.R as CoreUiR

private const val SCROLL_TINT_DURATION_MS = 200

/**
 * The tint that everything at the top of a list pane takes on once content scrolls under it. One animation drives every
 * colour read from it, so the toolbar and whatever else is pinned beneath it change together.
 */
class ScrollTint internal constructor(
  private val progress: State<Float>,
  private val restColor: Color,
  private val scrolledColor: Color
) {
  /** For a bar that content scrolls under. */
  val barColor: Color
    get() = lerp(restColor, scrolledColor, progress.value)

  /** For something sitting on such a bar that has to stand out from it, which takes the colour the bar is leaving. */
  val onBarColor: Color
    get() = lerp(scrolledColor, restColor, progress.value)
}

/**
 * @param isScrolled Whether content has scrolled under the top of the pane.
 */
@Composable
fun rememberScrollTint(isScrolled: Boolean): ScrollTint {
  val progress = animateFloatAsState(targetValue = if (isScrolled) 1f else 0f, animationSpec = tween(durationMillis = SCROLL_TINT_DURATION_MS), label = "scroll-tint")
  val restColor = colorResource(CoreUiR.color.signal_colorBackground)
  val scrolledColor = colorResource(CoreUiR.color.signal_colorSurface2)

  return remember(progress, restColor, scrolledColor) { ScrollTint(progress, restColor, scrolledColor) }
}

/**
 * Has the main toolbar follow [tint] for as long as the caller is on screen. The Compose counterpart of
 * `Material3OnScrollHelper`, for list panes that are no longer RecyclerViews.
 */
@Composable
fun TintMainToolbarOnScroll(tint: ScrollTint, mainToolbarViewModel: MainToolbarViewModel) {
  DisposableEffect(tint, mainToolbarViewModel) {
    mainToolbarViewModel.setScrollTint(tint)
    onDispose { mainToolbarViewModel.clearScrollTint(tint) }
  }
}

/**
 * Tints the main toolbar once [listState] scrolls content under it, for a pane with nothing else to tint.
 */
@Composable
fun TintMainToolbarOnScroll(listState: LazyListState, mainToolbarViewModel: MainToolbarViewModel) {
  TintMainToolbarOnScroll(rememberScrollTint(isScrolled = listState.canScrollBackward), mainToolbarViewModel)
}
