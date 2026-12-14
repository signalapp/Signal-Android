/*
 * Copyright 2024 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.glide.compose

import android.graphics.drawable.Drawable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.DisposableEffectResult
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.isUnspecified
import com.bumptech.glide.TransitionOptions
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.request.target.Target
import com.google.accompanist.drawablepainter.rememberDrawablePainter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.signal.glide.apng.ApngOptions

private const val FADE_IN_DURATION_MILLIS = 200
private const val RESIZE_SETTLE_MILLIS = 150L

/**
 * Our very own GlideImage. The GlideImage composable provided by the bumptech library is not suitable because it was is using our encrypted cache decoder/encoder.
 *
 * The request is sized to the space the image is given, so a large source isn't decoded in full to be drawn small.
 *
 * @param imageSize The size to load at. When null, the size comes from layout where that doesn't change what is
 *   drawn, and is otherwise the source size (always, for an animated APNG). Pass [DpSize.Unspecified] to always load
 *   at the source size, e.g. for a zoomable image.
 * @param contentScale How the loaded drawable is scaled into the available space. This is applied when drawing, so
 *   unlike [scaleType], which becomes a Glide request transform, it also reaches an animated APNG.
 * @param enableApngAnimation Plays the model as an animated APNG when it is one.
 * @param skipMemoryCache Set this when the same model is loaded at several sizes, so that a stateful resource such as
 *   an APNG frame decoder is not shared across differently-sized targets.
 * @param fadeIn Fades the image in when it was not already in the memory cache.
 * @param onLoadCompleted Invoked once the load finishes, whether it succeeded or failed. Until it
 *   fires, this composable has drawn nothing.
 * @param onLoadFailed Invoked just before [onLoadCompleted] when the load finished by failing.
 */
