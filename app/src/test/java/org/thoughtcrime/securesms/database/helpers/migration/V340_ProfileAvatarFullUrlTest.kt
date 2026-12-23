/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database.helpers.migration

import android.app.Application
import android.content.ContentValues
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.thoughtcrime.securesms.BuildConfig
import org.thoughtcrime.securesms.testutil.SignalDatabaseMigrationRule

@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class V340_ProfileAvatarFullUrlTest {

  @get:Rule val signalDatabaseRule = SignalDatabaseMigrationRule(339)

  @Test
  fun `prepends the cdn0 host to avatar paths`() {
    val id = insertRecipient("profiles/abc")

    runMigration()

    assertThat(avatarOf(id)).isEqualTo("${BuildConfig.SIGNAL_CDN_URL}/profiles/abc")
  }

  @Test
  fun `leaves null and empty avatars alone`() {
    val nullId = insertRecipient(null)
    val emptyId = insertRecipient("")

    runMigration()

    assertThat(avatarOf(nullId)).isNull()
    assertThat(avatarOf(emptyId)).isEqualTo("")
  }

  @Test
  fun `leaves the release channel sentinel alone`() {
    val id = insertRecipient("local")

    runMigration()

    assertThat(avatarOf(id)).isEqualTo("local")
  }

  @Test
  fun `leaves values that are already urls alone`() {
    val id = insertRecipient("https://example.com/abc")

    runMigration()

    assertThat(avatarOf(id)).isEqualTo("https://example.com/abc")
  }

  private fun runMigration() {
    V340_ProfileAvatarFullUrl.migrate(ApplicationProvider.getApplicationContext(), signalDatabaseRule.database, 339, 340)
  }

  private fun insertRecipient(avatar: String?): Long {
    val values = ContentValues().apply {
      put("type", 0)
      put("profile_avatar", avatar)
    }

    return signalDatabaseRule.database.insert("recipient", null, values)
  }

  private fun avatarOf(id: Long): String? {
    signalDatabaseRule.database.query("recipient", arrayOf("profile_avatar"), "_id = ?", arrayOf(id.toString()), null, null, null).use {
      it.moveToFirst()
      return it.getString(0)
    }
  }
}
