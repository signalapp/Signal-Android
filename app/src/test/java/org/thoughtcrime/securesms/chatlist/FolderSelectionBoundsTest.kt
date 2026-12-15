/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import androidx.compose.ui.geometry.Rect
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isLessThan
import org.junit.Test

class FolderSelectionBoundsTest {

  private val left = Rect(left = 0f, top = 10f, right = 100f, bottom = 46f)
  private val right = Rect(left = 300f, top = 10f, right = 380f, bottom = 46f)

  @Test
  fun `the pill starts on the chip it is leaving and ends on the one it is going to`() {
    assertThat(folderSelectionBounds(left, right, 0f)).isEqualTo(left)
    assertThat(folderSelectionBounds(left, right, 1f)).isEqualTo(right)
  }

  @Test
  fun `moving right, the right edge sets off before the left edge does`() {
    val early = folderSelectionBounds(left, right, 0.2f)

    assertThat(early.left).isEqualTo(left.left)
    assertThat(early.right).isGreaterThan(left.right)
  }

  @Test
  fun `moving left, the left edge sets off before the right edge does`() {
    val early = folderSelectionBounds(right, left, 0.2f)

    assertThat(early.right).isEqualTo(right.right)
    assertThat(early.left).isLessThan(right.left)
  }

  @Test
  fun `the leading edge arrives before the trailing edge does`() {
    val late = folderSelectionBounds(left, right, 0.8f)

    assertThat(late.right).isEqualTo(right.right)
    assertThat(late.left).isLessThan(right.left)
  }
}
