/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.notifications

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.thoughtcrime.securesms.components.settings.app.notifications.NotificationsSettingsRepository.TroubleshootReason
import org.thoughtcrime.securesms.notifications.DeviceSpecificNotificationConfig.ShowCondition
import org.thoughtcrime.securesms.notifications.SlowNotificationHeuristics

class NotificationsSettingsRepositoryTroubleshootTest {

  @Before
  fun setUp() {
    mockkObject(SlowNotificationHeuristics)
    mockkStatic(SlowNotificationHeuristics::class)
    every { SlowNotificationHeuristics.isDataSaverDelayingNotifications() } returns false
    every { SlowNotificationHeuristics.isBatteryOptimizationsOn() } returns false
    every { SlowNotificationHeuristics.isHavingDelayedNotifications() } returns false
    every { SlowNotificationHeuristics.getDeviceSpecificShowCondition() } returns ShowCondition.NONE
  }

  @After
  fun tearDown() {
    unmockkStatic(SlowNotificationHeuristics::class)
    unmockkObject(SlowNotificationHeuristics)
  }

  @Test
  fun `no reason when nothing is delaying notifications`() = runTest {
    assertThat(NotificationsSettingsRepository.getTroubleshootReason()).isNull()
  }

  @Test
  fun `data saver is preferred over every other reason`() = runTest {
    every { SlowNotificationHeuristics.isDataSaverDelayingNotifications() } returns true
    every { SlowNotificationHeuristics.isBatteryOptimizationsOn() } returns true
    every { SlowNotificationHeuristics.isHavingDelayedNotifications() } returns true
    every { SlowNotificationHeuristics.getDeviceSpecificShowCondition() } returns ShowCondition.ALWAYS

    assertThat(NotificationsSettingsRepository.getTroubleshootReason()).isEqualTo(TroubleshootReason.DATA_SAVER)
  }

  @Test
  fun `battery optimization is preferred over the device specific condition`() = runTest {
    every { SlowNotificationHeuristics.isBatteryOptimizationsOn() } returns true
    every { SlowNotificationHeuristics.isHavingDelayedNotifications() } returns true
    every { SlowNotificationHeuristics.getDeviceSpecificShowCondition() } returns ShowCondition.ALWAYS

    assertThat(NotificationsSettingsRepository.getTroubleshootReason()).isEqualTo(TroubleshootReason.BATTERY_OPTIMIZATION)
  }

  @Test
  fun `battery optimization alone is not a reason without delayed notifications`() = runTest {
    every { SlowNotificationHeuristics.isBatteryOptimizationsOn() } returns true

    assertThat(NotificationsSettingsRepository.getTroubleshootReason()).isNull()
  }

  @Test
  fun `device specific condition is a reason when it always shows`() = runTest {
    every { SlowNotificationHeuristics.getDeviceSpecificShowCondition() } returns ShowCondition.ALWAYS

    assertThat(NotificationsSettingsRepository.getTroubleshootReason()).isEqualTo(TroubleshootReason.DEVICE_SPECIFIC)
  }
}