@Composable
fun <T> GlideImage(
  modifier: Modifier = Modifier,
  model: T?,
  imageSize: DpSize? = null,
  scaleType: GlideImageScaleType = GlideImageScaleType.FIT_CENTER,
  fallback: Drawable? = null,
  error: Drawable? = fallback,
  transition: TransitionOptions<*, Drawable>? = null,
  diskCacheStrategy: DiskCacheStrategy = DiskCacheStrategy.ALL,
  contentScale: ContentScale = ContentScale.Crop,
  enableApngAnimation: Boolean = false,
  skipMemoryCache: Boolean = false,
  fadeIn: Boolean = false,
  onLoadCompleted: (() -> Unit)? = null,
  onLoadFailed: (() -> Unit)? = null
) {
  // Glide has no disk-cache encoder for an arbitrary drawable, and there is nothing for it to load anyway.
  if (model is Drawable) {
    Image(
      painter = rememberDrawablePainter(model),
      contentDescription = null,
      contentScale = contentScale,
      modifier = modifier
    )
    return
  }

  // Glide loads asynchronously and never completes in a static preview, so draw vector models directly.
  if (LocalInspectionMode.current) {
    if (model is ImageVector) {
      Image(
        painter = rememberVectorPainter(model),
        contentDescription = null,
        contentScale = contentScale,
        colorFilter = ColorFilter.tint(LocalContentColor.current),
        modifier = modifier
      )
    }
    return
  }

  var drawable by remember {
    mutableStateOf<Drawable?>(null)
  }

  var fadeInAlpha by remember {
    mutableStateOf<Animatable<Float, AnimationVector1D>?>(null)
  }

  val currentOnLoadCompleted by rememberUpdatedState(onLoadCompleted)
  val currentOnLoadFailed by rememberUpdatedState(onLoadFailed)
  val currentFadeIn by rememberUpdatedState(fadeIn)
  val slot = remember {
    var created: GlideDrawSlot? = null
    GlideDrawSlot(
      onChanged = {
        val slot = created
        if (slot != null) {
          val loaded = slot.drawable
          if (loaded != null && drawable == null) {
            fadeInAlpha = if (currentFadeIn && slot.dataSource != DataSource.MEMORY_CACHE) Animatable(0f) else null
          }

          drawable = loaded
          if (slot.failed) {
            currentOnLoadFailed?.invoke()
          }

          if (loaded != null || slot.failed) {
            currentOnLoadCompleted?.invoke()
          }
        }
      }
    ).also { created = it }
  }

  val density = LocalDensity.current
  val context = LocalContext.current
  val drawScale = if (model == null) ContentScale.Inside else contentScale

  val explicitSize: IntSize? = when {
    imageSize == null -> if (enableApngAnimation) ORIGINAL_SIZE else null
    imageSize.isUnspecified -> ORIGINAL_SIZE
    else -> with(density) { IntSize(imageSize.width.toPx().toInt(), imageSize.height.toPx().toInt()) }
  }

  val scope = rememberCoroutineScope()
  val layoutSizedRequest = remember { LayoutSizedRequest(scope) }

  DisposableEffect(model, fallback, error, diskCacheStrategy, explicitSize, scaleType, drawScale, enableApngAnimation, skipMemoryCache) {
    val start: (IntSize, GlideImageScaleType, Boolean) -> Unit = { size, requestScaleType, keepCurrent ->
      slot.load(context, size, keepCurrent) { requestManager ->
        requestManager
          .load(model)
          .fallback(fallback)
          .error(error)
          .diskCacheStrategy(diskCacheStrategy)
          .set(ApngOptions.ANIMATE, enableApngAnimation)
          .skipMemoryCache(skipMemoryCache)
          .apply {
            requestScaleType.applyTo(this)
            transition?.let(this::transition)
          }
          .override(size.width, size.height)
      }
    }

    if (explicitSize != null) {
      start(explicitSize, scaleType, false)
    } else {
      layoutSizedRequest.attach(scaleType, drawScale, start)
    }

    object : DisposableEffectResult {
      override fun dispose() {
        layoutSizedRequest.detach()
        slot.clear()
        drawable = null
      }
    }
  }

  LaunchedEffect(fadeInAlpha) {
    fadeInAlpha?.animateTo(1f, tween(FADE_IN_DURATION_MILLIS))
  }

  val sizeModifier = if (explicitSize == null) {
    remember(layoutSizedRequest) {
      Modifier.layout { measurable, constraints ->
        layoutSizedRequest.onMeasured(constraints)

        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
      }
    }
  } else {
    Modifier
  }

  val current = drawable
  Image(
    painter = if (current != null) rememberDrawablePainter(current) else EmptyPainter,
    contentDescription = null,
    contentScale = drawScale,
    modifier = (if (current != null) modifier else NotYetShown.then(modifier))
      .then(sizeModifier)
      .graphicsLayer { alpha = fadeInAlpha?.value ?: 1f }
  )
}

private val ORIGINAL_SIZE = IntSize(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL)

/**
 * Applied until there is something to show. The image is still measured, so it learns how much room it has, but takes
 * up none and draws nothing.
 */
private val NotYetShown = Modifier
  .drawWithContent {}
  .layout { measurable, constraints ->
    measurable.measure(constraints)
    layout(0, 0) {}
  }

/**
 * Starts the load during measurement, once the available room is known, so no composition is spent finding the size.
 *
 * After that, a change in the room reloads only when the requested size no longer covers it, and only once the room
 * has settled, so an animated resize is one load. The loaded image keeps being drawn in the meantime.
 */
private class LayoutSizedRequest(private val scope: CoroutineScope) {
  private var start: ((IntSize, GlideImageScaleType, Boolean) -> Unit)? = null
  private var scaleType: GlideImageScaleType = GlideImageScaleType.FIT_CENTER
  private var drawScale: ContentScale = ContentScale.Crop

  private var constraints: Constraints? = null
  private var requestedSize: IntSize? = null
  private var requestedScaleType: GlideImageScaleType? = null
  private var pending: Job? = null

  fun attach(scaleType: GlideImageScaleType, drawScale: ContentScale, start: (IntSize, GlideImageScaleType, Boolean) -> Unit) {
    this.scaleType = scaleType
    this.drawScale = drawScale
    this.start = start

    cancelPending()
    requestedSize = null
    requestedScaleType = null
    constraints?.let(::request)
  }

  fun detach() {
    cancelPending()
    start = null
  }

  fun onMeasured(constraints: Constraints) {
    if (constraints != this.constraints) {
      this.constraints = constraints
      request(constraints)
    }
  }

