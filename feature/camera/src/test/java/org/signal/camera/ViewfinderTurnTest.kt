/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.camera

import android.view.Surface
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test

class ViewfinderTurnTest {

  @Test
  fun `camera buffers need no turn when the view reports the bound rotation`() {
    val degrees = viewfinderTurnDegrees(viewRotation = Surface.ROTATION_90, boundRotation = Surface.ROTATION_90, hasCameraTransform = true)

    assertThat(degrees).isEqualTo(0)
  }

  @Test
  fun `camera buffers turn by how far the view is from the bound rotation`() {
    val degrees = viewfinderTurnDegrees(viewRotation = Surface.ROTATION_90, boundRotation = Surface.ROTATION_0, hasCameraTransform = true)

    assertThat(degrees).isEqualTo(90)
  }

  @Test
  fun `buffers already rotated for the bound rotation turn by the whole view rotation`() {
    val degrees = viewfinderTurnDegrees(viewRotation = Surface.ROTATION_270, boundRotation = Surface.ROTATION_270, hasCameraTransform = false)

    assertThat(degrees).isEqualTo(270)
  }

  @Test
  fun `buffers already rotated need no turn while the view reports its natural rotation`() {
    val degrees = viewfinderTurnDegrees(viewRotation = Surface.ROTATION_0, boundRotation = Surface.ROTATION_90, hasCameraTransform = false)

    assertThat(degrees).isEqualTo(0)
  }
}
