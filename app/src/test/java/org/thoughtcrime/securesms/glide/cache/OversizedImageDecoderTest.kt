/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.glide.cache

import android.app.Application
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.engine.GlideException
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.signal.glide.common.io.InputStreamFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OversizedImageDecoderTest {

  @Test
  fun `stream decoder does not block a normal sized image`() {
    assertThat(OversizedImageDecoder<Any>().handles(ByteArrayInputStream(jpeg(width = 640, height = 640)), Options())).isFalse()
  }

  @Test
  fun `stream decoder blocks an image whose header claims huge dimensions`() {
    assertThat(OversizedImageDecoder<Any>().handles(ByteArrayInputStream(jpeg(width = 35_500, height = 35_500)), Options())).isTrue()
  }

  @Test
  fun `stream decoder does not block data that is not an image`() {
    assertThat(OversizedImageDecoder<Any>().handles(ByteArrayInputStream(ByteArray(256) { it.toByte() }), Options())).isFalse()
  }

  @Test
  fun `stream factory decoder blocks an image whose header claims huge dimensions`() {
    val data = jpeg(width = 35_500, height = 35_500)
    val factory = object : InputStreamFactory {
      override fun create(): InputStream = ByteArrayInputStream(data)
    }

    assertThat(OversizedImageStreamFactoryDecoder<Any>().handles(factory, Options())).isTrue()
  }

  @Test
  fun `byte buffer decoder blocks an image whose header claims huge dimensions`() {
    assertThat(OversizedImageByteBufferDecoder<Any>().handles(ByteBuffer.wrap(jpeg(width = 35_500, height = 35_500)), Options())).isTrue()
  }

  @Test
  fun `byte buffer decoder leaves the buffer position untouched`() {
    val buffer = ByteBuffer.wrap(jpeg(width = 640, height = 640))

    OversizedImageByteBufferDecoder<Any>().handles(buffer, Options())

    assertThat(buffer.position()).isEqualTo(0)
  }

  @Test
  fun `stream decoder blocks a gif whose header claims huge dimensions`() {
    assertThat(OversizedImageDecoder<Any>().handles(ByteArrayInputStream(gif(width = 30_000, height = 30_000)), Options())).isTrue()
  }

  @Test
  fun `stream decoder does not block a normal sized gif`() {
    assertThat(OversizedImageDecoder<Any>().handles(ByteArrayInputStream(gif(width = 640, height = 640)), Options())).isFalse()
  }

  @Test
  fun `file descriptor decoder blocks an image whose header claims huge dimensions`() {
    withFileDescriptor(jpeg(width = 35_500, height = 35_500)) {
      assertThat(OversizedImageFileDescriptorDecoder<Any>().handles(it, Options())).isTrue()
    }
  }

  @Test
  fun `file descriptor decoder does not block a normal sized image`() {
    withFileDescriptor(jpeg(width = 640, height = 640)) {
      assertThat(OversizedImageFileDescriptorDecoder<Any>().handles(it, Options())).isFalse()
    }
  }

  @Test
  fun `decode throws GlideException so that Glide aborts the decode path`() {
    assertThrows(GlideException::class.java) {
      OversizedImageDecoder<Any>().decode(ByteArrayInputStream(jpeg(width = 35_500, height = 35_500)), 100, 100, Options())
    }
  }

  @Test
  fun `stream decoder does not block a 200 megapixel baseline jpeg`() {
    assertThat(OversizedImageDecoder<Any>().handles(ByteArrayInputStream(jpeg(width = 16_320, height = 12_240)), Options())).isFalse()
  }

  @Test
  fun `stream decoder blocks a progressive jpeg that would need a huge coefficient buffer`() {
    assertThat(OversizedImageDecoder<Any>().handles(ByteArrayInputStream(jpeg(width = 14_000, height = 14_000, progressive = true)), Options())).isTrue()
  }

  @Test
  fun `stream decoder does not block a reasonably sized progressive jpeg`() {
    assertThat(OversizedImageDecoder<Any>().handles(ByteArrayInputStream(jpeg(width = 4_000, height = 4_000, progressive = true)), Options())).isFalse()
  }

  private fun withFileDescriptor(data: ByteArray, block: (ParcelFileDescriptor) -> Unit) {
    val file = File.createTempFile("oversized", ".img")
    try {
      file.writeBytes(data)
      ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use(block)
    } finally {
      file.delete()
    }
  }

  /**
   * A single-pixel GIF whose logical screen and image descriptor both claim the given dimensions.
   */
  private fun gif(width: Int, height: Int): ByteArray {
    fun le16(value: Int) = byteArrayOf(value.toByte(), (value shr 8).toByte())

    return "GIF89a".toByteArray() +
      le16(width) + le16(height) + byteArrayOf(0x80.toByte(), 0, 0) +
      byteArrayOf(0, 0, 0, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()) +
      byteArrayOf(0x2C) + le16(0) + le16(0) + le16(width) + le16(height) + byteArrayOf(0) +
      byteArrayOf(0x02, 0x02, 0x44, 0x01, 0x00) +
      byteArrayOf(0x3B)
  }

  /**
   * Encodes a small baseline JPEG and rewrites its frame header, which is all the size check reads. Marking it progressive leaves the scan data invalid.
   */
  private fun jpeg(width: Int, height: Int, progressive: Boolean = false): ByteArray {
    val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
    val data = ByteArrayOutputStream().use {
      bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)
      it.toByteArray()
    }

    val sof = (0 until data.size - 1).first { data[it] == 0xFF.toByte() && data[it + 1] == 0xC0.toByte() }
    if (progressive) {
      data[sof + 1] = 0xC2.toByte()
    }
    data[sof + 5] = (height shr 8).toByte()
    data[sof + 6] = height.toByte()
    data[sof + 7] = (width shr 8).toByte()
    data[sof + 8] = width.toByte()

    return data
  }
}
