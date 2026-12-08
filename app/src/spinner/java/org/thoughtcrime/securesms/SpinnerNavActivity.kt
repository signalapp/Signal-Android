/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import org.signal.core.util.concurrent.SignalExecutors
import org.signal.core.util.logging.Log

/**
 * Exported, spinner-only trampoline for [NavigationApis], for when the HTTP server isn't reachable yet:
 *
 * `adb shell am start -n <package>/org.thoughtcrime.securesms.SpinnerNavActivity --es to conversation --es threadId 7`
 *
 * Only string extras are read, so pass every value with `--es`.
 */
class SpinnerNavActivity : Activity() {

  companion object {
    private val TAG = Log.tag(SpinnerNavActivity::class.java)
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    val extras = intent.extras
    val params: ApiParams = extras?.keySet()?.mapNotNull { key -> extras.getString(key)?.let { key to listOf(it) } }?.toMap() ?: emptyMap()

    SignalExecutors.BOUNDED.execute {
      val resolution = try {
        NavigationApis.resolve(applicationContext, params)
      } catch (e: Exception) {
        Log.w(TAG, "Failed to resolve $params", e)
        NavigationApis.Resolution.Failure("${e.javaClass.simpleName}: ${e.message}")
      }
      runOnUiThread {
        when (resolution) {
          is NavigationApis.Resolution.Target -> {
            Log.i(TAG, "Opening ${resolution.description}")
            startActivity(resolution.intent)
          }
          is NavigationApis.Resolution.Sheet -> {
            val message = "${resolution.description} is a bottom sheet. Open a screen, then use the navigate API."
            Log.w(TAG, message)
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
          }
          is NavigationApis.Resolution.Failure -> {
            Log.w(TAG, resolution.message)
            Toast.makeText(this, resolution.message, Toast.LENGTH_LONG).show()
          }
        }
        finish()
      }
    }
  }
}
