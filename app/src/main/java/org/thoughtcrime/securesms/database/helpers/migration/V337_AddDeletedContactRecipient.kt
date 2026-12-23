/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database.helpers.migration

import android.app.Application
import org.thoughtcrime.securesms.database.SQLiteDatabase

/** Adds the single recipient that deleted contacts are remapped to. */
@Suppress("ClassName")
object V337_AddDeletedContactRecipient : SignalDatabaseMigration {

  private const val DELETED_CONTACT_TYPE = 6
  private const val DELETED_CONTACT_ACI = "de1e7ed0-0000-4000-8000-000000000000"

  override fun migrate(context: Application, db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    db.execSQL("INSERT INTO recipient (type, aci) SELECT $DELETED_CONTACT_TYPE, '$DELETED_CONTACT_ACI' WHERE NOT EXISTS (SELECT 1 FROM recipient WHERE type = $DELETED_CONTACT_TYPE)")
  }
}
