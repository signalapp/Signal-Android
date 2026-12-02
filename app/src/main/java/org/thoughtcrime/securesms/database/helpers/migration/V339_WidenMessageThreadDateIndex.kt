/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database.helpers.migration

import android.app.Application
import org.thoughtcrime.securesms.database.SQLiteDatabase

/**
 * Adds the remaining media conditions to the thread/date index so a single chat's media overview can skip messages
 * without attachments without reading their rows.
 */
@Suppress("ClassName")
object V339_WidenMessageThreadDateIndex : SignalDatabaseMigration {
  override fun migrate(context: Application, db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    db.execSQL("DROP INDEX IF EXISTS message_thread_story_parent_story_scheduled_date_latest_revision_id_index")
    db.execSQL("CREATE INDEX IF NOT EXISTS message_thread_story_parent_story_scheduled_date_latest_revision_id_index ON message (thread_id, date_received, story_type, parent_story_id, scheduled_date, latest_revision_id, view_once, from_recipient_id)")
  }
}
