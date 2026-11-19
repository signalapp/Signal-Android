/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.keyvalue

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.thoughtcrime.securesms.keyvalue.SettingsValues.ForceWebsocketMode

@RunWith(Parameterized::class)
class ForceWebsocketModeTest(
  private val mode: ForceWebsocketMode,
  private val fcmEnabled: Boolean,
  private val expected: Boolean
) {

  @Test
  fun `shouldStayConnected matches the expected value`() {
    assertThat(mode.shouldStayConnected(fcmEnabled)).isEqualTo(expected)
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}, fcmEnabled={1} -> {2}")
    fun data(): List<Array<Any>> = listOf(
      arrayOf(ForceWebsocketMode.DISABLED_AUTOMATICALLY, true, false),
      arrayOf(ForceWebsocketMode.DISABLED_AUTOMATICALLY, false, true),
      arrayOf(ForceWebsocketMode.ENABLED_AUTOMATICALLY, true, true),
      arrayOf(ForceWebsocketMode.ENABLED_AUTOMATICALLY, false, true),
      arrayOf(ForceWebsocketMode.ENABLED_BY_USER, true, true),
      arrayOf(ForceWebsocketMode.ENABLED_BY_USER, false, true),
      arrayOf(ForceWebsocketMode.DISABLED_BY_USER, true, false),
      arrayOf(ForceWebsocketMode.DISABLED_BY_USER, false, false)
    )
  }
}
