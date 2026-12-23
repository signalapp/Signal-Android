package org.thoughtcrime.securesms.util

import org.thoughtcrime.securesms.BuildConfig
import androidx.tracing.Trace as AndroidTrace

object SignalTrace {
  @JvmStatic
  fun beginSection(methodName: String) {
    if (!BuildConfig.TRACING_ENABLED) {
      return
    }
    AndroidTrace.beginSection(methodName)
  }

  @JvmStatic
  fun endSection() {
    if (!BuildConfig.TRACING_ENABLED) {
      return
    }
    AndroidTrace.endSection()
  }

  @JvmStatic
  fun beginAsyncSection(methodName: String, cookie: Int) {
    if (!BuildConfig.TRACING_ENABLED) {
      return
    }
    AndroidTrace.beginAsyncSection(methodName, cookie)
  }

  @JvmStatic
  fun endAsyncSection(methodName: String, cookie: Int) {
    if (!BuildConfig.TRACING_ENABLED) {
      return
    }
    AndroidTrace.endAsyncSection(methodName, cookie)
  }
}
