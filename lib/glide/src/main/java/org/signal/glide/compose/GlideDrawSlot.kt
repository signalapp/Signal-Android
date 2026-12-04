/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.glide.compose

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.annotation.MainThread
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.RequestManager
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.request.transition.Transition
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Holds a single Glide load for something that draws itself, such as a [androidx.compose.ui.node.DrawModifierNode].
 * A memory cache hit is delivered before [load] returns, so it can be drawn in the same frame.
 *
 * Glide recycles the bitmap once the slot is cleared, so only read [drawable] at draw time and never hold on to it.
 *
 * @param onChanged Invoked on the main thread when there is something new to draw. Must not call [load] or [clear].
 */
@MainThread
class GlideDrawSlot(private val onChanged: () -> Unit) {

  var drawable: Drawable? = null
    private set

  var dataSource: DataSource? = null
    private set

  /** Whether the most recent load finished with nothing to draw. */
  var failed: Boolean = false
    private set

  private var requestManager: RequestManager? = null
  private var target: SlotTarget? = null
  private var retiredRequestManager: RequestManager? = null
  private var retiredTarget: SlotTarget? = null
  private var imageBitmap: ImageBitmap? = null
  private var notify: Boolean = true

  val hasRequest: Boolean
    get() = target != null

  /**
   * @param keepCurrent Keeps drawing what is already loaded until this load finishes.
   * @return False if the load couldn't start because [context]'s activity has been destroyed.
   */
  fun load(context: Context, size: IntSize, keepCurrent: Boolean = false, build: (RequestManager) -> RequestBuilder<Drawable>): Boolean {
    val requestManager = try {
      Glide.with(context)
    } catch (e: IllegalArgumentException) {
      clear()
      return false
    }

    if (keepCurrent && drawable != null) {
      retire()
    } else {
      clear()
    }

    val target = SlotTarget(size.width, size.height)
    this.requestManager = requestManager
    this.target = target

    build(requestManager)
      .addListener(target)
      .into(target)

    return true
  }

  fun clear() {
    release(requestManager, target)
    target = null
    requestManager = null

    releaseRetired()
    reset()
  }

  /**
   * What is being drawn belongs to the retired target if there is one, otherwise to the current target. Only the
   * other one can be released.
   */
  private fun retire() {
    val requestManager = requestManager
    val target = target

    this.requestManager = null
    this.target = null

    if (retiredTarget != null) {
      release(requestManager, target)
    } else {
      retiredRequestManager = requestManager
      retiredTarget = target
    }
  }

  private fun releaseRetired() {
    release(retiredRequestManager, retiredTarget)
    retiredRequestManager = null
    retiredTarget = null
  }

  private fun release(requestManager: RequestManager?, target: SlotTarget?) {
    if (requestManager == null || target == null) {
      return
    }

    notify = false
    try {
      requestManager.clear(target)
    } finally {
      notify = true
    }
  }

  fun DrawScope.drawCenterCrop(alpha: Float = 1f) = drawScaled(alpha, crop = true)

  fun DrawScope.drawFitCenter(alpha: Float = 1f) = drawScaled(alpha, crop = false)

  private fun DrawScope.drawScaled(alpha: Float, crop: Boolean) {
    val drawable = drawable ?: return

    if (drawable is BitmapDrawable) {
      val bitmap = drawable.bitmap
      if (bitmap == null || bitmap.isRecycled || bitmap.width == 0 || bitmap.height == 0) {
        return
      }

      val image = imageBitmap ?: bitmap.asImageBitmap().also { imageBitmap = it }
      val scale = scaleFor(bitmap.width, bitmap.height, crop)
      val dstSize = IntSize((bitmap.width * scale).roundToInt(), (bitmap.height * scale).roundToInt())
      val dstOffset = IntOffset(((size.width - dstSize.width) / 2f).roundToInt(), ((size.height - dstSize.height) / 2f).roundToInt())

      if (dstOffset.x >= 0 && dstOffset.y >= 0) {
        drawImage(image = image, dstOffset = dstOffset, dstSize = dstSize, alpha = alpha)
      } else {
        clipRect {
          drawImage(image = image, dstOffset = dstOffset, dstSize = dstSize, alpha = alpha)
        }
      }
    } else {
      val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: size.width.roundToInt()
      val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: size.height.roundToInt()
      val scale = scaleFor(width, height, crop)

      clipRect {
        translate(left = (size.width - width * scale) / 2f, top = (size.height - height * scale) / 2f) {
          drawIntoCanvas { canvas ->
            val checkpoint = canvas.nativeCanvas.save()
            canvas.nativeCanvas.scale(scale, scale)
            drawable.setBounds(0, 0, width, height)
            drawable.alpha = (alpha * 255).roundToInt()
            drawable.draw(canvas.nativeCanvas)
            canvas.nativeCanvas.restoreToCount(checkpoint)
          }
        }
      }
    }
  }

  private fun DrawScope.scaleFor(width: Int, height: Int, crop: Boolean): Float {
    val horizontal = size.width / width
    val vertical = size.height / height
    return if (crop) max(horizontal, vertical) else min(horizontal, vertical)
  }

  private fun reset() {
    drawable = null
    dataSource = null
    imageBitmap = null
    failed = false
  }

  private inner class SlotTarget(width: Int, height: Int) : CustomTarget<Drawable>(width, height), RequestListener<Drawable> {

    private var pendingDataSource: DataSource? = null

    override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
      pendingDataSource = dataSource
      return false
    }

    override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean = false

    override fun onResourceReady(resource: Drawable, transition: Transition<in Drawable>?) {
      if (this !== this@GlideDrawSlot.target) {
        return
      }

      reset()
      drawable = resource
      dataSource = pendingDataSource
      releaseRetired()
      onChanged()
    }

    override fun onLoadFailed(errorDrawable: Drawable?) {
      if (this !== this@GlideDrawSlot.target) {
        return
      }

      reset()
      failed = true
      releaseRetired()
      onChanged()
    }

    override fun onLoadCleared(placeholder: Drawable?) {
      if (this !== this@GlideDrawSlot.target) {
        return
      }

      reset()
      if (notify) {
        onChanged()
      }
    }
  }
}
