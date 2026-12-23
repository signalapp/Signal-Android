/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database.helpers.migration

import android.app.Application
import org.thoughtcrime.securesms.database.SQLiteDatabase

/**
 * Adds a column to track when a recipient was hidden.
 * 0 means we don't know the time they were hidden (eg hidden prior to us storing it, or hidden on another device)
 */
@Suppress("ClassName")
object V334_AddHiddenAtToRecipientTable : SignalDatabaseMigration {

  override fun migrate(context: Application, db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    db.execSQL("ALTER TABLE recipient ADD COLUMN hidden_at INTEGER DEFAULT 0")
  }
}
