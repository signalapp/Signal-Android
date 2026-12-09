/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database.helpers.migration

import android.app.Application
import org.thoughtcrime.securesms.database.SQLiteDatabase

/**
 * Adds a column to store the etag of the last profile we fetched for a recipient, letting the server tell us when their profile is unchanged.
 */
@Suppress("ClassName")
object V341_AddProfileEtagToRecipientTable : SignalDatabaseMigration {

  override fun migrate(context: Application, db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    db.execSQL("ALTER TABLE recipient ADD COLUMN profile_etag BLOB DEFAULT NULL")
  }
}
