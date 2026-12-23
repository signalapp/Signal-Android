/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.emoji.parsing

import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.signal.emoji.EmojiPage

class EmojiParserTest {

  private val parser = EmojiParser(
    EmojiTree().apply {
      listOf(TRADE_MARK_EMOJI, GRINNING, EARTH_GLOBE, THUMBS_UP).forEach { add(it, EmojiDrawInfo(mockk<EmojiPage>(), 0, it, null, null)) }
    }
  )

  @Test
  fun `Given an emoji without a variation selector, when I findCandidates, then I expect a candidate`() {
    val result = parser.findCandidates(TRADE_MARK)

    assertEquals(1, result.size())
    assertEquals(0, result.list[0].startIndex)
    assertEquals(1, result.list[0].endIndex)
    assertTrue(result.allEmojis)
  }

  @Test
  fun `Given an emoji with the emoji presentation selector, when I findCandidates, then I expect a candidate`() {
    val result = parser.findCandidates(TRADE_MARK_EMOJI)

    assertEquals(1, result.size())
    assertEquals(0, result.list[0].startIndex)
    assertEquals(2, result.list[0].endIndex)
    assertTrue(result.allEmojis)
  }

  @Test
  fun `Given an emoji with the text presentation selector, when I findCandidates, then I expect no candidates`() {
    val result = parser.findCandidates(TRADE_MARK_TEXT)

    assertEquals(0, result.size())
    assertFalse(result.allEmojis)
  }

  @Test
  fun `Given a supplementary plane emoji with the text presentation selector, when I findCandidates, then I expect no candidates`() {
    val result = parser.findCandidates(EARTH_GLOBE + VS15)

    assertEquals(0, result.size())
    assertFalse(result.allEmojis)
  }

  @Test
  fun `Given an emoji without a defined variation sequence followed by the text presentation selector, when I findCandidates, then I still expect a candidate`() {
    val result = parser.findCandidates(GRINNING + VS15)

    assertEquals(1, result.size())
    assertEquals(0, result.list[0].startIndex)
    assertEquals(2, result.list[0].endIndex)
  }

  @Test
  fun `Given a text presentation sequence surrounded by emoji, when I findCandidates, then I only expect the surrounding emoji`() {
    val result = parser.findCandidates(GRINNING + TRADE_MARK_TEXT + GRINNING)

    assertEquals(2, result.size())
    assertEquals(0, result.list[0].startIndex)
    assertEquals(2, result.list[0].endIndex)
    assertEquals(4, result.list[1].startIndex)
    assertEquals(6, result.list[1].endIndex)
    assertFalse(result.allEmojis)
  }

  @Test
  fun `Given a skin tone emoji followed by the text presentation selector, when I findCandidates, then I still expect a candidate`() {
    val result = parser.findCandidates(THUMBS_UP + SKIN_TONE + VS15)

    assertEquals(1, result.size())
    assertEquals(0, result.list[0].startIndex)
    assertEquals(4, result.list[0].endIndex)
  }

  companion object {
    private const val VS15 = "\uFE0E"
    private const val VS16 = "\uFE0F"
    private const val TRADE_MARK = "\u2122"
    private const val TRADE_MARK_TEXT = TRADE_MARK + VS15
    private const val TRADE_MARK_EMOJI = TRADE_MARK + VS16
    private const val GRINNING = "\uD83D\uDE00"
    private const val EARTH_GLOBE = "\uD83C\uDF0D"
    private const val THUMBS_UP = "\uD83D\uDC4D"
    private const val SKIN_TONE = "\uD83C\uDFFB"
  }
}
