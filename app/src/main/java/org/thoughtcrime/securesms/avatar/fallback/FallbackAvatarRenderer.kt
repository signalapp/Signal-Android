/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.avatar.fallback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import androidx.annotation.MainThread
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.IntOffset
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import org.signal.emoji.EmojiProvider
import org.signal.emoji.EmojiSpan
import org.thoughtcrime.securesms.avatar.AvatarRenderer
import org.thoughtcrime.securesms.avatar.Avatars
import org.thoughtcrime.securesms.conversation.colors.AvatarColorPair
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Compose counterpart of [FallbackAvatarDrawable] with a circle crop; the two must draw the same thing. Icon bitmaps,
 * text size and text layout are cached between draws.
 *
 * @param invalidate Invoked when something already drawn changes, such as an emoji finishing loading.
 */
@MainThread
internal class FallbackAvatarRenderer(private val invalidate: () -> Unit) {

  private var prepared: Prepared? = null

  private val emojiCallback = object : Drawable.Callback {
    override fun invalidateDrawable(who: Drawable) = invalidate()
    override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) = Unit
    override fun unscheduleDrawable(who: Drawable, what: Runnable) = Unit
  }

  fun reset() {
    prepared = null
  }

  /**
   * @param emojify When false, emoji in initials are left to the font.
   */
  fun DrawScope.drawFallbackAvatar(context: Context, fallbackAvatar: FallbackAvatar, emojify: Boolean = true, alpha: Float = 1f) {
    val width = size.width.roundToInt()
    val height = size.height.roundToInt()
    if (width <= 0 || height <= 0 || fallbackAvatar == FallbackAvatar.Transparent) {
      return
    }

    val uiMode = context.resources.configuration.uiMode
    val prepared = prepared?.takeIf { it.matches(fallbackAvatar, width, height, uiMode, emojify) }
      ?: prepare(context, fallbackAvatar, width, height, uiMode, emojify).also { prepared = it }

    val background = Color(prepared.colors.backgroundColor)
    if (width == height) {
      drawCircle(color = background, alpha = alpha)
    } else {
      drawRoundRect(color = background, cornerRadius = CornerRadius(min(width, height) * 0.5f), alpha = alpha)
    }

    val icon = prepared.icon
    if (icon != null) {
      drawImage(
        image = icon,
        dstOffset = prepared.iconOffset,
        alpha = alpha,
        colorFilter = prepared.iconTint
      )
    }

    val layout = prepared.layout
    if (layout != null) {
      translate(left = prepared.textX, top = prepared.textY) {
        drawIntoCanvas { layout.draw(it.nativeCanvas) }
      }
    }
  }

  private fun prepare(context: Context, fallbackAvatar: FallbackAvatar, width: Int, height: Int, uiMode: Int, emojify: Boolean): Prepared {
    val colors = AvatarColorPair.create(context, fallbackAvatar.color)

    return when (fallbackAvatar) {
      is FallbackAvatar.Resource -> {
        val insetX = ((width - (width * FallbackAvatar.ICON_TO_BACKGROUND_SCALE)) / 2f).toInt()
        val insetY = ((height - (height * FallbackAvatar.ICON_TO_BACKGROUND_SCALE)) / 2f).toInt()
        val iconRes = fallbackAvatar.getIconBySize(FallbackAvatar.getSizeByPx(width))

        Prepared(
          fallbackAvatar = fallbackAvatar,
          width = width,
          height = height,
          uiMode = uiMode,
          emojify = emojify,
          colors = colors,
          icon = getIcon(context, iconRes, width - (insetX * 2), height - (insetY * 2)),
          iconOffset = IntOffset(insetX, insetY),
          iconTint = ColorFilter.tint(Color(colors.foregroundColor), BlendMode.SrcAtop)
        )
      }

      is FallbackAvatar.Text -> {
        val layout = getTextLayout(context, fallbackAvatar.content, width, colors.foregroundColor, emojify)
        val lineWidth = layout.getLineWidth(0)
        val centered = (width - lineWidth) / 2

        Prepared(
          fallbackAvatar = fallbackAvatar,
          width = width,
          height = height,
          uiMode = uiMode,
          emojify = emojify,
          colors = colors,
          layout = layout,
          textX = if (layout.getParagraphDirection(0) == Layout.DIR_LEFT_TO_RIGHT) centered else -centered,
          textY = ((width / 2) - (layout.height / 2)).toFloat()
        )
      }

      FallbackAvatar.Transparent -> error("Nothing to draw for a transparent avatar.")
    }
  }

  private fun getTextLayout(context: Context, text: String, width: Int, foregroundColor: Int, emojify: Boolean): StaticLayout {
    val key = TextKey(text, width, foregroundColor)
    val candidates = if (emojify) EmojiProvider.getCandidates(text) else null
    val hasEmoji = candidates != null && candidates.size() > 0

    if (!hasEmoji) {
      textLayouts.get(key)?.let { return it }
    }

    val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
      typeface = AvatarRenderer.getTypeface(context)
      color = foregroundColor
      density = context.resources.displayMetrics.density
      textSize = Avatars.getTextSizeForLength(context, text, width * TEXT_WIDTH_FRACTION, width * MAX_TEXT_SIZE_FRACTION)
    }

    val content: CharSequence = if (hasEmoji) {
      EmojiProvider.emojify(context, candidates, text, textPaint, false, true) ?: text
    } else {
      text
    }

    if (content is Spanned) {
      content.getSpans(0, content.length, EmojiSpan::class.java).forEach { it.drawable.callback = emojiCallback }
    }

    @Suppress("DEPRECATION")
    val layout = StaticLayout(SpannableString(content), textPaint, width, Layout.Alignment.ALIGN_NORMAL, 0f, 0f, true)

    if (!hasEmoji) {
      textLayouts.put(key, layout)
    }

    return layout
  }

  private class Prepared(
    val fallbackAvatar: FallbackAvatar,
    val width: Int,
    val height: Int,
    val uiMode: Int,
    val emojify: Boolean,
    val colors: AvatarColorPair,
    val icon: ImageBitmap? = null,
    val iconOffset: IntOffset = IntOffset.Zero,
    val iconTint: ColorFilter? = null,
    val layout: StaticLayout? = null,
    val textX: Float = 0f,
    val textY: Float = 0f
  ) {
    fun matches(fallbackAvatar: FallbackAvatar, width: Int, height: Int, uiMode: Int, emojify: Boolean): Boolean {
      return this.fallbackAvatar == fallbackAvatar && this.width == width && this.height == height && this.uiMode == uiMode && this.emojify == emojify
    }
  }

  private data class IconKey(val iconRes: Int, val width: Int, val height: Int)

  private data class TextKey(val text: String, val width: Int, val foregroundColor: Int)

  companion object {
    private const val TEXT_WIDTH_FRACTION = 0.8f
    private const val MAX_TEXT_SIZE_FRACTION = 0.45f

    private val icons = LruCache<IconKey, ImageBitmap>(32)
    private val textLayouts = LruCache<TextKey, StaticLayout>(64)

    private fun getIcon(context: Context, iconRes: Int, width: Int, height: Int): ImageBitmap? {
      if (width <= 0 || height <= 0) {
        return null
      }

      val key = IconKey(iconRes, width, height)
      icons.get(key)?.let { return it }

      val drawable = ContextCompat.getDrawable(context, iconRes) ?: return null
      val bitmap: Bitmap = createBitmap(width, height)
      drawable.setBounds(0, 0, width, height)
      drawable.draw(Canvas(bitmap))

      return bitmap.asImageBitmap().also { icons.put(key, it) }
    }
  }
}
