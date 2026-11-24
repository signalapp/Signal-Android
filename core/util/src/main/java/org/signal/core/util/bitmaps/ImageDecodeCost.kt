/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.util.bitmaps

import org.signal.core.util.stream.NonClosingInputStream
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream

/**
 * Reads just enough of an image header to estimate how much memory a decoder holds beyond the output bitmap, even when downsampling.
 *
 * Streaming formats (single-scan JPEG, non-interlaced PNG, lossy WebP without alpha) need memory proportional to a row, which is treated as zero. The rest
 * need a buffer proportional to the full source image:
 * - Multi-scan JPEG (progressive, or non-interleaved): libjpeg-turbo keeps every DCT coefficient, 2 bytes per sample.
 * - Interlaced PNG: Skia buffers every row.
 * - Lossless WebP: libwebp decodes the full ARGB image. Alpha and animated WebP are treated the same way.
 * - GIF: decoders keep a full-size frame.
 */
internal object ImageDecodeCost {

  sealed interface Result {
    data class Known(val width: Int, val height: Int, val workingBytes: Long) : Result

    /** A recognized format whose header couldn't be parsed. A decoder might still accept it, so the caller should assume the worst. */
    data class Malformed(val worstCaseBytesPerPixel: Int) : Result

    data object Unrecognized : Result
  }

  private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

  private const val JPEG_WORST_CASE_BYTES_PER_PIXEL = 8
  private const val PNG_WORST_CASE_BYTES_PER_PIXEL = 8
  private const val FULL_FRAME_BYTES_PER_PIXEL = 4

  private const val ANIMATION_FLAG = 0x02
  private const val ALPHA_FLAG = 0x10

  private const val MAGIC_LENGTH = 12

  fun estimate(input: InputStream): Result {
    val magic = ByteArray(MAGIC_LENGTH)
    val magicLength = input.readUpTo(magic)
    val stream = SequenceInputStream(ByteArrayInputStream(magic, 0, magicLength), NonClosingInputStream(input))

    return when (formatOf(magic, magicLength)) {
      Format.JPEG -> parseOrMalformed(JPEG_WORST_CASE_BYTES_PER_PIXEL) { parseJpeg(stream) }
      Format.PNG -> parseOrMalformed(PNG_WORST_CASE_BYTES_PER_PIXEL) { parsePng(stream) }
      Format.GIF -> parseOrMalformed(FULL_FRAME_BYTES_PER_PIXEL) { parseGif(stream) }
      Format.WEBP -> parseOrMalformed(FULL_FRAME_BYTES_PER_PIXEL) { parseWebp(stream) }
      null -> Result.Unrecognized
    }
  }

  private fun formatOf(buffer: ByteArray, available: Int): Format? {
    fun ascii(at: Int, value: String): Boolean = value.indices.all { buffer[at + it] == value[it].code.toByte() }

    return when {
      available >= 2 && buffer[0] == 0xFF.toByte() && buffer[1] == 0xD8.toByte() -> Format.JPEG
      available >= 8 && PNG_SIGNATURE.indices.all { buffer[it] == PNG_SIGNATURE[it] } -> Format.PNG
      available >= 6 && (ascii(0, "GIF87a") || ascii(0, "GIF89a")) -> Format.GIF
      available >= 12 && ascii(0, "RIFF") && ascii(8, "WEBP") -> Format.WEBP
      else -> null
    }
  }

  private inline fun parseOrMalformed(worstCaseBytesPerPixel: Int, parse: () -> Result?): Result {
    return try {
      parse() ?: Result.Malformed(worstCaseBytesPerPixel)
    } catch (e: IOException) {
      Result.Malformed(worstCaseBytesPerPixel)
    }
  }

  /**
   * Walks markers the same way libjpeg-turbo does, up to the first SOS. libjpeg-turbo allocates the whole-image coefficient buffer when the file is progressive
   * or the first scan doesn't contain every component.
   */
  private fun parseJpeg(stream: InputStream): Result? {
    stream.skipFully(2)

    var frame: JpegFrame? = null

    while (true) {
      val marker = stream.nextJpegMarker()
      when (marker) {
        0xD8, 0xD9 -> {
          return null
        }
        0x01, in 0xD0..0xD7 -> {
          continue
        }
        0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF -> {
          if (frame != null) {
            return null
          }
          frame = stream.readJpegFrame(marker) ?: return null
        }
        0xDA -> {
          val sof = frame ?: return null
          stream.readU16()
          val componentsInScan = stream.readU8()
          val multiScan = sof.progressive || sof.hierarchical || componentsInScan < sof.components.size
          return Result.Known(sof.width, sof.height, if (multiScan) sof.coefficientBytes() else 0)
        }
        else -> {
          val length = stream.readU16()
          if (length < 2) {
            return null
          }
          stream.skipFully(length - 2L)
        }
      }
    }
  }

  private fun parsePng(stream: InputStream): Result.Known? {
    stream.skipFully(8)
    stream.readU32()
    if (stream.readAscii(4) != "IHDR") {
      return null
    }

    val width = stream.readU32()
    val height = stream.readU32()
    val bitDepth = stream.readU8()
    stream.skipFully(3)
    val interlaced = stream.readU8() == 1

    if (width !in 1..Int.MAX_VALUE || height !in 1..Int.MAX_VALUE) {
      return null
    }

    val bytesPerPixel = if (bitDepth == 16) 8 else 4
    return Result.Known(width.toInt(), height.toInt(), if (interlaced) width * height * bytesPerPixel else 0)
  }

