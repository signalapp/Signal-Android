/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database.helpers.migration

import android.app.Application
import org.thoughtcrime.securesms.database.SQLiteDatabase

/**
 * Only rewrite the FTS index when the body or rowid changes. thread_id is UNINDEXED and read from the content table, so it needs no reindex.
 */
@Suppress("ClassName")
object V342_FilterFtsUpdateTrigger : SignalDatabaseMigration {

  override fun migrate(context: Application, db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    db.execSQL("DROP TRIGGER IF EXISTS message_au")
    db.execSQL(
      """
      CREATE TRIGGER message_au AFTER UPDATE OF _id, body ON message WHEN old._id IS NOT new._id OR old.body IS NOT new.body BEGIN
        INSERT INTO message_fts(message_fts, rowid, body, thread_id) VALUES('delete', old._id, old.body, old.thread_id);
        INSERT INTO message_fts(rowid, body, thread_id) VALUES (new._id, new.body, new.thread_id);
      END;
      """
    )
  }
}
