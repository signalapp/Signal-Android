/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.util.bitmaps

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test
import org.signal.core.util.bitmaps.ImageDecodeCost.Result
import java.io.ByteArrayInputStream

class ImageDecodeCostTest {

  @Test
  fun `baseline interleaved jpeg streams`() {
    val data = jpeg(sof = 0xC0, width = 16_320, height = 12_240, sampling = YUV_420, componentsInScan = 3)

    assertThat(estimate(data)).isEqualTo(Result.Known(16_320, 12_240, 0))
  }

  @Test
  fun `progressive 444 jpeg needs every coefficient`() {
    val data = jpeg(sof = 0xC2, width = 35_500, height = 35_500, sampling = YUV_444, componentsInScan = 1)

    assertThat(estimate(data)).isEqualTo(Result.Known(35_500, 35_500, 4_438L * 4_438L * 128 * 3))
  }

  @Test
  fun `progressive 420 jpeg needs fewer chroma coefficients`() {
    val data = jpeg(sof = 0xC2, width = 4_000, height = 4_000, sampling = YUV_420, componentsInScan = 1)

    assertThat(estimate(data)).isEqualTo(Result.Known(4_000, 4_000, (500L * 500L + 2 * 250L * 250L) * 128))
  }

  @Test
  fun `baseline jpeg whose first scan skips a component needs every coefficient`() {
    val data = jpeg(sof = 0xC0, width = 800, height = 800, sampling = YUV_444, componentsInScan = 1)

    assertThat(estimate(data)).isEqualTo(Result.Known(800, 800, 100L * 100L * 128 * 3))
  }

  @Test
  fun `grayscale baseline jpeg streams`() {
    val data = jpeg(sof = 0xC0, width = 800, height = 800, sampling = listOf(0x11), componentsInScan = 1)

    assertThat(estimate(data)).isEqualTo(Result.Known(800, 800, 0))
  }

  @Test
  fun `jpeg parsing skips junk between markers like libjpeg does`() {
    val data = jpeg(sof = 0xC2, width = 800, height = 800, sampling = YUV_444, componentsInScan = 3, junkBeforeSof = true)

    assertThat(estimate(data)).isEqualTo(Result.Known(800, 800, 100L * 100L * 128 * 3))
  }

  @Test
  fun `jpeg with two frame headers is malformed`() {
    val sof = sofSegment(0xC0, 800, 800, YUV_444)
    val data = bytes(0xFF, 0xD8) + sof + sof + sosSegment(3)

    assertThat(estimate(data)).isEqualTo(Result.Malformed(8))
  }

  @Test
  fun `truncated jpeg is malformed`() {
    assertThat(estimate(bytes(0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10))).isEqualTo(Result.Malformed(8))
  }

  @Test
  fun `non-interlaced png streams`() {
    assertThat(estimate(png(width = 20_000, height = 10_000, bitDepth = 8, interlaced = false))).isEqualTo(Result.Known(20_000, 10_000, 0))
  }

  @Test
  fun `interlaced png buffers every row`() {
    assertThat(estimate(png(width = 2_000, height = 1_000, bitDepth = 8, interlaced = true))).isEqualTo(Result.Known(2_000, 1_000, 2_000L * 1_000 * 4))
    assertThat(estimate(png(width = 2_000, height = 1_000, bitDepth = 16, interlaced = true))).isEqualTo(Result.Known(2_000, 1_000, 2_000L * 1_000 * 8))
  }

  @Test
  fun `gif keeps a full frame`() {
    val data = "GIF89a".toByteArray() + le16(3_000) + le16(2_000) + bytes(0, 0, 0)

    assertThat(estimate(data)).isEqualTo(Result.Known(3_000, 2_000, 3_000L * 2_000 * 4))
  }

  @Test
  fun `lossy webp streams`() {
    val vp8 = bytes(0, 0, 0, 0x9D, 0x01, 0x2A) + le16(16_000) + le16(12_000)

    assertThat(estimate(webp(chunk("VP8 ", vp8)))).isEqualTo(Result.Known(16_000, 12_000, 0))
  }

