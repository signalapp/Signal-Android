/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.util.bitmaps

import android.graphics.BitmapFactory
import org.signal.core.util.logging.Log
import org.signal.core.util.mebiBytes
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Decides from the image header whether an image is safe to decode. Some decoders size their working memory from the header dimensions even when asked to
 * downsample, so this has to run before decoding starts.
 *
 * Images that decode in a streaming fashion, like the baseline JPEGs that cameras produce, are only held to [MAX_PIXELS] so that they can be downsampled.
 * Formats that need a source-sized buffer are also held to [MAX_DECODE_BYTES]. See [ImageDecodeCost].
 */
object ImageSizeLimit {

  private val TAG = Log.tag(ImageSizeLimit::class)

  const val MAX_PIXELS = 210_000_000L

  @JvmField
  val MAX_DECODE_BYTES: Long = 256.mebiBytes.inWholeBytes

  private val MAX_HEADER_BYTES: Int = 1.mebiBytes.inWholeBytes.toInt()

  private const val OUTPUT_BYTES_PER_PIXEL = 4

  /**
   * Reads the image header from [inputStream] without closing it. Data whose dimensions can't be read is not considered too large.
   *
   * @param fullResolution True if the caller will decode at full resolution, in which case the output bitmap counts against [MAX_DECODE_BYTES].
   * @param maxBytesRead The most this may read from [inputStream], for callers that can only rewind so far. An image that can't be checked within that is
   *   treated as too large.
   */
  @JvmStatic
  @JvmOverloads
  @Throws(IOException::class)
  fun exceedsLimit(inputStream: InputStream, fullResolution: Boolean = false, maxBytesRead: Long = Long.MAX_VALUE): Boolean {
    val limitedStream = LimitedInputStream(inputStream, maxBytesRead)
    val stream = BufferedInputStream(limitedStream)
    stream.mark(MAX_HEADER_BYTES)

    val estimate = ImageDecodeCost.estimate(stream)
    if (limitedStream.limitReached) {
      Log.w(TAG, "Image couldn't be checked within $maxBytesRead bytes.")
      return true
    }

    return when (estimate) {
      is ImageDecodeCost.Result.Known -> {
        exceedsLimit(estimate.width, estimate.height, estimate.workingBytes, fullResolution)
      }
      is ImageDecodeCost.Result.Malformed -> {
        val (width, height) = stream.resetAndReadBounds(limitedStream) ?: return true
        exceedsLimit(width, height, width.toLong() * height * estimate.worstCaseBytesPerPixel, fullResolution)
      }
      ImageDecodeCost.Result.Unrecognized -> {
        val (width, height) = stream.resetAndReadBounds(limitedStream) ?: return true
        exceedsLimit(width, height, 0, fullResolution)
      }
    }
  }

  /**
   * Reads the image header from [fileDescriptor]. The descriptor's position is left unchanged if it is seekable. Data whose dimensions can't be read is not
   * considered too large.
   */
  @JvmStatic
  @JvmOverloads
  @Throws(IOException::class)
  fun exceedsLimit(fileDescriptor: FileDescriptor, fullResolution: Boolean = false): Boolean {
    // Not closed, since that would close the caller's descriptor.
    val stream = FileInputStream(fileDescriptor)
    val start = try {
      stream.channel.position()
    } catch (e: IOException) {
      null
    }

    try {
      return exceedsLimit(stream, fullResolution)
    } finally {
      if (start != null) {
        stream.channel.position(start)
      }
    }
  }

  /**
   * Data whose dimensions can't be read is not considered too large.
   */
  @JvmStatic
  @JvmOverloads
  fun exceedsLimit(data: ByteArray, fullResolution: Boolean = false): Boolean {
    return exceedsLimit(ByteArrayInputStream(data), fullResolution)
  }

  private fun exceedsLimit(width: Int, height: Int, workingBytes: Long, fullResolution: Boolean): Boolean {
    if (width <= 0 || height <= 0) {
      return false
    }

    val pixels = width.toLong() * height
    val decodeBytes = workingBytes + if (fullResolution) pixels * OUTPUT_BYTES_PER_PIXEL else 0
    val exceeds = pixels >= MAX_PIXELS || decodeBytes > MAX_DECODE_BYTES

    if (exceeds) {
      Log.w(TAG, "Image exceeds the decode limit: ${width}x$height, $decodeBytes bytes")
    }

    return exceeds
  }

  /**
   * Returns null if the stream can't be rewound or [limitedStream] runs out before the bounds are read, or otherwise the dimensions as read by
   * [BitmapFactory], which may be non-positive if they couldn't be read.
   */
  private fun BufferedInputStream.resetAndReadBounds(limitedStream: LimitedInputStream): Pair<Int, Int>? {
    try {
      reset()
    } catch (e: IOException) {
      Log.w(TAG, "Image header was too large to check.")
      return null
    }

    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeStream(this, null, options)

    if (limitedStream.limitReached) {
      Log.w(TAG, "Image bounds couldn't be read within the read limit.")
      return null
    }

    return options.outWidth to options.outHeight
  }

  private class LimitedInputStream(source: InputStream, private val maxBytes: Long) : FilterInputStream(source) {
    private var count = 0L

    var limitReached = false
      private set

    override fun read(): Int {
      if (count >= maxBytes) {
        limitReached = true
        return -1
      }
      val value = super.read()
      if (value != -1) {
        count++
      }
      return value
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
      if (len == 0) {
        return 0
      }
      if (count >= maxBytes) {
        limitReached = true
        return -1
      }
      val read = super.read(b, off, minOf(len.toLong(), maxBytes - count).toInt())
      if (read > 0) {
        count += read
      }
      return read
    }

    override fun skip(n: Long): Long {
      if (count >= maxBytes) {
        limitReached = true
        return 0
      }
      val skipped = super.skip(minOf(n, maxBytes - count))
      count += skipped
      return skipped
    }

    override fun markSupported(): Boolean = false
  }
}
