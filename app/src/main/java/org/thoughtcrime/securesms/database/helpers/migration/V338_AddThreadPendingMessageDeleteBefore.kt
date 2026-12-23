/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database.helpers.migration

import android.app.Application
import org.thoughtcrime.securesms.database.SQLiteDatabase

/** Adds the received-time watermark below which a thread's messages are pending deletion. */
@Suppress("ClassName")
object V338_AddThreadPendingMessageDeleteBefore : SignalDatabaseMigration {
  override fun migrate(context: Application, db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    db.execSQL("ALTER TABLE thread ADD COLUMN pending_message_delete_before INTEGER DEFAULT 0")
  }
}
