/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.util

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.core.net.toUri
import org.signal.core.util.LinkActions.OpenUrlError
import org.signal.core.util.logging.Log

object PlayStoreUtil {

  private val TAG = Log.tag(PlayStoreUtil::class)

  const val PLAY_STORE_PACKAGE = "com.android.vending"

  private const val APK_DOWNLOAD_URL = "https://signal.org/android/apk"

  /** Opens our Play Store listing, or the APK download page on builds that manage their own updates. */
  @JvmStatic
  fun openPlayStoreOrOurApkDownloadPage(context: Context) {
    if (CoreUtilDependencies.buildInfo.managesAppUpdates) {
      openBrowserLink(context, APK_DOWNLOAD_URL)
    } else {
      openPlayStore(context)
    }
  }

  /** Opens the Play Store app, falling back to the web store when it is not installed. */
  @JvmStatic
  fun openPlayStoreHome(context: Context) {
    val intent = Intent(Intent.ACTION_VIEW, "market://details?id=$PLAY_STORE_PACKAGE".toUri()).apply {
      setPackage(PLAY_STORE_PACKAGE)
      if (context !is Activity) {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
    }

    try {
      context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
      openBrowserLink(context, "https://play.google.com/store/apps/")
    }
  }

  /** Opens the system app info screen for the Play Store, where the user can enable it. */
  @JvmStatic
  fun openPlayStoreSettings(context: Context) {
    try {
      context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", PLAY_STORE_PACKAGE, null)))
    } catch (e: ActivityNotFoundException) {
      Log.w(TAG, "Unable to open the Play Store's app settings", e)
    } catch (e: SecurityException) {
      Log.w(TAG, "Unable to open the Play Store's app settings", e)
    }
  }

  private fun openPlayStore(context: Context) {
    val packageName = context.packageName

    try {
      context.startActivity(Intent(Intent.ACTION_VIEW, "market://details?id=$packageName".toUri()))
    } catch (_: ActivityNotFoundException) {
      openBrowserLink(context, "https://play.google.com/store/apps/details?id=$packageName")
    }
  }

  private fun openBrowserLink(context: Context, url: String) {
    LinkActions.openUrl(context, url) { error ->
      when (error) {
        OpenUrlError.NoBrowserFound -> Toast.makeText(context, R.string.PlayStoreUtil__no_web_browser_found, Toast.LENGTH_SHORT).show()
      }
    }
  }
}
