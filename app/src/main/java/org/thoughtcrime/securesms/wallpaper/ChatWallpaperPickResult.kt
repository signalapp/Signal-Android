/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.wallpaper

import android.app.Activity
import android.content.Intent
import org.signal.core.util.getParcelableExtraCompat

/**
 * Outcome of a screen that lets the user pick a wallpaper.
 */
sealed interface ChatWallpaperPickResult {

  data object Cancelled : ChatWallpaperPickResult

  /** The screen finished successfully. [wallpaper] is null if it did so without supplying one. */
  data class Confirmed(val wallpaper: ChatWallpaper?) : ChatWallpaperPickResult

  companion object {
    private const val EXTRA_CHAT_WALLPAPER = "extra.chat.wallpaper"

    /** Builds the result data a screen sets alongside RESULT_OK when it finishes with [wallpaper]. */
    @JvmStatic
    fun createResultData(wallpaper: ChatWallpaper?): Intent = Intent().putExtra(EXTRA_CHAT_WALLPAPER, wallpaper)

    fun fromActivityResult(resultCode: Int, intent: Intent?): ChatWallpaperPickResult {
      return if (resultCode == Activity.RESULT_OK && intent != null) {
        Confirmed(intent.getParcelableExtraCompat(EXTRA_CHAT_WALLPAPER, ChatWallpaper::class.java))
      } else {
        Cancelled
      }
    }
  }
}
