package org.thoughtcrime.securesms.conversationlist

import android.app.Application
import android.database.MatrixCursor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class ConversationListDataSourceTest {

  @Test
  fun `mergeOrEmpty with no cursors returns empty cursor instead of crashing`() {
    val cursor = ConversationListDataSource.mergeOrEmpty(emptyList())
    assertEquals(0, cursor.count)
    assertFalse(cursor.moveToNext())
    cursor.close()
  }

  @Test
  fun `mergeOrEmpty with multiple cursors merges rows`() {
    val first = MatrixCursor(arrayOf("header")).apply { addRow(arrayOf("a")) }
    val second = MatrixCursor(arrayOf("header")).apply { addRow(arrayOf("b")) }
    val cursor = ConversationListDataSource.mergeOrEmpty(listOf(first, second))
    assertEquals(2, cursor.count)
    cursor.close()
  }
}
