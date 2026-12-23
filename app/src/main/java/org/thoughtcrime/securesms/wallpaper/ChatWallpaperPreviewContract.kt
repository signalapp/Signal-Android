/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.wallpaper

import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContract
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.getParcelableExtraCompat

class ChatWallpaperPreviewContract : ActivityResultContract<ChatWallpaperPreviewContract.Args, ChatWallpaperPickResult>() {

  companion object {
    private const val EXTRA_SELECTION = "extra.chat.wallpaper"
    private const val EXTRA_DIM_IN_DARK_THEME = "extra.dim.in.dark.mode"
    private const val EXTRA_RECIPIENT_ID = "extra.recipient.id"

    @JvmStatic
    fun parseArgs(intent: Intent): Args {
      return Args(
        selection = requireNotNull(intent.getParcelableExtraCompat(EXTRA_SELECTION, ChatWallpaper::class.java)),
        recipientId = intent.getParcelableExtraCompat(EXTRA_RECIPIENT_ID, RecipientId::class.java),
        dimInDarkTheme = intent.getBooleanExtra(EXTRA_DIM_IN_DARK_THEME, false)
      )
    }
  }

  data class Args(
    val selection: ChatWallpaper,
    val recipientId: RecipientId?,
    val dimInDarkTheme: Boolean
  )

  override fun createIntent(context: Context, input: Args): Intent {
    return Intent(context, ChatWallpaperPreviewActivity::class.java)
      .putExtra(EXTRA_SELECTION, input.selection)
      .putExtra(EXTRA_DIM_IN_DARK_THEME, input.dimInDarkTheme)
      .putExtra(EXTRA_RECIPIENT_ID, input.recipientId)
  }

  override fun parseResult(resultCode: Int, intent: Intent?): ChatWallpaperPickResult {
    return ChatWallpaperPickResult.fromActivityResult(resultCode, intent)
  }
}
