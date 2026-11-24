/*
 * Copyright 2023 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.backup.v2.database

import androidx.annotation.VisibleForTesting
import org.signal.core.database.delete
import org.signal.core.database.select
import org.signal.core.database.withinTransaction
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.backup.v2.ExportState
import org.thoughtcrime.securesms.backup.v2.ImportState
import org.thoughtcrime.securesms.backup.v2.exporters.ChatItemArchiveExporter
import org.thoughtcrime.securesms.backup.v2.importer.ChatItemArchiveImporter
import org.thoughtcrime.securesms.database.AttachmentTable
import org.thoughtcrime.securesms.database.GroupTable
import org.thoughtcrime.securesms.database.MessageSendLogTables
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.MessageTable.Companion.DATE_RECEIVED
import org.thoughtcrime.securesms.database.MessageTable.Companion.EXPIRES_IN
import org.thoughtcrime.securesms.database.MessageTable.Companion.PARENT_STORY_ID
import org.thoughtcrime.securesms.database.MessageTable.Companion.SCHEDULED_DATE
import org.thoughtcrime.securesms.database.MessageTable.Companion.STORY_TYPE
import org.thoughtcrime.securesms.database.SearchTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.ThreadTable
import kotlin.time.Duration.Companion.days

private val TAG = "MessageTableArchiveExtensions"

fun MessageTable.getMessagesForBackup(db: SignalDatabase, backupTime: Long, selfRecipientId: RecipientId, messageInclusionCutoffTime: Long, exportState: ExportState): ChatItemArchiveExporter {
  db.dropTriggersForExport()

  // We create a covering index for the query to drastically speed up perf here.
  // Remember that we're working on a temporary snapshot of the database, so we can create an index and not worry about cleaning it up.
  val startTime = System.currentTimeMillis()
  val dateReceivedIndex = "message_date_received"
  writableDatabase.execSQL(
    """CREATE INDEX $dateReceivedIndex ON ${MessageTable.TABLE_NAME} (
      $DATE_RECEIVED ASC,
      $STORY_TYPE,
      $PARENT_STORY_ID,
      $EXPIRES_IN,
      ${MessageTable.DATE_SENT},
      ${MessageTable.DATE_SERVER},
      ${MessageTable.TYPE},
      ${MessageTable.THREAD_ID},
      ${MessageTable.BODY},
      ${MessageTable.MESSAGE_RANGES},
      ${MessageTable.FROM_RECIPIENT_ID},
      ${MessageTable.TO_RECIPIENT_ID},
      ${MessageTable.EXPIRE_STARTED},
      ${MessageTable.UNIDENTIFIED},
      ${MessageTable.LINK_PREVIEWS},
      ${MessageTable.SHARED_CONTACTS},
      ${MessageTable.QUOTE_ID},
      ${MessageTable.QUOTE_AUTHOR},
      ${MessageTable.QUOTE_BODY},
      ${MessageTable.QUOTE_MISSING},
      ${MessageTable.QUOTE_BODY_RANGES},
      ${MessageTable.QUOTE_TYPE},
      ${MessageTable.QUOTE_GROUP_RECIPIENT_ID},
      ${MessageTable.ORIGINAL_MESSAGE_ID},
      ${MessageTable.LATEST_REVISION_ID},
      ${MessageTable.HAS_DELIVERY_RECEIPT},
      ${MessageTable.HAS_READ_RECEIPT},
      ${MessageTable.VIEWED_COLUMN},
      ${MessageTable.RECEIPT_TIMESTAMP},
      ${MessageTable.READ},
      ${MessageTable.NETWORK_FAILURES},
      ${MessageTable.MISMATCHED_IDENTITIES},
      ${MessageTable.TYPE},
      ${MessageTable.MESSAGE_EXTRAS},
      ${MessageTable.VIEW_ONCE},
      ${MessageTable.PINNED_UNTIL},
      ${MessageTable.PINNING_MESSAGE_ID},
      ${MessageTable.PINNED_AT},
      ${MessageTable.DELETED_BY}
    )
    WHERE $STORY_TYPE = 0 AND $PARENT_STORY_ID <= 0 AND $SCHEDULED_DATE = -1
    """.trimMargin()
  )
  Log.d(TAG, "Creating index took ${System.currentTimeMillis() - startTime} ms")

  // Unfortunately we have some bad legacy data where the from_recipient_id is a group.
  // This cleans it up by setting from to self, so long as it doesn't create a conflict.
  // For any rows that *would* cause a conflict, we delete them in the second query.
  // Reminder, this is only a snapshot of the data.
  val cleanupStartTime = System.currentTimeMillis()
  db.rawWritableDatabase.execSQL(
    """
      UPDATE ${MessageTable.TABLE_NAME} AS m
      SET ${MessageTable.FROM_RECIPIENT_ID} = ${selfRecipientId.toLong()}
      WHERE m.${MessageTable.FROM_RECIPIENT_ID} IN (
        SELECT ${GroupTable.RECIPIENT_ID}
        FROM ${GroupTable.TABLE_NAME}
      )
      AND NOT EXISTS (
        SELECT 1
        FROM ${MessageTable.TABLE_NAME} AS x
        WHERE x.${MessageTable.THREAD_ID} = m.${MessageTable.THREAD_ID}
          AND x.${MessageTable.DATE_SENT} = m.${MessageTable.DATE_SENT}
          AND x.${MessageTable.FROM_RECIPIENT_ID} = ${selfRecipientId.toLong()}
      )
    """
  )
  db.rawWritableDatabase.execSQL(
    """
    DELETE FROM ${MessageTable.TABLE_NAME}
    WHERE ${MessageTable.FROM_RECIPIENT_ID} IN (
      SELECT ${GroupTable.RECIPIENT_ID}
      FROM ${GroupTable.TABLE_NAME}
    )
  """
  )
  Log.d(TAG, "Cleanup took ${System.currentTimeMillis() - cleanupStartTime} ms")

  val pendingDeleteStartTime = System.currentTimeMillis()
  db.deleteMessagesPendingDeletion()
  Log.d(TAG, "Removing messages pending deletion took ${System.currentTimeMillis() - pendingDeleteStartTime} ms")

  val cutoffQuery = if (messageInclusionCutoffTime > 0) {
    " AND $DATE_RECEIVED >= $messageInclusionCutoffTime"
  } else {
    ""
  }

  return ChatItemArchiveExporter(
    db = db,
    selfRecipientId = selfRecipientId,
    noteToSelfThreadId = db.threadTable.getThreadIdFor(selfRecipientId) ?: -1L,
    backupStartTime = backupTime,
    batchSize = 10_000,
    exportState = exportState,
    cursorGenerator = { lastSeenReceivedTime, count ->
      readableDatabase
        .select(
          MessageTable.ID,
          MessageTable.DATE_SENT,
          DATE_RECEIVED,
          MessageTable.DATE_SERVER,
          MessageTable.TYPE,
          MessageTable.THREAD_ID,
          MessageTable.BODY,
          MessageTable.MESSAGE_RANGES,
          MessageTable.FROM_RECIPIENT_ID,
          MessageTable.TO_RECIPIENT_ID,
          EXPIRES_IN,
          MessageTable.EXPIRE_STARTED,
          MessageTable.UNIDENTIFIED,
          MessageTable.LINK_PREVIEWS,
          MessageTable.SHARED_CONTACTS,
          MessageTable.QUOTE_ID,
          MessageTable.QUOTE_AUTHOR,
          MessageTable.QUOTE_BODY,
          MessageTable.QUOTE_MISSING,
          MessageTable.QUOTE_BODY_RANGES,
          MessageTable.QUOTE_TYPE,
          MessageTable.QUOTE_GROUP_RECIPIENT_ID,
          MessageTable.ORIGINAL_MESSAGE_ID,
          MessageTable.LATEST_REVISION_ID,
          MessageTable.HAS_DELIVERY_RECEIPT,
          MessageTable.HAS_READ_RECEIPT,
          MessageTable.VIEWED_COLUMN,
          MessageTable.RECEIPT_TIMESTAMP,
          MessageTable.READ,
          MessageTable.NETWORK_FAILURES,
          MessageTable.MISMATCHED_IDENTITIES,
          MessageTable.TYPE,
          MessageTable.MESSAGE_EXTRAS,
          MessageTable.VIEW_ONCE,
          PARENT_STORY_ID,
          MessageTable.PINNED_UNTIL,
          MessageTable.PINNING_MESSAGE_ID,
          MessageTable.PINNED_AT,
          MessageTable.DELETED_BY
        )
        .from("${MessageTable.TABLE_NAME} INDEXED BY $dateReceivedIndex")
        .where(
          buildString {
            append("$STORY_TYPE = 0 AND $PARENT_STORY_ID <= 0 AND $SCHEDULED_DATE = -1 AND ")
            if (exportState.backupMode.isPlaintextExport) {
              append("$EXPIRES_IN == 0")
            } else {
              append("($EXPIRES_IN == 0 OR $EXPIRES_IN > ${1.days.inWholeMilliseconds})")
            }
            append(" AND $DATE_RECEIVED >= $lastSeenReceivedTime $cutoffQuery")
          }
        )
        .limit(count)
        .orderBy("$DATE_RECEIVED ASC")
        .run()
    }
  )
}

fun MessageTable.createChatItemInserter(importState: ImportState): ChatItemArchiveImporter {
  return ChatItemArchiveImporter(writableDatabase, importState, 500)
}

/** Drops triggers for the unexported search and send log tables. Only call on a backup snapshot. */
@VisibleForTesting
fun SignalDatabase.dropTriggersForExport() {
  (SearchTable.TRIGGER_NAMES + MessageSendLogTables.TRIGGER_NAMES).forEach { trigger ->
    signalWritableDatabase.execSQL("DROP TRIGGER IF EXISTS $trigger")
  }
}

/** Deletes messages pending deletion and their attachment rows, leaving files alone. Only call on a backup snapshot. */
@VisibleForTesting
fun SignalDatabase.deleteMessagesPendingDeletion() {
  val pendingMessageIdsSubselect = """
    SELECT m.${MessageTable.ID}
    FROM ${MessageTable.TABLE_NAME} AS m
    INNER JOIN ${ThreadTable.TABLE_NAME} AS t ON t.${ThreadTable.ID} = m.${MessageTable.THREAD_ID}
    WHERE t.${ThreadTable.PENDING_MESSAGE_DELETE_BEFORE} > 0 AND m.${MessageTable.DATE_RECEIVED} < t.${ThreadTable.PENDING_MESSAGE_DELETE_BEFORE}
  """

  signalWritableDatabase.withinTransaction { db ->
    db.delete(AttachmentTable.TABLE_NAME)
      .where("${AttachmentTable.MESSAGE_ID} IN ($pendingMessageIdsSubselect)")
      .run()

    db.delete(MessageTable.TABLE_NAME)
      .where("${MessageTable.ID} IN ($pendingMessageIdsSubselect)")
      .run()
  }
}