  private fun parseGif(stream: InputStream): Result.Known? {
    stream.skipFully(6)
    val width = stream.readU16LE()
    val height = stream.readU16LE()

    if (width == 0 || height == 0) {
      return null
    }

    return Result.Known(width, height, width.toLong() * height * FULL_FRAME_BYTES_PER_PIXEL)
  }

  private fun parseWebp(stream: InputStream): Result.Known? {
    stream.skipFully(12)

    var canvas: Pair<Int, Int>? = null

    while (true) {
      val fourCc = stream.readAscii(4)
      val size = stream.readU32LE()
      val paddedSize = size + (size and 1)

      when (fourCc) {
        "VP8 " -> {
          stream.skipFully(6)
          val width = stream.readU16LE() and 0x3FFF
          val height = stream.readU16LE() and 0x3FFF
          val (canvasWidth, canvasHeight) = canvas ?: (width to height)
          return if (canvasWidth > 0 && canvasHeight > 0) Result.Known(canvasWidth, canvasHeight, 0) else null
        }
        "VP8L" -> {
          if (stream.readU8() != 0x2F) {
            return null
          }
          val bits = stream.readU32LE()
          val width = (bits and 0x3FFF).toInt() + 1
          val height = ((bits shr 14) and 0x3FFF).toInt() + 1
          val (canvasWidth, canvasHeight) = canvas ?: (width to height)
          return Result.Known(canvasWidth, canvasHeight, canvasWidth.toLong() * canvasHeight * FULL_FRAME_BYTES_PER_PIXEL)
        }
        "VP8X" -> {
          if (canvas != null || size < 10) {
            return null
          }
          val flags = stream.readU8()
          stream.skipFully(3)
          val width = stream.readU24LE() + 1
          val height = stream.readU24LE() + 1
          stream.skipFully(paddedSize - 10)

          if (flags and (ANIMATION_FLAG or ALPHA_FLAG) != 0) {
            return Result.Known(width, height, width.toLong() * height * FULL_FRAME_BYTES_PER_PIXEL)
          }
          canvas = width to height
        }
        else -> {
          stream.skipFully(paddedSize)
        }
      }
    }
  }

  private fun ceilDiv(a: Long, b: Long): Long = (a + b - 1) / b

  private fun InputStream.nextJpegMarker(): Int {
    while (true) {
      var c = readU8()
      while (c != 0xFF) {
        c = readU8()
      }
      do {
        c = readU8()
      } while (c == 0xFF)
      if (c != 0) {
        return c
      }
    }
  }

  private fun InputStream.readJpegFrame(marker: Int): JpegFrame? {
    val length = readU16()
    readU8()
    val height = readU16()
    val width = readU16()
    val componentCount = readU8()

    if (width == 0 || height == 0 || componentCount == 0 || length != 8 + componentCount * 3) {
      return null
    }

    val components = (0 until componentCount).map {
      readU8()
      val sampling = readU8()
      readU8()
      JpegComponent(h = sampling shr 4, v = sampling and 0x0F)
    }

    if (components.any { it.h !in 1..4 || it.v !in 1..4 }) {
      return null
    }

    return JpegFrame(
      width = width,
      height = height,
      progressive = marker == 0xC2 || marker == 0xC6 || marker == 0xCA || marker == 0xCE,
      hierarchical = marker in 0xC5..0xC7 || marker in 0xCD..0xCF,
      components = components
    )
  }

  private fun Long.roundUpTo(multiple: Int): Long = ceilDiv(this, multiple.toLong()) * multiple

  private fun InputStream.readUpTo(buffer: ByteArray): Int {
    var total = 0
    while (total < buffer.size) {
      val read = read(buffer, total, buffer.size - total)
      if (read == -1) {
        break
      }
      total += read
    }
    return total
  }

  private fun InputStream.readU8(): Int {
    val value = read()
    if (value == -1) {
      throw EOFException()
    }
    return value
  }

  private fun InputStream.readU16(): Int = (readU8() shl 8) or readU8()

  private fun InputStream.readU16LE(): Int = readU8() or (readU8() shl 8)

  private fun InputStream.readU24LE(): Int = readU8() or (readU8() shl 8) or (readU8() shl 16)

  private fun InputStream.readU32(): Long = (readU16().toLong() shl 16) or readU16().toLong()

  private fun InputStream.readU32LE(): Long = readU16LE().toLong() or (readU16LE().toLong() shl 16)

  private fun InputStream.readAscii(length: Int): String = String(ByteArray(length) { readU8().toByte() }, Charsets.US_ASCII)

  private fun InputStream.skipFully(count: Long) {
    var remaining = count
    while (remaining > 0) {
      val skipped = skip(remaining)
      if (skipped > 0) {
        remaining -= skipped
      } else {
        readU8()
        remaining--
      }
    }
  }

  private enum class Format {
    JPEG,
    PNG,
    GIF,
    WEBP
  }

  private class JpegComponent(val h: Int, val v: Int)

  private class JpegFrame(val width: Int, val height: Int, val progressive: Boolean, val hierarchical: Boolean, val components: List<JpegComponent>) {
    fun coefficientBytes(): Long {
      val maxH = components.maxOf { it.h }
      val maxV = components.maxOf { it.v }

      return components.sumOf { component ->
        val widthInBlocks = ceilDiv(width.toLong() * component.h, 8L * maxH).roundUpTo(component.h)
        val heightInBlocks = ceilDiv(height.toLong() * component.v, 8L * maxV).roundUpTo(component.v)
        widthInBlocks * heightInBlocks * 64 * 2
      }
    }
  }
}
