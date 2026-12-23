package org.thoughtcrime.securesms.database

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.util.CursorUtil
import org.thoughtcrime.securesms.testutil.SignalDatabaseRule

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class MessageTableTest_conversationSnippet {

  @get:Rule
  val signalDatabaseRule = SignalDatabaseRule()

  @Test
  fun `getConversationSnippet when single normal message, return its id`() {
    MessageRowTestHelper.insert(signalDatabaseRule.writeableDatabase)
    SignalDatabase.messages.getConversationSnippetCursor(1).use { cursor ->
      cursor.moveToFirst()
      assertEquals(1, CursorUtil.requireLong(cursor, MessageTable.ID))
    }
  }

  @Test
  fun `getConversationSnippet when normal message then outgoing GV2 leave update, return leave message id`() {
    val timestamp = System.currentTimeMillis()

    MessageRowTestHelper.insert(signalDatabaseRule.writeableDatabase, receivedTimeMillis = timestamp + 2)
    SignalDatabase.messages.getConversationSnippetCursor(1).use { cursor ->
      cursor.moveToFirst()
      assertEquals(1, CursorUtil.requireLong(cursor, MessageTable.ID))
    }

    MessageRowTestHelper.insert(signalDatabaseRule.writeableDatabase, receivedTimeMillis = timestamp + 3, type = MessageTypes.BASE_SENDING_TYPE or MessageTypes.SECURE_MESSAGE_BIT or MessageTypes.PUSH_MESSAGE_BIT or MessageTypes.GROUP_V2_LEAVE_BITS)
    SignalDatabase.messages.getConversationSnippetCursor(1).use { cursor ->
      cursor.moveToFirst()
      assertEquals(2, CursorUtil.requireLong(cursor, MessageTable.ID))
    }
  }

  @Test
  fun `getConversationSnippet when normal message then incoming GV2 leave update, return normal message id`() {
    val timestamp = System.currentTimeMillis()

    MessageRowTestHelper.insert(signalDatabaseRule.writeableDatabase, receivedTimeMillis = timestamp + 2)
    MessageRowTestHelper.insert(signalDatabaseRule.writeableDatabase, receivedTimeMillis = timestamp + 3, type = MessageTypes.BASE_INBOX_TYPE or MessageTypes.SECURE_MESSAGE_BIT or MessageTypes.PUSH_MESSAGE_BIT or MessageTypes.GROUP_V2_LEAVE_BITS)
    SignalDatabase.messages.getConversationSnippetCursor(1).use { cursor ->
      cursor.moveToFirst()
      assertEquals(1, CursorUtil.requireLong(cursor, MessageTable.ID))
    }
  }
}
