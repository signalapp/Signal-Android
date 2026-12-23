/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Tracks the most recently resumed activity that is still visible, so spinner APIs can start screens from it and inspect its windows.
 */
object SpinnerActivityTracker : Application.ActivityLifecycleCallbacks {

  @Volatile
  private var resumed: WeakReference<Activity>? = null

  private val mainHandler = Handler(Looper.getMainLooper())

  val currentActivity: Activity?
    get() = resumed?.get()

  fun install(application: Application) {
    application.registerActivityLifecycleCallbacks(this)
  }

  fun <T> onMain(timeoutMs: Long = 5_000, block: () -> T): T {
    if (Looper.myLooper() == Looper.getMainLooper()) {
      return block()
    }

    val result = AtomicReference<Result<T>>()
    val latch = CountDownLatch(1)
    mainHandler.post {
      result.set(runCatching(block))
      latch.countDown()
    }

    if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
      throw IllegalStateException("Main thread did not respond within ${timeoutMs}ms")
    }

    return result.get().getOrThrow()
  }

  override fun onActivityResumed(activity: Activity) {
    resumed = WeakReference(activity)
  }

  override fun onActivityStopped(activity: Activity) {
    if (resumed?.get() === activity) {
      resumed = null
    }
  }

  override fun onActivityPaused(activity: Activity) = Unit
  override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
  override fun onActivityStarted(activity: Activity) = Unit
  override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
  override fun onActivityDestroyed(activity: Activity) = Unit
}
