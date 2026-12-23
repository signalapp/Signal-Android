/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.testing

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.reactivex.rxjava3.schedulers.TestScheduler
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Timing primitives for in-app-payment instrumentation tests.
 *
 * The checkout flow runs against two clocks: the Rx pipeline that drives the UI (creating the payment,
 * enqueuing the setup job, reacting to state changes, rendering dialogs) runs on the test's [TestScheduler]
 * (virtual time), while the setup job itself executes on a live JobManager worker thread (real time). Neither
 * clock can be waited on alone — the scheduler must be advanced for the pipeline to make progress, and the
 * test must yield real time for the job to run and commit its result. [flushUntil] does both.
 */

/**
 * Advances virtual Rx time on this [TestScheduler], drains the main looper, and yields briefly for real
 * JobManager work, repeating until [condition] holds or [timeoutMs] elapses.
 *
 * [TestScheduler.triggerActions] runs the pipeline's scheduled work (which may enqueue a job or process a
 * database update), `waitForIdleSync` renders whatever that produced, and the short sleep lets the real setup
 * job run on its worker thread and commit the next state before the loop advances the scheduler again to pick
 * it up. Throws once [timeoutMs] is exceeded, which means the expected UI state never materialised.
 *
 * [condition] may either return `false` or throw (e.g. an Espresso `check` that has not yet matched) to signal
 * "not satisfied"; a thrown failure is retained and chained as the cause of the timeout [AssertionError] so a
 * flake surfaces the underlying Espresso error rather than an opaque "condition not satisfied".
 */
fun TestScheduler.flushUntil(timeoutMs: Long = 15_000, condition: () -> Boolean) {
  val deadline = SystemClock.uptimeMillis() + timeoutMs
  var lastFailure: Throwable? = null

  while (true) {
    triggerActions()
    InstrumentationRegistry.getInstrumentation().waitForIdleSync()

    try {
      if (condition()) {
        return
      }
    } catch (t: Throwable) {
      lastFailure = t
    }

    if (SystemClock.uptimeMillis() >= deadline) {
      throw AssertionError("Condition was not satisfied within ${timeoutMs}ms of flushing the checkout pipeline.", lastFailure)
    }

    Thread.sleep(50)
  }
}

/**
 * [ActivityScenario.launch], flushing this [TestScheduler] until the launch returns. Throws if the screen has not launched within [timeoutMs].
 */
fun <A : Activity> TestScheduler.launchAndFlush(intent: Intent, timeoutMs: Long = 30_000): ActivityScenario<A> {
  val launch = FutureTask { ActivityScenario.launch<A>(intent) }
  Thread(launch, "activity-scenario-launch").apply { isDaemon = true }.start()

  val deadline = SystemClock.uptimeMillis() + timeoutMs

  while (true) {
    triggerActions()

    try {
      return launch.get(50, TimeUnit.MILLISECONDS)
    } catch (e: TimeoutException) {
      if (SystemClock.uptimeMillis() >= deadline) {
        throw AssertionError("${intent.component?.shortClassName} did not finish launching within ${timeoutMs}ms.", e)
      }
    } catch (e: ExecutionException) {
      throw e.cause ?: e
    }
  }
}
