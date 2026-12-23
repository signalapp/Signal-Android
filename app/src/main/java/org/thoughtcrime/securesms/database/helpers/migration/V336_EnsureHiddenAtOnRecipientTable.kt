/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database.helpers.migration

import android.app.Application
import org.signal.core.database.SqlUtil
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.database.SQLiteDatabase

/**
 * A nightly build bumped the database version to 334 without a migration, so anyone who ran it skipped
 * [V334_AddHiddenAtToRecipientTable]. This adds the column for them.
 */
@Suppress("ClassName")
object V336_EnsureHiddenAtOnRecipientTable : SignalDatabaseMigration {

  private val TAG = Log.tag(V336_EnsureHiddenAtOnRecipientTable::class.java)

  override fun migrate(context: Application, db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    if (SqlUtil.columnExists(db, "recipient", "hidden_at")) {
      return
    }

    Log.w(TAG, "Missing hidden_at column! Adding it.")
    db.execSQL("ALTER TABLE recipient ADD COLUMN hidden_at INTEGER DEFAULT 0")
  }
}
