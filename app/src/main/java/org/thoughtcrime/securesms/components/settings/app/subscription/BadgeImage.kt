/*
 * Copyright 2023 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.subscription

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.MeasuredSizeAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.IntSize
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy
import org.signal.core.models.badges.Badge
import org.signal.core.ui.util.ThemeUtil
import org.signal.glide.badges.BadgeSpriteTransformation
import org.signal.glide.compose.GlideDrawSlot
import org.thoughtcrime.securesms.badges.BadgeImageView
import kotlin.math.roundToInt

enum class BadgeImageSize(val sizeCode: Int) {
  SMALL(0),
  MEDIUM(1),
  LARGE(2),
  X_LARGE(3),
  BADGE_64(4),
  BADGE_112(5)
}

@Composable
fun BadgeImageSmall(
  badge: Badge?,
  modifier: Modifier = Modifier
) {
  BadgeImage(badge, BadgeImageSize.SMALL, modifier)
}

@Composable
fun BadgeImageMedium(
  badge: Badge?,
  modifier: Modifier = Modifier
) {
  BadgeImage(badge, BadgeImageSize.MEDIUM, modifier)
}

@Composable
fun BadgeImageLarge(
  badge: Badge?,
  modifier: Modifier = Modifier
) {
  BadgeImage(badge, BadgeImageSize.LARGE, modifier)
}

@Composable
fun BadgeImageXLarge(
  badge: Badge?,
  modifier: Modifier = Modifier
) {
  BadgeImage(badge, BadgeImageSize.X_LARGE, modifier)
}

/** Skips Glide's disk cache, as the badge grid always has. */
@Composable
fun BadgeImage64(
  badge: Badge?,
  modifier: Modifier = Modifier
) {
  BadgeImage(badge, BadgeImageSize.BADGE_64, modifier, DiskCacheStrategy.NONE)
}

@Composable
fun BadgeImage112(
  badge: Badge?,
  modifier: Modifier = Modifier
) {
  BadgeImage(badge, BadgeImageSize.BADGE_112, modifier)
}

@Composable
private fun BadgeImage(
  badge: Badge?,
  size: BadgeImageSize,
  modifier: Modifier = Modifier,
  diskCacheStrategy: DiskCacheStrategy = DiskCacheStrategy.AUTOMATIC
) {
  if (LocalInspectionMode.current) {
    Box(modifier = modifier.background(color = Color.Black, shape = CircleShape))
  } else {
    // Recompose on theme change.
    LocalConfiguration.current
    val isDarkTheme = ThemeUtil.isDarkTheme(LocalContext.current)

    Layout(
      modifier = modifier.then(BadgeImageElement(badge, size, diskCacheStrategy, isDarkTheme)),
      measurePolicy = MinimumSizeMeasurePolicy
    )
  }
}

private val MinimumSizeMeasurePolicy = MeasurePolicy { _, constraints ->
  layout(constraints.minWidth, constraints.minHeight) {}
}

private data class BadgeImageElement(
  private val badge: Badge?,
  private val size: BadgeImageSize,
  private val diskCacheStrategy: DiskCacheStrategy,
  private val isDarkTheme: Boolean
) : ModifierNodeElement<BadgeImageNode>() {
  override fun create(): BadgeImageNode = BadgeImageNode(badge, size, diskCacheStrategy, isDarkTheme)

  override fun update(node: BadgeImageNode) = node.update(badge, size, diskCacheStrategy, isDarkTheme)

  override fun InspectorInfo.inspectableProperties() {
    name = "badgeImage"
    properties["badge"] = badge?.id
    properties["size"] = size
  }
}

/**
 * Makes the same request as [BadgeImageView], so the two share Glide's memory cache. Changes to how a badge is loaded
 * must be made to both.
 */
private class BadgeImageNode(
  private var badge: Badge?,
  private var size: BadgeImageSize,
  private var diskCacheStrategy: DiskCacheStrategy,
  private var isDarkTheme: Boolean
) : Modifier.Node(), DrawModifierNode, MeasuredSizeAwareModifierNode, CompositionLocalConsumerModifierNode {

  override val shouldAutoInvalidate: Boolean = false

  private val slot = GlideDrawSlot(onChanged = { if (isAttached) invalidateDraw() })
  private var sizePx: IntSize = IntSize.Zero

  fun update(badge: Badge?, size: BadgeImageSize, diskCacheStrategy: DiskCacheStrategy, isDarkTheme: Boolean) {
    this.badge = badge
    this.size = size
    this.diskCacheStrategy = diskCacheStrategy
    this.isDarkTheme = isDarkTheme

    load()
    invalidateDraw()
  }

  override fun onRemeasured(size: IntSize) {
    if (size == sizePx && slot.hasRequest) {
      return
    }

    sizePx = size
    load(keepCurrent = true)
  }

  /** A reused node keeps its size and isn't remeasured, so [update] or the next draw has to start the load. */
  override fun onReset() = slot.clear()

  override fun onDetach() = slot.clear()

  override fun ContentDrawScope.draw() {
    if (!slot.hasRequest && badge != null) {
      sizePx = IntSize(size.width.roundToInt(), size.height.roundToInt())
      load()
    }

    with(slot) { drawFitCenter() }
    drawContent()
  }

  private fun load(keepCurrent: Boolean = false) {
    val badge = badge
    if (badge == null || sizePx.width <= 0 || sizePx.height <= 0) {
      slot.clear()
      return
    }

    val spriteSize = BadgeSpriteTransformation.Size.fromInteger(size.sizeCode)
    slot.load(currentValueOf(LocalContext), sizePx, keepCurrent) {
      it.load(badge)
        .downsample(DownsampleStrategy.NONE)
        .diskCacheStrategy(diskCacheStrategy)
        .transform(BadgeSpriteTransformation(spriteSize, badge.imageDensity, isDarkTheme))
    }
  }
}
