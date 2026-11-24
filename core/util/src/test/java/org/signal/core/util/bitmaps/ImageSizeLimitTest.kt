/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.util.bitmaps

import android.app.Application
import android.graphics.BitmapFactory
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class ImageSizeLimitTest {

  @Test
  fun `an image of exactly MAX_PIXELS exceeds the limit`() {
    assertThat(ImageSizeLimit.exceedsLimit(jpeg(width = 15_000, height = 14_000))).isTrue()
  }

  @Test
  fun `an image just under MAX_PIXELS does not exceed the limit`() {
    assertThat(ImageSizeLimit.exceedsLimit(jpeg(width = 15_000, height = 13_999))).isFalse()
  }

  @Test
  fun `full resolution decodes count the output bitmap against the limit`() {
    val data = jpeg(width = 10_000, height = 10_000)

    assertThat(ImageSizeLimit.exceedsLimit(data, fullResolution = false)).isFalse()
    assertThat(ImageSizeLimit.exceedsLimit(data, fullResolution = true)).isTrue()
  }

  @Test
  fun `an unrecognized image whose bounds can't be read within the read limit exceeds the limit`() {
    val data = ByteArray(64 * 1024)
    mockkStatic(BitmapFactory::class)
    try {
      every { BitmapFactory.decodeStream(any(), any(), any()) } answers {
        firstArg<InputStream>().readBytes()
        null
      }

      assertThat(ImageSizeLimit.exceedsLimit(ByteArrayInputStream(data))).isFalse()
      assertThat(ImageSizeLimit.exceedsLimit(ByteArrayInputStream(data), maxBytesRead = 32 * 1024)).isTrue()
    } finally {
      unmockkStatic(BitmapFactory::class)
    }
  }

  @Test
  fun `file descriptor check leaves the descriptor position untouched`() {
    val file = File.createTempFile("image-size-limit", ".jpg")
    try {
      file.writeBytes(jpeg(width = 640, height = 640))
      RandomAccessFile(file, "r").use {
        it.seek(3)

        ImageSizeLimit.exceedsLimit(it.fd)

        assertThat(FileInputStream(it.fd).channel.position()).isEqualTo(3L)
      }
    } finally {
      file.delete()
    }
  }

  @Test
  fun `a truncated image is not treated as too large`() {
    withUnreadableBounds {
      assertThat(ImageSizeLimit.exceedsLimit(ByteArrayInputStream(truncatedJpeg()))).isFalse()
    }
  }

  @Test
  fun `file descriptor check of a truncated image leaves the descriptor usable`() {
    val file = File.createTempFile("image-size-limit", ".jpg")
    try {
      file.writeBytes(truncatedJpeg())
      RandomAccessFile(file, "r").use {
        withUnreadableBounds {
          assertThat(ImageSizeLimit.exceedsLimit(it.fd)).isFalse()
        }
        assertThat(FileInputStream(it.fd).channel.position()).isEqualTo(0L)
      }
    } finally {
      file.delete()
    }
  }

  private fun withUnreadableBounds(block: () -> Unit) {
    mockkStatic(BitmapFactory::class)
    try {
      every { BitmapFactory.decodeStream(any(), any(), any()) } returns null
      block()
    } finally {
      unmockkStatic(BitmapFactory::class)
    }
  }

  /**
   * A JPEG whose first segment claims more bytes than the file contains.
   */
  private fun truncatedJpeg(): ByteArray = bytes(0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x40, 1, 2, 3, 4)

  /**
   * The header of a baseline 4:2:0 JPEG, up to the start of its first scan.
   */
  private fun jpeg(width: Int, height: Int): ByteArray {
    val sof = bytes(0xFF, 0xC0, 0x00, 17, 8, height shr 8, height, width shr 8, width, 3, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1)
    val sos = bytes(0xFF, 0xDA, 0x00, 12, 3, 1, 0, 2, 0x11, 3, 0x11, 0, 63, 0)
    return bytes(0xFF, 0xD8) + sof + sos
  }

  private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }
}
