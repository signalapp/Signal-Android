/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.wallpaper.crop

import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContract
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.getParcelableExtraCompat
import org.thoughtcrime.securesms.wallpaper.ChatWallpaperPickResult

/**
 * Launches the photo picker and crop flow for the given chat, or for the global default when the input is null.
 */
class WallpaperImageSelectionContract : ActivityResultContract<RecipientId?, ChatWallpaperPickResult>() {

  companion object {
    private const val EXTRA_RECIPIENT_ID = "RECIPIENT_ID"

    @JvmStatic
    fun parseRecipientId(intent: Intent): RecipientId? = intent.getParcelableExtraCompat(EXTRA_RECIPIENT_ID, RecipientId::class.java)
  }

  override fun createIntent(context: Context, input: RecipientId?): Intent {
    return Intent(context, WallpaperImageSelectionActivity::class.java)
      .putExtra(EXTRA_RECIPIENT_ID, input)
  }

  override fun parseResult(resultCode: Int, intent: Intent?): ChatWallpaperPickResult {
    return ChatWallpaperPickResult.fromActivityResult(resultCode, intent)
  }
}
