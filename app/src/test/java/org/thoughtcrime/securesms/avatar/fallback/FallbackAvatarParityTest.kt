/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.avatar.fallback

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
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.signal.emoji.EmojiDependenciesRule
import org.signal.emoji.EmojiSource
import org.thoughtcrime.securesms.conversation.colors.AvatarColor
import kotlin.math.abs
import kotlin.math.max

/**
 * Emoji are only compared as drawn by the system font, as the bundled emoji sheets can't be loaded under Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FallbackAvatarParityTest {

  @get:Rule
  val emoji = EmojiDependenciesRule(ApplicationProvider.getApplicationContext())

  private val context: Context = ApplicationProvider.getApplicationContext()

  @Before
  fun setUp() {
    EmojiSource.refresh()
  }

  @Test
  fun `initials match at every size class`() {
    SIZES.forEach { assertSameDrawing(FallbackAvatar.Text("PP", AvatarColor.A120), it, it) }
  }

  @Test
  fun `single wide initial matches`() {
    assertSameDrawing(FallbackAvatar.Text("W", AvatarColor.A200), 120, 120)
  }

  @Test
  fun `right to left initials match`() {
    assertSameDrawing(FallbackAvatar.Text("אב", AvatarColor.A120), 120, 120)
  }

  @Test
  fun `emoji initials match`() {
    assertSameDrawing(FallbackAvatar.Text("😀P", AvatarColor.A120), 120, 120)
  }

  @Test
  fun `icons match at every size class`() {
    val avatars = listOf(
      FallbackAvatar.Resource.Person(AvatarColor.A120),
      FallbackAvatar.Resource.Group(AvatarColor.A130),
      FallbackAvatar.Resource.NoteToSelf(AvatarColor.A140),
      FallbackAvatar.Resource.DistributionList(AvatarColor.A150),
      FallbackAvatar.Resource.CallLink(AvatarColor.A160),
      FallbackAvatar.Resource.Organization(AvatarColor.A170)
    )

    avatars.forEach { avatar -> SIZES.forEach { assertSameDrawing(avatar, it, it) } }
  }

  @Test
  fun `theme colored avatars match`() {
    assertSameDrawing(FallbackAvatar.Resource.Person(AvatarColor.UNKNOWN), 120, 120)
    assertSameDrawing(FallbackAvatar.Resource.Person(AvatarColor.ON_SURFACE_VARIANT), 120, 120)
  }

  @Test
  fun `avatars that are not square match`() {
    assertSameDrawing(FallbackAvatar.Resource.Person(AvatarColor.A120), 160, 100)
    assertSameDrawing(FallbackAvatar.Resource.Person(AvatarColor.A120), 100, 160)
    assertSameDrawing(FallbackAvatar.Text("PP", AvatarColor.A120), 160, 100)
  }

  @Test
  fun `transparent avatar draws nothing`() {
    val bitmap = drawWithRenderer(FallbackAvatar.Transparent, 64, 64)

    val pixels = IntArray(64 * 64)
    bitmap.getPixels(pixels, 0, 64, 0, 0, 64, 64)
    assertTrue(pixels.all { it == Color.TRANSPARENT })
  }

  private fun assertSameDrawing(avatar: FallbackAvatar, width: Int, height: Int) {
    val expected = drawWithDrawable(avatar, width, height)
    val actual = drawWithRenderer(avatar, width, height)

    val expectedPixels = IntArray(width * height).also { expected.getPixels(it, 0, width, 0, 0, width, height) }
    val actualPixels = IntArray(width * height).also { actual.getPixels(it, 0, width, 0, 0, width, height) }

    assertTrue("Nothing was drawn for $avatar at ${width}x$height", expectedPixels.any { it != Color.TRANSPARENT })

    val differing = expectedPixels.indices.count { channelDelta(expectedPixels[it], actualPixels[it]) > CHANNEL_TOLERANCE }
    val fraction = differing.toFloat() / expectedPixels.size

    assertTrue("$avatar at ${width}x$height differs in $differing pixels (${fraction * 100}%)", fraction <= PIXEL_TOLERANCE)
  }

  private fun drawWithDrawable(avatar: FallbackAvatar, width: Int, height: Int): Bitmap {
    val bitmap = createBitmap(width, height)
    val drawable = FallbackAvatarDrawable(context, avatar).circleCrop()
    drawable.setBounds(0, 0, width, height)
    drawable.draw(Canvas(bitmap))
    return bitmap
  }

  private fun drawWithRenderer(avatar: FallbackAvatar, width: Int, height: Int): Bitmap {
    val bitmap = createBitmap(width, height)
    val renderer = FallbackAvatarRenderer(invalidate = {})

    CanvasDrawScope().draw(
      density = Density(context),
      layoutDirection = LayoutDirection.Ltr,
      canvas = androidx.compose.ui.graphics.Canvas(bitmap.asImageBitmap()),
      size = Size(width.toFloat(), height.toFloat())
    ) {
      with(renderer) { drawFallbackAvatar(context, avatar) }
    }

    return bitmap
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
    private val SIZES = listOf(24, 48, 120)

    /** A stretched icon rasterizes slightly differently at its edges. */
    private const val CHANNEL_TOLERANCE = 8
    private const val PIXEL_TOLERANCE = 0.0f
  }
}
