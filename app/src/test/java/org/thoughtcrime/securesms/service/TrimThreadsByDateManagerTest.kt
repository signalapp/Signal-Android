/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.service

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test
import org.thoughtcrime.securesms.service.TrimThreadsByDateManager.MIN_TRIM_INTERVAL
import org.thoughtcrime.securesms.service.TrimThreadsByDateManager.applyMinimumInterval

class TrimThreadsByDateManagerTest {

  companion object {
    private const val NOW = 1_000_000_000_000L
  }

  @Test
  fun `does not delay the first trim`() {
    assertThat(applyMinimumInterval(0, NOW, 0, false)).isEqualTo(0L)
    assertThat(applyMinimumInterval(0, NOW, 0, true)).isEqualTo(0L)
  }

  @Test
  fun `delays an immediate trim until the minimum interval has passed`() {
    val lastTrimTime = NOW - 10_000

    assertThat(applyMinimumInterval(0, NOW, lastTrimTime, true)).isEqualTo(MIN_TRIM_INTERVAL - 10_000)
  }

  @Test
  fun `does not delay a trim once the minimum interval has passed`() {
    val lastTrimTime = NOW - MIN_TRIM_INTERVAL - 1

    assertThat(applyMinimumInterval(0, NOW, lastTrimTime, true)).isEqualTo(0L)
  }

  @Test
  fun `keeps a scheduled delay that is longer than the minimum interval`() {
    val delay = MIN_TRIM_INTERVAL * 5

    assertThat(applyMinimumInterval(delay, NOW, NOW, true)).isEqualTo(delay)
  }

  @Test
  fun `extends a scheduled delay that is shorter than the minimum interval`() {
    assertThat(applyMinimumInterval(1_000, NOW, NOW, true)).isEqualTo(MIN_TRIM_INTERVAL)
  }

  @Test
  fun `does not delay a trim when the keep duration changed`() {
    assertThat(applyMinimumInterval(0, NOW, NOW, false)).isEqualTo(0L)
  }

  @Test
  fun `does not delay a trim when the last trim time is in the future`() {
    val lastTrimTime = NOW + MIN_TRIM_INTERVAL * 24

    assertThat(applyMinimumInterval(0, NOW, lastTrimTime, true)).isEqualTo(0L)
    assertThat(applyMinimumInterval(1_000, NOW, NOW + 1, true)).isEqualTo(1_000L)
  }
}
