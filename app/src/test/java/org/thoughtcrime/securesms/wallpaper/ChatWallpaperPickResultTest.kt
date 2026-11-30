/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.wallpaper

import android.app.Activity
import android.app.Application
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class ChatWallpaperPickResultTest {

  @Test
  fun `a cancelled result is Cancelled, even with data`() {
    val data = ChatWallpaperPickResult.createResultData(SingleColorChatWallpaper.BLUSH)

    assertEquals(ChatWallpaperPickResult.Cancelled, ChatWallpaperPickResult.fromActivityResult(Activity.RESULT_CANCELED, data))
  }

  @Test
  fun `an ok result without data is Cancelled`() {
    assertEquals(ChatWallpaperPickResult.Cancelled, ChatWallpaperPickResult.fromActivityResult(Activity.RESULT_OK, null))
  }

  @Test
  fun `an ok result carrying a wallpaper is Confirmed with that wallpaper`() {
    val data = ChatWallpaperPickResult.createResultData(SingleColorChatWallpaper.BLUSH)

    assertEquals(ChatWallpaperPickResult.Confirmed(SingleColorChatWallpaper.BLUSH), ChatWallpaperPickResult.fromActivityResult(Activity.RESULT_OK, data))
  }

  @Test
  fun `an ok result with data but no wallpaper is Confirmed with null`() {
    assertEquals(ChatWallpaperPickResult.Confirmed(null), ChatWallpaperPickResult.fromActivityResult(Activity.RESULT_OK, Intent()))
  }

  @Test
  fun `result data built with a null wallpaper is Confirmed with null`() {
    val data = ChatWallpaperPickResult.createResultData(null)

    assertEquals(ChatWallpaperPickResult.Confirmed(null), ChatWallpaperPickResult.fromActivityResult(Activity.RESULT_OK, data))
  }
}
