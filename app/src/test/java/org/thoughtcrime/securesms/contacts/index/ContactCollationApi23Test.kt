/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.contacts.index

import android.app.Application
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [23])
class ContactCollationApi23Test {

  private val collation = ContactCollation(listOf(Locale.US))

  @Test
  fun `section is the uppercased first letter`() {
    assertThat(collation.section("alice")).isEqualTo("A")
    assertThat(collation.section("Bob")).isEqualTo("B")
  }

  @Test
  fun `section folds accents so accented names are not stranded`() {
    assertThat(collation.section("Éric")).isEqualTo("E")
    assertThat(collation.section("Ólafur")).isEqualTo("O")
  }

  @Test
  fun `section is other for names that do not start with a letter`() {
    assertThat(collation.section("+15551234567")).isEqualTo(ContactDisplayName.SECTION_OTHER)
    assertThat(collation.section("911")).isEqualTo(ContactDisplayName.SECTION_OTHER)
    assertThat(collation.section("")).isEqualTo(ContactDisplayName.SECTION_OTHER)
  }

  @Test
  fun `section ignores leading whitespace`() {
    assertThat(collation.section("   Zoe")).isEqualTo("Z")
  }

  @Test
  fun `a name standing in for a personal name is sectioned as other`() {
    assertThat(collation.sectionFor("Pacific Plumbing", hasPersonalName = false, hasNickname = false)).isEqualTo(ContactDisplayName.SECTION_OTHER)
  }

  @Test
  fun `each kana gets its own section, since there is no alphabetic index to group them`() {
    assertThat(collation.section("あいこ")).isEqualTo("あ")
    assertThat(collation.section("アキラ")).isEqualTo("ア")
  }

  private fun ContactCollation.section(name: String): String {
    return sectionFor(name, hasPersonalName = true, hasNickname = false)
  }
}
