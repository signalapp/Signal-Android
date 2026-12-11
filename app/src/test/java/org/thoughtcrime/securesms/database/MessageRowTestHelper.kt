package org.thoughtcrime.securesms.database

import androidx.core.content.contentValuesOf
import androidx.sqlite.db.SupportSQLiteDatabase
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.database.model.StoryType
import java.util.UUID

/**
 * Writes raw message rows, bypassing [MessageTable] insert logic. Prefer [MessageTestHelper] unless exact type bits are needed.
 */
object MessageRowTestHelper {

  private var nextSentTimestamp = System.currentTimeMillis()

  fun insert(
    db: SupportSQLiteDatabase,
    from: RecipientId = RecipientId.from(1),
    sentTimeMillis: Long = nextSentTimestamp++,
    serverTimeMillis: Long = System.currentTimeMillis(),
    receivedTimeMillis: Long = System.currentTimeMillis(),
    body: String? = "body",
    type: Long = MessageTypes.BASE_INBOX_TYPE,
    threadId: Long = 1,
    unread: Boolean = false,
    viewed: Boolean = false,
    storyType: StoryType = StoryType.NONE,
    serverGuid: String = UUID.randomUUID().toString()
  ): Long {
    val values = contentValuesOf(
      MessageTable.FROM_RECIPIENT_ID to from.serialize(),
      MessageTable.TO_RECIPIENT_ID to from.serialize(),
      MessageTable.DATE_SENT to sentTimeMillis,
      MessageTable.DATE_SERVER to serverTimeMillis,
      MessageTable.DATE_RECEIVED to receivedTimeMillis,
      MessageTable.BODY to body,
      MessageTable.TYPE to type,
      MessageTable.THREAD_ID to threadId,
      MessageTable.READ to if (unread) 0 else 1,
      MessageTable.VIEWED_COLUMN to if (viewed) 1 else 0,
      MessageTable.STORY_TYPE to storyType.code,
      MessageTable.SERVER_GUID to serverGuid
    )

    return db.insert(MessageTable.TABLE_NAME, 0, values)
  }
}