  /**
   * Loads no more than will be drawn, without changing what is drawn or how the image measures:
   *
   * - A cropping scale type loads at the box size, but only when the box is fixed.
   * - Drawn to fit: loads within the bounds, never scaled up, so proportions and measured size match the source.
   * - Drawn cropped into a fixed box: loads as that crop.
   * - Otherwise loads at the source size.
   */
  private fun request(constraints: Constraints) {
    val start = start ?: return

    val box = IntSize(constraints.maxWidth, constraints.maxHeight)
    val isFixedBox = constraints.hasFixedWidth && constraints.hasFixedHeight && box.width > 0 && box.height > 0
    val isDrawnToFit = drawScale == ContentScale.Fit || drawScale == ContentScale.Inside

    val size: IntSize
    val requestScaleType: GlideImageScaleType

    when {
      scaleType.crops -> {
        size = if (isFixedBox) box else ORIGINAL_SIZE
        requestScaleType = scaleType
      }

      isDrawnToFit -> {
        size = IntSize(
          width = if (constraints.hasBoundedWidth && box.width > 0) box.width else Target.SIZE_ORIGINAL,
          height = if (constraints.hasBoundedHeight && box.height > 0) box.height else Target.SIZE_ORIGINAL
        )
        requestScaleType = GlideImageScaleType.CENTER_INSIDE
      }

      drawScale == ContentScale.Crop && isFixedBox -> {
        size = box
        requestScaleType = GlideImageScaleType.CENTER_CROP
      }

      else -> {
        size = ORIGINAL_SIZE
        requestScaleType = scaleType
      }
    }

    cancelPending()

    val requestedSize = requestedSize
    if (requestedSize == null) {
      this.requestedSize = size
      this.requestedScaleType = requestScaleType
      start(size, requestScaleType, false)
    } else if (!isCovered(size, requestScaleType, requestedSize)) {
      pending = scope.launch {
        delay(RESIZE_SETTLE_MILLIS)
        pending = null
        this@LayoutSizedRequest.requestedSize = size
        this@LayoutSizedRequest.requestedScaleType = requestScaleType
        this@LayoutSizedRequest.start?.invoke(size, requestScaleType, true)
      }
    }
  }

  /**
   * A crop only fits the box it was requested for. Anything else kept its proportions, so it only falls short when
   * the box grows past it.
   */
  private fun isCovered(size: IntSize, requestScaleType: GlideImageScaleType, requestedSize: IntSize): Boolean {
    return when {
      requestScaleType != requestedScaleType -> false
      requestScaleType.crops -> size == requestedSize
      else -> isCovered(size.width, requestedSize.width) && isCovered(size.height, requestedSize.height)
    }
  }

  private fun isCovered(length: Int, requestedLength: Int): Boolean {
    return requestedLength == Target.SIZE_ORIGINAL || (length != Target.SIZE_ORIGINAL && length <= requestedLength)
  }

  private fun cancelPending() {
    pending?.cancel()
    pending = null
  }
}

private object EmptyPainter : Painter() {
  override val intrinsicSize: Size = Size.Unspecified

  override fun DrawScope.onDraw() = Unit
}

enum class GlideImageScaleType {
  /** @see [com.bumptech.glide.request.RequestOptions.fitCenter] */
  FIT_CENTER,

  /** @see [com.bumptech.glide.request.RequestOptions.centerInside] */
  CENTER_INSIDE,

  /** @see [com.bumptech.glide.request.RequestOptions.centerCrop] */
  CENTER_CROP,

  /** @see [com.bumptech.glide.request.RequestOptions.circleCrop] */
  CIRCLE_CROP;

  val crops: Boolean
    get() = this == CENTER_CROP || this == CIRCLE_CROP

  fun <TranscodeT> applyTo(builder: com.bumptech.glide.RequestBuilder<TranscodeT>): com.bumptech.glide.RequestBuilder<TranscodeT> {
    return when (this) {
      FIT_CENTER -> builder.fitCenter()
      CENTER_INSIDE -> builder.centerInside()
      CENTER_CROP -> builder.centerCrop()
      CIRCLE_CROP -> builder.circleCrop()
    }
  }
}