  @Test
  fun `lossless webp decodes the full image`() {
    val bits = (4_000 - 1) or ((3_000 - 1) shl 14)
    val vp8l = bytes(0x2F) + le16(bits and 0xFFFF) + le16(bits ushr 16)

    assertThat(estimate(webp(chunk("VP8L", vp8l)))).isEqualTo(Result.Known(4_000, 3_000, 4_000L * 3_000 * 4))
  }

  @Test
  fun `extended webp with alpha decodes the full image`() {
    val vp8x = bytes(0x10, 0, 0, 0) + le24(4_000 - 1) + le24(3_000 - 1)

    assertThat(estimate(webp(chunk("VP8X", vp8x)))).isEqualTo(Result.Known(4_000, 3_000, 4_000L * 3_000 * 4))
  }

  @Test
  fun `extended lossy webp without alpha streams at the canvas size`() {
    val vp8x = bytes(0, 0, 0, 0) + le24(4_000 - 1) + le24(3_000 - 1)
    val vp8 = bytes(0, 0, 0, 0x9D, 0x01, 0x2A) + le16(4_000) + le16(3_000)

    assertThat(estimate(webp(chunk("VP8X", vp8x) + chunk("ICCP", ByteArray(5)) + chunk("VP8 ", vp8)))).isEqualTo(Result.Known(4_000, 3_000, 0))
  }

  @Test
  fun `other formats are unrecognized`() {
    assertThat(estimate(ByteArray(64) { it.toByte() })).isEqualTo(Result.Unrecognized)
    assertThat(estimate(ByteArray(0))).isEqualTo(Result.Unrecognized)
  }

  private fun estimate(data: ByteArray): Result = ImageDecodeCost.estimate(ByteArrayInputStream(data))

  private fun jpeg(
    sof: Int,
    width: Int,
    height: Int,
    sampling: List<Int>,
    componentsInScan: Int,
    junkBeforeSof: Boolean = false
  ): ByteArray {
    val app0 = bytes(0xFF, 0xE0) + be16(16) + "JFIF".toByteArray() + ByteArray(10)
    val junk = if (junkBeforeSof) bytes(0x12, 0x34, 0xFF, 0x00, 0x56) else ByteArray(0)
    return bytes(0xFF, 0xD8) + app0 + junk + sofSegment(sof, width, height, sampling) + sosSegment(componentsInScan)
  }

  private fun sofSegment(marker: Int, width: Int, height: Int, sampling: List<Int>): ByteArray {
    val components = sampling.mapIndexed { i, hv -> bytes(i + 1, hv, 0) }.reduce { a, b -> a + b }
    return bytes(0xFF, marker) + be16(8 + sampling.size * 3) + bytes(8) + be16(height) + be16(width) + bytes(sampling.size) + components
  }

  private fun sosSegment(componentsInScan: Int): ByteArray {
    return bytes(0xFF, 0xDA) + be16(6 + componentsInScan * 2) + bytes(componentsInScan)
  }

  private fun png(width: Int, height: Int, bitDepth: Int, interlaced: Boolean): ByteArray {
    val signature = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    return signature + be32(13) + "IHDR".toByteArray() + be32(width) + be32(height) + bytes(bitDepth, 6, 0, 0, if (interlaced) 1 else 0) + ByteArray(4)
  }

  private fun webp(chunks: ByteArray): ByteArray {
    return "RIFF".toByteArray() + le32(4 + chunks.size) + "WEBP".toByteArray() + chunks
  }

  private fun chunk(fourCc: String, data: ByteArray): ByteArray {
    val padding = if (data.size % 2 == 1) ByteArray(1) else ByteArray(0)
    return fourCc.toByteArray() + le32(data.size) + data + padding
  }

  private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

  private fun be16(value: Int): ByteArray = bytes(value shr 8, value)

  private fun be32(value: Int): ByteArray = bytes(value shr 24, value shr 16, value shr 8, value)

  private fun le16(value: Int): ByteArray = bytes(value, value shr 8)

  private fun le24(value: Int): ByteArray = bytes(value, value shr 8, value shr 16)

  private fun le32(value: Int): ByteArray = bytes(value, value shr 8, value shr 16, value shr 24)

  companion object {
    private val YUV_444 = listOf(0x11, 0x11, 0x11)
    private val YUV_420 = listOf(0x22, 0x11, 0x11)
  }
}
