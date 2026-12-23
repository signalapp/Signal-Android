/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database.helpers.migration

import android.app.Application
import org.thoughtcrime.securesms.database.SQLiteDatabase
import org.thoughtcrime.securesms.util.Environment

/** Converts stored CDN0-relative profile avatar paths into full URLs. */
@Suppress("ClassName")
object V340_ProfileAvatarFullUrl : SignalDatabaseMigration {
  override fun migrate(context: Application, db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    val cdnUrl = if (Environment.IS_STAGING) "https://cdn-staging.signal.org/" else "https://cdn.signal.org/"

    db.execSQL(
      """
      UPDATE recipient
      SET profile_avatar = ? || profile_avatar
      WHERE profile_avatar IS NOT NULL AND profile_avatar != '' AND profile_avatar != 'local' AND profile_avatar NOT LIKE '%://%'
      """,
      arrayOf(cdnUrl)
    )
  }
}
