/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.camera

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test

class UnturnedTapTest {

  private val size = IntSize(100, 200)

  @Test
  fun `tap is left alone when the content has not turned`() {
    assertThat(unturnedTap(Offset(10f, 20f), size, turnDegrees = 0)).isEqualTo(Offset(10f, 20f))
  }

  @Test
  fun `centre stays put whichever way the content turned`() {
    listOf(90, 180, 270).forEach { degrees ->
      assertThat(unturnedTap(Offset(50f, 100f), size, turnDegrees = degrees)).isEqualTo(Offset(50f, 100f))
    }
  }

  @Test
  fun `tap follows the content back through a quarter turn`() {
    assertThat(unturnedTap(Offset(100f, 100f), size, turnDegrees = 90)).isEqualTo(Offset(50f, 200f))
    assertThat(unturnedTap(Offset(100f, 100f), size, turnDegrees = 270)).isEqualTo(Offset(50f, 0f))
  }

  @Test
  fun `tap is mirrored through the centre by a half turn`() {
    assertThat(unturnedTap(Offset(10f, 20f), size, turnDegrees = 180)).isEqualTo(Offset(90f, 180f))
  }
}
