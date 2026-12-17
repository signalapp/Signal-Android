/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages

import android.content.Context
import android.os.Build
import androidx.annotation.VisibleForTesting
import org.signal.core.util.AppForegroundObserver
import org.signal.core.util.logging.Log
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.gcm.FcmJobService
import org.thoughtcrime.securesms.jobs.MessageFetchJob
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.keyvalue.protos.ConnectionCooldownState
import org.whispersystems.signalservice.api.websocket.WebSocketConnectionState
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Persisted backoff before starting an auth websocket connection in the background. Crashes and failed or displaced
 * connections each count as a failure. A connection that drains the queue without being displaced resets the count, and
 * failures expire after [FAILURE_EXPIRY]. Only auth websocket connection starts consult this. REST requests and the unauth
 * websocket are unaffected.
 */
object ConnectionCooldown {

  private val TAG = Log.tag(ConnectionCooldown::class)

  private val COOLDOWNS = listOf(Duration.ZERO, Duration.ZERO, 5.seconds, 15.seconds, 30.seconds, 1.minutes, 2.minutes)
  private val FAILURE_EXPIRY = 30.minutes

  @Volatile
  private var cooldownFetchScheduled = false

  private val killed: Boolean
    get() = RemoteConfig.connectionCooldownKilled

  @JvmStatic
  @Synchronized
  fun recordCrashOrConnectionFailure() {
    if (killed) {
      return
    }

    val now = System.currentTimeMillis()
    val current = currentState()
    val previousFailures = if (current.isExpired(now)) 0 else current.consecutiveFailures
    SignalStore.misc.connectionCooldown = ConnectionCooldownState(consecutiveFailures = previousFailures + 1, lastFailureTimestamp = now)
  }

  @Synchronized
  fun recordSuccess() {
    if (currentState().consecutiveFailures > 0) {
      SignalStore.misc.connectionCooldown = null
    }
  }

  @Synchronized
  fun remaining(): Duration {
    if (killed || AppForegroundObserver.isForegrounded()) {
      return Duration.ZERO
    }

    val current = currentState()
    val now = System.currentTimeMillis()

    if (current.lastFailureTimestamp > now) {
      Log.w(TAG, "Last failure is in the future, the clock moved back. Resetting.")
      SignalStore.misc.connectionCooldown = null
      return Duration.ZERO
    }

    if (current.consecutiveFailures > 0 && current.isExpired(now)) {
      Log.i(TAG, "Last failure is over $FAILURE_EXPIRY old. Resetting.")
      SignalStore.misc.connectionCooldown = null
      return Duration.ZERO
    }

    return remaining(current, now)
  }

  /**
   * Same as [remaining], but zero when already connected. When positive, schedules a fetch for when the cooldown ends, since
   * nothing else will connect by then.
   */
  fun deferConnectionStart(context: Context): Duration {
    if (AppDependencies.authWebSocket.stateSnapshot == WebSocketConnectionState.CONNECTED) {
      return Duration.ZERO
    }

    val remaining = remaining()
    if (remaining.isPositive()) {
      if (Build.VERSION.SDK_INT >= 26) {
        FcmJobService.scheduleAfterConnectionCooldown(context, remaining.inWholeMilliseconds)
        cooldownFetchScheduled = true
      } else {
        AppDependencies.jobManager.add(MessageFetchJob(remaining.inWholeMilliseconds))
      }
    }

    return remaining
  }

  fun onQueueDrained(context: Context) {
    if (cooldownFetchScheduled && Build.VERSION.SDK_INT >= 26) {
      cooldownFetchScheduled = false
      Log.i(TAG, "Queue drained, cancelling the fetch scheduled for the end of the cooldown.")
      FcmJobService.cancelAfterConnectionCooldown(context)
    }
  }

  fun describe(): String {
    return "failures: ${currentState().consecutiveFailures}"
  }

  @VisibleForTesting
  fun remaining(state: ConnectionCooldownState, now: Long): Duration {
    val cooldown = COOLDOWNS[state.consecutiveFailures.coerceAtMost(COOLDOWNS.lastIndex)]
    return (cooldown - (now - state.lastFailureTimestamp).milliseconds).coerceAtLeast(Duration.ZERO)
  }

  private fun currentState(): ConnectionCooldownState {
    return SignalStore.misc.connectionCooldown ?: ConnectionCooldownState()
  }

  private fun ConnectionCooldownState.isExpired(now: Long): Boolean {
    return now - lastFailureTimestamp > FAILURE_EXPIRY.inWholeMilliseconds
  }
}
