/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.camera

import android.view.OrientationEventListener
import android.view.Surface
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test

class WindowRotationTest {

  @Test
  fun `follows the committed rotation when it agrees with the window`() {
    val rotation = resolve(committedRotation = Surface.ROTATION_90, heldRotation = Surface.ROTATION_0, isWindowLandscape = true)

    assertThat(rotation).isEqualTo(Surface.ROTATION_90)
  }

  @Test
  fun `follows a half turn that leaves the window orientation alone`() {
    val rotation = resolve(committedRotation = Surface.ROTATION_270, heldRotation = Surface.ROTATION_90, isWindowLandscape = true)

    assertThat(rotation).isEqualTo(Surface.ROTATION_270)
  }

  @Test
  fun `holds when the reading settles before the window turns`() {
    val rotation = resolve(committedRotation = Surface.ROTATION_90, heldRotation = Surface.ROTATION_0, isWindowLandscape = false)

    assertThat(rotation).isEqualTo(Surface.ROTATION_0)
  }

  @Test
  fun `takes the quarter turn nearest the sensor when the window turns first`() {
    val towardsRotation270 = resolve(committedRotation = Surface.ROTATION_0, heldRotation = Surface.ROTATION_0, rawDegrees = 50, isWindowLandscape = true)
    val towardsRotation90 = resolve(committedRotation = Surface.ROTATION_0, heldRotation = Surface.ROTATION_0, rawDegrees = 310, isWindowLandscape = true)

    assertThat(towardsRotation270).isEqualTo(Surface.ROTATION_270)
    assertThat(towardsRotation90).isEqualTo(Surface.ROTATION_90)
  }

  @Test
  fun `falls back to the committed rotation when the window turns first and the sensor has no reading`() {
    val rotation = resolve(
      committedRotation = Surface.ROTATION_0,
      heldRotation = Surface.ROTATION_0,
      rawDegrees = OrientationEventListener.ORIENTATION_UNKNOWN,
      isWindowLandscape = true
    )

    assertThat(rotation).isEqualTo(Surface.ROTATION_0)
  }

  @Test
  fun `naturally landscape display is landscape at its natural rotation`() {
    val settled = resolve(committedRotation = Surface.ROTATION_0, heldRotation = Surface.ROTATION_90, isWindowLandscape = true, isNaturallyLandscape = true)
    val windowTurnedFirst = resolve(
      committedRotation = Surface.ROTATION_0,
      heldRotation = Surface.ROTATION_0,
      rawDegrees = 80,
      isWindowLandscape = false,
      isNaturallyLandscape = true
    )

    assertThat(settled).isEqualTo(Surface.ROTATION_0)
    assertThat(windowTurnedFirst).isEqualTo(Surface.ROTATION_270)
  }

  @Test
  fun `follows the display rotation in multi-window whatever shape the window is`() {
    val rotation = resolve(
      committedRotation = Surface.ROTATION_0,
      heldRotation = Surface.ROTATION_0,
      rawDegrees = 80,
      isWindowLandscape = false,
      multiWindowDisplayRotation = Surface.ROTATION_90
    )

    assertThat(rotation).isEqualTo(Surface.ROTATION_90)
  }

  @Test
  fun `small multi-window screen is turned back by the display rotation`() {
    assertThat(screenRotationDegrees(Surface.ROTATION_90, isSmallScreen = true, isInMultiWindow = true)).isEqualTo(270)
    assertThat(screenRotationDegrees(Surface.ROTATION_270, isSmallScreen = true, isInMultiWindow = true)).isEqualTo(90)
    assertThat(screenRotationDegrees(Surface.ROTATION_0, isSmallScreen = true, isInMultiWindow = true)).isEqualTo(0)
  }

  @Test
  fun `screen is only turned when it is both small and in multi-window`() {
    assertThat(screenRotationDegrees(Surface.ROTATION_90, isSmallScreen = false, isInMultiWindow = true)).isEqualTo(0)
    assertThat(screenRotationDegrees(Surface.ROTATION_90, isSmallScreen = true, isInMultiWindow = false)).isEqualTo(0)
  }

  private fun resolve(
    committedRotation: Int,
    heldRotation: Int,
    rawDegrees: Int = 0,
    isWindowLandscape: Boolean,
    isNaturallyLandscape: Boolean = false,
    multiWindowDisplayRotation: Int? = null
  ): Int {
    return resolveWindowRotation(
      committedRotation = committedRotation,
      heldRotation = heldRotation,
      rawDegrees = rawDegrees,
      isWindowLandscape = isWindowLandscape,
      isNaturallyLandscape = isNaturallyLandscape,
      multiWindowDisplayRotation = multiWindowDisplayRotation
    )
  }
}
