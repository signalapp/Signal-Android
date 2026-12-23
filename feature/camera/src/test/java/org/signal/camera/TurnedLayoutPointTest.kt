/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.camera

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test
import org.signal.core.ui.compose.turnedLayoutPoint

class TurnedLayoutPointTest {

  private val container = Size(200f, 100f)

  @Test
  fun `point is left alone when the content has not turned`() {
    assertThat(turnedLayoutPoint(Offset(30f, 40f), container, degrees = 0)).isEqualTo(Offset(30f, 40f))
  }

  @Test
  fun `quarter turn carries the content's top left to the container's top right`() {
    assertThat(turnedLayoutPoint(Offset(0f, 0f), container, degrees = 90)).isEqualTo(Offset(200f, 0f))
    assertThat(turnedLayoutPoint(Offset(100f, 0f), container, degrees = 90)).isEqualTo(Offset(200f, 100f))
  }

  @Test
  fun `stretched quarter turn scales the content back over the container`() {
    assertThat(turnedLayoutPoint(Offset(0f, 0f), container, degrees = 270, isStretched = true)).isEqualTo(Offset(0f, 100f))
    assertThat(turnedLayoutPoint(Offset(200f, 0f), container, degrees = 270, isStretched = true)).isEqualTo(Offset(0f, 0f))
  }

  @Test
  fun `centre stays put however the content is turned`() {
    assertThat(turnedLayoutPoint(Offset(50f, 100f), container, degrees = 90)).isEqualTo(Offset(100f, 50f))
    assertThat(turnedLayoutPoint(Offset(100f, 50f), container, degrees = 270, isStretched = true)).isEqualTo(Offset(100f, 50f))
  }
}
