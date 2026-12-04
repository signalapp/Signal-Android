/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.avatar

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.database.model.StoryViewState
import kotlin.math.abs
import kotlin.math.max

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StoryRingParityTest {

  private val context: Context = ApplicationProvider.getApplicationContext()

  @Test
  fun `unviewed ring matches the view`() {
    SIZES.forEach { assertSameDrawing(StoryRingStyle.UNVIEWED, R.drawable.avatar_story_ring_active, it) }
  }

  @Test
  fun `viewed ring matches the view`() {
    SIZES.forEach { assertSameDrawing(StoryRingStyle.VIEWED, R.drawable.avatar_story_ring_inactive, it) }
  }

  @Test
  fun `each story state maps to its ring`() {
    assertThat(StoryRingStyle.from(StoryViewState.NONE)).isNull()
    assertThat(StoryRingStyle.from(StoryViewState.UNVIEWED)).isEqualTo(StoryRingStyle.UNVIEWED)
    assertThat(StoryRingStyle.from(StoryViewState.VIEWED)).isEqualTo(StoryRingStyle.VIEWED)
  }

  private fun assertSameDrawing(style: StoryRingStyle, drawableRes: Int, size: Int) {
    val expected = createBitmap(size, size)
    val drawable = ContextCompat.getDrawable(context, drawableRes)!!
    drawable.setBounds(0, 0, size, size)
    drawable.draw(Canvas(expected))

    val actual = createBitmap(size, size)
    CanvasDrawScope().draw(
      density = Density(context),
      layoutDirection = LayoutDirection.Ltr,
      canvas = androidx.compose.ui.graphics.Canvas(actual.asImageBitmap()),
      size = Size(size.toFloat(), size.toFloat())
    ) {
      with(StoryRingRenderer()) { drawStoryRing(context, style) }
    }

    val expectedPixels = pixels(expected)
    val actualPixels = pixels(actual)
    assertTrue("Nothing was drawn for $style at $size", expectedPixels.any { it != Color.TRANSPARENT })

    val differing = expectedPixels.indices.count { channelDelta(expectedPixels[it], actualPixels[it]) > CHANNEL_TOLERANCE }
    val fraction = differing.toFloat() / expectedPixels.size
    assertTrue("$style at $size differs in $differing pixels (${fraction * 100}%)", fraction <= PIXEL_TOLERANCE)
  }

  private fun pixels(bitmap: Bitmap): IntArray {
    return IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
  }

  /** Compares premultiplied channels. Unpremultiplied, a nearly transparent pixel's color difference is exaggerated. */
  private fun channelDelta(first: Int, second: Int): Int {
    return max(
      max(abs(Color.alpha(first) - Color.alpha(second)), abs(premultiplied(first, Color.red(first)) - premultiplied(second, Color.red(second)))),
      max(abs(premultiplied(first, Color.green(first)) - premultiplied(second, Color.green(second))), abs(premultiplied(first, Color.blue(first)) - premultiplied(second, Color.blue(second))))
    )
  }

  private fun premultiplied(pixel: Int, channel: Int): Int = channel * Color.alpha(pixel) / 255

  companion object {
    private val SIZES = listOf(48, 96, 144)

    private const val CHANNEL_TOLERANCE = 8
    private const val PIXEL_TOLERANCE = 0.0f
  }
}
