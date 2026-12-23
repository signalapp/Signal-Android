/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import assertk.assertions.isTrue
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.signal.core.util.AppForegroundObserver
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.keyvalue.protos.ConnectionCooldownState
import org.thoughtcrime.securesms.testutil.MockSignalStoreRule
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class ConnectionCooldownTest {

  @get:Rule
  val signalStore = MockSignalStoreRule()

  private val now = 1_800_000_000_000L

  private var stored: ConnectionCooldownState? = null
  private var foregrounded = false
  private var killed = false

  @Before
  fun setUp() {
    stored = null
    every { signalStore.misc.connectionCooldown } answers { stored }
    every { signalStore.misc.connectionCooldown = any() } answers { stored = firstArg() }

    mockkStatic(AppForegroundObserver::class)
    every { AppForegroundObserver.isForegrounded() } answers { foregrounded }
    mockkObject(RemoteConfig)
    every { RemoteConfig.connectionCooldownKilled } answers { killed }
  }

  @After
  fun tearDown() {
    unmockkStatic(AppForegroundObserver::class)
    unmockkObject(RemoteConfig)
  }

  @Test
  fun `no wait without any failures`() {
    assertThat(ConnectionCooldown.remaining()).isEqualTo(Duration.ZERO)
  }

  @Test
  fun `the wait escalates with consecutive failures up to two minutes`() {
    val waits = (1..8).map { remainingAt(failures = it, since = Duration.ZERO) }

    assertThat(waits).isEqualTo(listOf(Duration.ZERO, 5.seconds, 15.seconds, 30.seconds, 1.minutes, 2.minutes, 2.minutes, 2.minutes))
  }

  @Test
  fun `the wait counts from the last failure`() {
    assertThat(remainingAt(failures = 4, since = 10.seconds)).isEqualTo(20.seconds)
    assertThat(remainingAt(failures = 4, since = 1.hours)).isEqualTo(Duration.ZERO)
  }

  @Test
  fun `no wait in the foreground`() {
    foregrounded = true
    stored = ConnectionCooldownState(consecutiveFailures = 6, lastFailureTimestamp = System.currentTimeMillis())

    assertThat(ConnectionCooldown.remaining()).isEqualTo(Duration.ZERO)
  }

  @Test
  fun `the kill switch neither waits nor records failures`() {
    killed = true
    ConnectionCooldown.recordCrashOrConnectionFailure()
    ConnectionCooldown.recordCrashOrConnectionFailure()
    ConnectionCooldown.recordCrashOrConnectionFailure()

    assertThat(stored).isNull()
    assertThat(ConnectionCooldown.remaining()).isEqualTo(Duration.ZERO)
  }

  @Test
  fun `a success clears the stored failures even with the kill switch on`() {
    stored = ConnectionCooldownState(consecutiveFailures = 6, lastFailureTimestamp = System.currentTimeMillis())
    killed = true

    ConnectionCooldown.recordSuccess()

    assertThat(stored).isNull()
  }

  @Test
  fun `failures older than thirty minutes are dropped`() {
    stored = ConnectionCooldownState(consecutiveFailures = 6, lastFailureTimestamp = System.currentTimeMillis() - 31.minutes.inWholeMilliseconds)

    assertThat(ConnectionCooldown.remaining()).isEqualTo(Duration.ZERO)
    assertThat(stored).isNull()
  }

  @Test
  fun `a failure after thirty minutes starts the count over`() {
    stored = ConnectionCooldownState(consecutiveFailures = 6, lastFailureTimestamp = System.currentTimeMillis() - 31.minutes.inWholeMilliseconds)

    ConnectionCooldown.recordCrashOrConnectionFailure()

    assertThat(stored!!.consecutiveFailures).isEqualTo(1)
  }

  @Test
  fun `failures are persisted and counted`() {
    ConnectionCooldown.recordCrashOrConnectionFailure()
    ConnectionCooldown.recordCrashOrConnectionFailure()
    ConnectionCooldown.recordCrashOrConnectionFailure()

    assertThat(stored!!.consecutiveFailures).isEqualTo(3)
    assertThat(ConnectionCooldown.remaining() > 14.seconds).isTrue()
  }

  @Test
  fun `a persisted failure from a previous process still applies`() {
    stored = ConnectionCooldownState(consecutiveFailures = 5, lastFailureTimestamp = System.currentTimeMillis())

    assertThat(ConnectionCooldown.remaining() > 55.seconds).isTrue()
  }

  @Test
  fun `a success clears the failures`() {
    ConnectionCooldown.recordCrashOrConnectionFailure()
    ConnectionCooldown.recordCrashOrConnectionFailure()

    ConnectionCooldown.recordSuccess()

    assertThat(stored).isNull()
    assertThat(ConnectionCooldown.remaining()).isEqualTo(Duration.ZERO)
  }

  @Test
  fun `a failure in the future means the clock moved back and resets the cooldown`() {
    stored = ConnectionCooldownState(consecutiveFailures = 7, lastFailureTimestamp = System.currentTimeMillis() + 1.hours.inWholeMilliseconds)

    assertThat(ConnectionCooldown.remaining()).isEqualTo(Duration.ZERO)
    assertThat(stored).isNull()
  }

  private fun remainingAt(failures: Int, since: Duration): Duration {
    val state = ConnectionCooldownState(consecutiveFailures = failures, lastFailureTimestamp = now - since.inWholeMilliseconds)
    return ConnectionCooldown.remaining(state, now)
  }
}
