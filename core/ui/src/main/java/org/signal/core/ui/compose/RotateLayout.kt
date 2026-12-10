/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.ui.compose

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Constraints

/**
 * Turns the content clockwise by [degrees] within the space it was given, measuring it against the swapped bounds
 * for a quarter turn so that it still fills them once turned. When [isStretched], the content is drawn across the
 * other orientation's bounds, so it is measured for those and scaled back over these.
 */
fun Modifier.rotateLayout(degrees: Int, isStretched: Boolean = false): Modifier {
  if (degrees == 0 && !isStretched) {
    return this
  }

  return layout { measurable, constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val isQuarterTurn = degrees % 180 != 0
    val placeable = measurable.measure(
      if (isQuarterTurn != isStretched) Constraints.fixed(height, width) else constraints
    )

    layout(width, height) {
      placeable.placeWithLayer(
        x = (width - placeable.width) / 2,
        y = (height - placeable.height) / 2
      ) {
        rotationZ = degrees.toFloat()
        if (isStretched) {
          scaleX = (if (isQuarterTurn) height else width) / placeable.width.toFloat()
          scaleY = (if (isQuarterTurn) width else height) / placeable.height.toFloat()
        }
      }
    }
  }
}

/** Where [point], in the coordinates of content turned with [rotateLayout], lands in the [containerSize] space it was turned within. */
fun turnedLayoutPoint(point: Offset, containerSize: Size, degrees: Int, isStretched: Boolean = false): Offset {
  val isQuarterTurn = degrees % 180 != 0
  val isSwapped = isQuarterTurn != isStretched
  val contentWidth = if (isSwapped) containerSize.height else containerSize.width
  val contentHeight = if (isSwapped) containerSize.width else containerSize.height
  if (contentWidth == 0f || contentHeight == 0f) {
    return point
  }

  val scaleX = if (isStretched) (if (isQuarterTurn) containerSize.height else containerSize.width) / contentWidth else 1f
  val scaleY = if (isStretched) (if (isQuarterTurn) containerSize.width else containerSize.height) / contentHeight else 1f
  val x = (point.x - contentWidth / 2) * scaleX
  val y = (point.y - contentHeight / 2) * scaleY
  val (turnedX, turnedY) = when (degrees.mod(360)) {
    90 -> -y to x
    180 -> -x to -y
    270 -> y to -x
    else -> x to y
  }

  return Offset(containerSize.width / 2 + turnedX, containerSize.height / 2 + turnedY)
}

/**
 * The configuration as content turned by [degrees] with [rotateLayout] is laid out: a quarter turn swaps the screen's
 * dimensions and orientation, which is what layouts choosing between portrait and landscape need to see.
 */
@Composable
fun rememberTurnedConfiguration(degrees: Int): Configuration {
  val configuration = LocalConfiguration.current

  return remember(configuration, degrees) {
    if (degrees % 180 == 0) {
      configuration
    } else {
      Configuration(configuration).apply {
        screenWidthDp = configuration.screenHeightDp
        screenHeightDp = configuration.screenWidthDp
        orientation = when (configuration.orientation) {
          Configuration.ORIENTATION_LANDSCAPE -> Configuration.ORIENTATION_PORTRAIT
          Configuration.ORIENTATION_PORTRAIT -> Configuration.ORIENTATION_LANDSCAPE
          else -> configuration.orientation
        }
      }
    }
  }
}
