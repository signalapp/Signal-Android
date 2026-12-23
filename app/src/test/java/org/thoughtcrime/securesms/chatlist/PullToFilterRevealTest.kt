/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test

class PullToFilterRevealTest {

  private val reveal = PullToFilterReveal(maxPx = 130f)

  @Test
  fun `pulling down shows more of the latch and uses up the drag`() {
    assertThat(reveal.expandBy(40f)).isEqualTo(40f)
    assertThat(reveal.revealPx).isEqualTo(40f)
    assertThat(reveal.progress).isEqualTo(40f / 130f)
  }

  @Test
  fun `the latch stops at its full height and leaves the rest of the drag`() {
    reveal.expandBy(100f)

    assertThat(reveal.expandBy(50f)).isEqualTo(30f)
    assertThat(reveal.revealPx).isEqualTo(130f)
    assertThat(reveal.expandBy(10f)).isEqualTo(0f)
  }

  @Test
  fun `dragging up hides the latch before the list scrolls`() {
    reveal.expandBy(60f)

    assertThat(reveal.collapseBy(-25f)).isEqualTo(-25f)
    assertThat(reveal.revealPx).isEqualTo(35f)
    assertThat(reveal.collapseBy(-50f)).isEqualTo(-35f)
    assertThat(reveal.revealPx).isEqualTo(0f)
    assertThat(reveal.collapseBy(-10f)).isEqualTo(0f)
  }

  @Test
  fun `while the filter is on the latch only hides down to its chip`() {
    reveal.restPx = 52f
    reveal.revealPx = 52f

    assertThat(reveal.collapseBy(-30f)).isEqualTo(0f)

    reveal.expandBy(40f)
    assertThat(reveal.collapseBy(-100f)).isEqualTo(-40f)
    assertThat(reveal.revealPx).isEqualTo(52f)
  }

  @Test
  fun `a drag the wrong way for either does nothing`() {
    reveal.expandBy(60f)

    assertThat(reveal.expandBy(-10f)).isEqualTo(0f)
    assertThat(reveal.collapseBy(10f)).isEqualTo(0f)
    assertThat(reveal.revealPx).isEqualTo(60f)
  }
}
