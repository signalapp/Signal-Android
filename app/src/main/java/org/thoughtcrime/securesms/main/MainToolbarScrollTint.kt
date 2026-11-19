/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.main

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.colorResource
import org.signal.core.ui.R as CoreUiR

/**
 * Tints the main toolbar once [listState] scrolls content under it. The Compose counterpart of
 * `Material3OnScrollHelper`, for list panes that are no longer RecyclerViews.
 */
@Composable
fun TintMainToolbarOnScroll(listState: LazyListState, mainToolbarViewModel: MainToolbarViewModel) {
  val targetColor = if (listState.canScrollBackward) {
    colorResource(CoreUiR.color.signal_colorSurface2)
  } else {
    colorResource(CoreUiR.color.signal_colorBackground)
  }
  val toolbarColor by animateColorAsState(targetValue = targetColor, animationSpec = tween(durationMillis = 200), label = "main-toolbar-color")

  LaunchedEffect(toolbarColor) {
    mainToolbarViewModel.setToolbarColor(toolbarColor.toArgb())
  }
}
