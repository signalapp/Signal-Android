/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.avatar

import android.content.Context
import androidx.annotation.ColorRes
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.database.model.StoryViewState
import org.signal.core.ui.R as CoreUiR

private const val STORY_RING_AVATAR_SCALE = 0.8f
private val UNVIEWED_RING_WIDTH = 2.5.dp
private val VIEWED_RING_WIDTH = 1.5.dp

/**
 * Draws a story ring around an avatar, shrinking the avatar to make room. Apply it after the avatar's size.
 *
 * Compose counterpart of the ring in [org.thoughtcrime.securesms.avatar.view.AvatarView]; changes must be made to
 * both. Unlike the view, this doesn't check whether stories are enabled, so callers outside of the stories screens
 * should pass [StoryViewState.NONE] when they aren't.
 */
fun Modifier.storyRing(storyViewState: StoryViewState): Modifier {
  return if (storyViewState == StoryViewState.NONE) this else this.then(StoryRingElement(storyViewState))
}

private data class StoryRingElement(private val storyViewState: StoryViewState) : ModifierNodeElement<StoryRingNode>() {
  override fun create(): StoryRingNode = StoryRingNode(storyViewState)

  override fun update(node: StoryRingNode) = node.update(storyViewState)

  override fun InspectorInfo.inspectableProperties() {
    name = "storyRing"
    properties["storyViewState"] = storyViewState
  }
}

private class StoryRingNode(private var storyViewState: StoryViewState) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {

  override val shouldAutoInvalidate: Boolean = false

  private val ring = StoryRingRenderer()

  fun update(storyViewState: StoryViewState) {
    this.storyViewState = storyViewState
    invalidateDraw()
  }

  override fun ContentDrawScope.draw() {
    val style = StoryRingStyle.from(storyViewState)
    if (style == null) {
      drawContent()
      return
    }

    scale(STORY_RING_AVATAR_SCALE) {
      this@draw.drawContent()
    }

    with(ring) { drawStoryRing(currentValueOf(LocalContext), style) }
  }
}

internal enum class StoryRingStyle(val width: Dp, @param:ColorRes val color: Int) {
  UNVIEWED(UNVIEWED_RING_WIDTH, CoreUiR.color.signal_colorPrimary),
  VIEWED(VIEWED_RING_WIDTH, R.color.signal_inverse_transparent_25);

  companion object {
    fun from(storyViewState: StoryViewState): StoryRingStyle? {
      return when (storyViewState) {
        StoryViewState.NONE -> null
        StoryViewState.UNVIEWED -> UNVIEWED
        StoryViewState.VIEWED -> VIEWED
      }
    }
  }
}

internal class StoryRingRenderer {
  private var preparedStyle: StoryRingStyle? = null
  private var preparedUiMode: Int = 0
  private var preparedDensity: Float = 0f
  private var color: Color = Color.Unspecified
  private var stroke: Stroke = Stroke()

  fun DrawScope.drawStoryRing(context: Context, style: StoryRingStyle) {
    val uiMode = context.resources.configuration.uiMode
    if (preparedStyle != style || preparedUiMode != uiMode || preparedDensity != density) {
      preparedStyle = style
      preparedUiMode = uiMode
      preparedDensity = density
      color = Color(ContextCompat.getColor(context, style.color))
      stroke = Stroke(width = style.width.roundToPx().coerceAtLeast(1).toFloat())
    }

    val strokeWidth = stroke.width
    drawOval(
      color = color,
      topLeft = Offset(strokeWidth / 2f, strokeWidth / 2f),
      size = Size(size.width - strokeWidth, size.height - strokeWidth),
      style = stroke
    )
  }
}
