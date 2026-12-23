/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import android.app.Application
import androidx.core.content.contentValuesOf
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.util.readToList
import org.signal.core.util.readToSingleLong
import org.signal.core.util.requireLong
import org.thoughtcrime.securesms.testutil.SignalDatabaseRule

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class SearchTableUpdateTriggerTest {

  @get:Rule
  val signalDatabaseRule = SignalDatabaseRule()

  private val db: SQLiteDatabase
    get() = signalDatabaseRule.writeableDatabase

  private var messageId: Long = 0

  @Before
  fun setUp() {
    installProbe()
    messageId = MessageRowTestHelper.insert(db, threadId = 1, body = "original searchable words", unread = true)
  }

  @After
  fun tearDown() {
    db.execSQL("INSERT INTO ${SearchTable.FTS_TABLE_NAME}(${SearchTable.FTS_TABLE_NAME}, rank) VALUES('integrity-check', 1)")
  }

  @Test
  fun `updating non-body columns does not rewrite the index`() {
    updateMessage(MessageTable.READ to 1, MessageTable.NOTIFIED to 1, MessageTable.EXPIRE_STARTED to System.currentTimeMillis())

    assertThat(fires()).isEqualTo(0)
    assertThat(searchThreadIds("searchable")).containsExactly(1L)
  }

  @Test
  fun `rewriting the body with the same value does not rewrite the index`() {
    updateMessage(MessageTable.BODY to "original searchable words")
    assertThat(fires()).isEqualTo(0)
  }

  @Test
  fun `editing the body reindexes the message`() {
    updateMessage(MessageTable.BODY to "replacement text")

    assertThat(fires()).isEqualTo(1)
    assertThat(searchThreadIds("searchable")).isEmpty()
    assertThat(searchThreadIds("replacement")).containsExactly(1L)
  }

  @Test
  fun `clearing the body removes the message from the index`() {
    updateMessage(MessageTable.BODY to null)

    assertThat(fires()).isEqualTo(1)
    assertThat(searchThreadIds("searchable")).isEmpty()
  }

  @Test
  fun `moving a message to another thread is reflected in search without reindexing`() {
    updateMessage(MessageTable.THREAD_ID to 2)

    assertThat(fires()).isEqualTo(0)
    assertThat(searchThreadIds("searchable")).containsExactly(2L)
  }

  @Test
  fun `editing a message after it moved threads reindexes it under the new thread`() {
    updateMessage(MessageTable.THREAD_ID to 2)
    updateMessage(MessageTable.BODY to "replacement text")

    assertThat(fires()).isEqualTo(1)
    assertThat(searchThreadIds("searchable")).isEmpty()
    assertThat(searchThreadIds("replacement")).containsExactly(2L)
  }

  /**
   * Installs a sibling trigger with the real trigger's header from sqlite_master so we can count how often it fires.
   */
  private fun installProbe() {
    val triggerSql = db.rawQuery("SELECT sql FROM sqlite_master WHERE type = 'trigger' AND name = 'message_au'").readToList { it.getString(0) }.single()
    val header = triggerSql.substringBefore("BEGIN").replaceFirst("message_au", "message_au_probe")

    db.execSQL("CREATE TABLE fts_update_probe (fires INTEGER NOT NULL)")
    db.execSQL("INSERT INTO fts_update_probe VALUES (0)")
    db.execSQL("$header BEGIN UPDATE fts_update_probe SET fires = fires + 1; END")
  }

  private fun fires(): Long {
    return db.rawQuery("SELECT fires FROM fts_update_probe").readToSingleLong()
  }

  private fun searchThreadIds(term: String): List<Long> {
    return db.rawQuery("SELECT thread_id FROM ${SearchTable.FTS_TABLE_NAME} WHERE ${SearchTable.FTS_TABLE_NAME} MATCH ?", term).readToList { it.requireLong("thread_id") }
  }

  private fun updateMessage(vararg values: Pair<String, Any?>) {
    db.update(MessageTable.TABLE_NAME, contentValuesOf(*values), "${MessageTable.ID} = ?", arrayOf(messageId.toString()))
  }
}
