/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.notifications

import android.app.Application
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.util.DeviceProperties
import org.signal.core.util.DeviceProperties.DataSaverState
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.database.LocalMetricsDatabase
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule
import org.thoughtcrime.securesms.testutil.MockSignalStoreRule
import org.thoughtcrime.securesms.util.LocaleRemoteConfig
import org.thoughtcrime.securesms.util.SignalLocalMetrics
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class SlowNotificationHeuristicsDataSaverTest {

  companion object {
    private const val REMOTE_CONFIG_JSON = """{"minimumEventAgeMs":259200000,"minimumServiceEventCount":10,"serviceStartFailurePercentage":0.5,"weeklyFailedQueueDrains":5,"minimumMessageLatencyEvents":50,"messageLatencyPercentiles":{"90":7200000}}"""
    private const val REMOTE_CONFIG_WITH_DATA_SAVER_JSON = """{"minimumEventAgeMs":259200000,"minimumServiceEventCount":10,"serviceStartFailurePercentage":0.5,"weeklyFailedQueueDrains":5,"minimumMessageLatencyEvents":50,"messageLatencyPercentiles":{"90":7200000},"dataSaverMinimumMessageLatencyEvents":5,"dataSaverMessageLatencyPercentiles":{"50":1000}}"""
  }

  @get:Rule
  val appDependencies = MockAppDependenciesRule()

  @get:Rule
  val signalStore = MockSignalStoreRule()

  private val metricsDb: LocalMetricsDatabase = mockk()
  private val notificationChannels: NotificationChannels = mockk()

  @Before
  fun setUp() {
    mockkStatic(DeviceProperties::class)
    every { DeviceProperties.getDataSaverState(any()) } returns DataSaverState.DISABLED

    mockkStatic(LocaleRemoteConfig::class)
    every { LocaleRemoteConfig.isBatterySaverPromptEnabled() } returns true
    every { LocaleRemoteConfig.isDelayedNotificationPromptEnabled() } returns false

    mockkObject(RemoteConfig)
    every { RemoteConfig.delayedNotificationsPromptConfig } returns ""

    mockkObject(LocalMetricsDatabase.Companion)
    every { LocalMetricsDatabase.getInstance(any()) } returns metricsDb
    givenLatency(count = 25, oldestAge = 2.days.inWholeMilliseconds, p90 = 5.minutes.inWholeMilliseconds)

    mockkStatic(NotificationChannels::class)
    every { NotificationChannels.getInstance() } returns notificationChannels
    every { notificationChannels.areNotificationsEnabled() } returns true

    every { signalStore.account.isLinkedDevice } returns false
    every { signalStore.settings.isMessageNotificationsEnabled } returns true
    every { signalStore.uiHints.hasDismissedDataSaverPrompt } returns false
    every { signalStore.uiHints.lastDataSaverPrompt } returns 0L
  }

  @After
  fun tearDown() {
    unmockkStatic(NotificationChannels::class)
    unmockkObject(LocalMetricsDatabase.Companion)
    unmockkObject(RemoteConfig)
    unmockkStatic(LocaleRemoteConfig::class)
    unmockkStatic(DeviceProperties::class)
  }

  @Test
  fun `data saver restricts background when enabled and signal is not exempt`() {
    every { DeviceProperties.getDataSaverState(any()) } returns DataSaverState.ENABLED

    assertThat(SlowNotificationHeuristics.isDataSaverRestrictingBackground()).isTrue()
  }

  @Test
  fun `data saver does not restrict background when signal has unrestricted data`() {
    every { DeviceProperties.getDataSaverState(any()) } returns DataSaverState.ENABLED_BUT_EXEMPTED

    assertThat(SlowNotificationHeuristics.isDataSaverRestrictingBackground()).isFalse()
  }

  @Test
  fun `data saver does not restrict background when disabled`() {
    assertThat(SlowNotificationHeuristics.isDataSaverRestrictingBackground()).isFalse()
  }

  @Test
  fun `battery optimization prompt is skipped while data saver restricts background`() {
    every { DeviceProperties.getDataSaverState(any()) } returns DataSaverState.ENABLED

    assertThat(SlowNotificationHeuristics.isBatteryOptimizationsOn()).isFalse()
  }

  @Test
  fun `prompts for data saver when enabled remotely and never shown`() {
    assertThat(SlowNotificationHeuristics.shouldPromptDataSaver()).isTrue()
  }

  @Test
  fun `does not prompt for data saver when both remote configs are off`() {
    every { LocaleRemoteConfig.isBatterySaverPromptEnabled() } returns false

    assertThat(SlowNotificationHeuristics.shouldPromptDataSaver()).isFalse()
  }

  @Test
  fun `does not prompt for data saver after the user dismissed it`() {
    every { signalStore.uiHints.hasDismissedDataSaverPrompt } returns true

    assertThat(SlowNotificationHeuristics.shouldPromptDataSaver()).isFalse()
  }

  @Test
  fun `does not prompt for data saver within a week of the last prompt`() {
    every { signalStore.uiHints.lastDataSaverPrompt } returns System.currentTimeMillis() - 6.days.inWholeMilliseconds

    assertThat(SlowNotificationHeuristics.shouldPromptDataSaver()).isFalse()
  }

  @Test
  fun `prompts for data saver again once a week has passed`() {
    every { signalStore.uiHints.lastDataSaverPrompt } returns System.currentTimeMillis() - 8.days.inWholeMilliseconds

    assertThat(SlowNotificationHeuristics.shouldPromptDataSaver()).isTrue()
  }

  @Test
  fun `data saver is delaying notifications when restricted with high latency`() {
    every { DeviceProperties.getDataSaverState(any()) } returns DataSaverState.ENABLED

    assertThat(SlowNotificationHeuristics.isDataSaverDelayingNotifications()).isTrue()
  }

  @Test
  fun `data saver is not delaying notifications when signal is exempt`() {
    every { DeviceProperties.getDataSaverState(any()) } returns DataSaverState.ENABLED_BUT_EXEMPTED

    assertThat(SlowNotificationHeuristics.isDataSaverDelayingNotifications()).isFalse()
  }

  @Test
  fun `data saver is not delaying notifications with too few latency events`() {
    every { DeviceProperties.getDataSaverState(any()) } returns DataSaverState.ENABLED
    givenLatency(count = 19, oldestAge = 2.days.inWholeMilliseconds, p90 = 5.minutes.inWholeMilliseconds)

    assertThat(SlowNotificationHeuristics.isDataSaverDelayingNotifications()).isFalse()
  }

  @Test
  fun `data saver is not delaying notifications with less than a day of data`() {
    every { DeviceProperties.getDataSaverState(any()) } returns DataSaverState.ENABLED
    givenLatency(count = 25, oldestAge = 23.hours.inWholeMilliseconds, p90 = 5.minutes.inWholeMilliseconds)

    assertThat(SlowNotificationHeuristics.isDataSaverDelayingNotifications()).isFalse()
  }

  @Test
  fun `data saver is not delaying notifications when p90 latency is within two minutes`() {
    every { DeviceProperties.getDataSaverState(any()) } returns DataSaverState.ENABLED
    givenLatency(count = 25, oldestAge = 2.days.inWholeMilliseconds, p90 = 2.minutes.inWholeMilliseconds)

    assertThat(SlowNotificationHeuristics.isDataSaverDelayingNotifications()).isFalse()
  }

  @Test
  fun `data saver is not delaying notifications on a linked device`() {
    every { DeviceProperties.getDataSaverState(any()) } returns DataSaverState.ENABLED
    every { signalStore.account.isLinkedDevice } returns true

    assertThat(SlowNotificationHeuristics.isDataSaverDelayingNotifications()).isFalse()
  }

  @Test
  fun `data saver is not delaying notifications when notifications are disabled`() {
    every { DeviceProperties.getDataSaverState(any()) } returns DataSaverState.ENABLED
    every { notificationChannels.areNotificationsEnabled() } returns false

    assertThat(SlowNotificationHeuristics.isDataSaverDelayingNotifications()).isFalse()
  }

  @Test
  fun `remote config without data saver fields uses data saver defaults`() {
    every { RemoteConfig.delayedNotificationsPromptConfig } returns REMOTE_CONFIG_JSON

    val configuration = SlowNotificationHeuristics.getConfiguration()

    assertThat(configuration.minimumMessageLatencyEvents).isEqualTo(50)
    assertThat(configuration.dataSaverMinimumEventAgeMs).isEqualTo(1.days.inWholeMilliseconds)
    assertThat(configuration.dataSaverMinimumMessageLatencyEvents).isEqualTo(20)
    assertThat(configuration.dataSaverMessageLatencyPercentiles).isEqualTo(mapOf(90 to 2.minutes.inWholeMilliseconds))
  }

  @Test
  fun `remote config can override data saver thresholds`() {
    every { RemoteConfig.delayedNotificationsPromptConfig } returns REMOTE_CONFIG_WITH_DATA_SAVER_JSON

    val configuration = SlowNotificationHeuristics.getConfiguration()

    assertThat(configuration.dataSaverMinimumMessageLatencyEvents).isEqualTo(5)
    assertThat(configuration.dataSaverMessageLatencyPercentiles).isEqualTo(mapOf(50 to 1000L))
  }

  private fun givenLatency(count: Long, oldestAge: Long, p90: Long) {
    every { metricsDb.getOldestMetricTime(SignalLocalMetrics.MessageLatency.NAME_HIGH) } returns System.currentTimeMillis() - oldestAge
    every { metricsDb.getMetrics() } returns listOf(LocalMetricsDatabase.EventMetrics(SignalLocalMetrics.MessageLatency.NAME_HIGH, count, 0, p90, p90, emptyList()))
    every { metricsDb.eventPercent(SignalLocalMetrics.MessageLatency.NAME_HIGH, 90) } returns p90
  }
}
