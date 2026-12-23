/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.contacts.index

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import org.junit.Test

class ContactDisplayNameTest {

  @Test
  fun `signal contact prefers nickname over everything`() {
    val name = ContactDisplayName.forSignalContact(
      nickname = "Nickname",
      systemName = "System Name",
      profileName = "Profile Name",
      username = "username.01",
      e164 = "+15551234567",
      email = "a@b.com"
    )

    assertThat(name).isEqualTo("Nickname")
  }

  @Test
  fun `signal contact prefers system name over profile name`() {
    val name = ContactDisplayName.forSignalContact(
      nickname = null,
      systemName = "System Name",
      profileName = "Profile Name",
      username = null,
      e164 = null,
      email = null
    )

    assertThat(name).isEqualTo("System Name")
  }

  @Test
  fun `signal contact falls through blanks`() {
    val name = ContactDisplayName.forSignalContact(
      nickname = "",
      systemName = "   ",
      profileName = null,
      username = "username.01",
      e164 = "+15551234567",
      email = null
    )

    assertThat(name).isEqualTo("username.01")
  }

  @Test
  fun `signal contact with nothing to show has no name`() {
    val name = ContactDisplayName.forSignalContact(null, null, null, null, null, null)

    assertThat(name).isNull()
  }

  @Test
  fun `system contact prefers nickname over the provider name`() {
    assertThat(ContactDisplayName.forSystemContact("Provider Name", "Nickname")).isEqualTo("Nickname")
    assertThat(ContactDisplayName.forSystemContact("Provider Name", null)).isEqualTo("Provider Name")
  }

  @Test
  fun `system contact with no name at all has no name`() {
    assertThat(ContactDisplayName.forSystemContact(null, null)).isNull()
  }

  @Test
  fun `a phonetic name is what a row is sorted by`() {
    assertThat(ContactDisplayName.collationNameFor("山田太郎", " やまだ たろう ", hasNickname = false)).isEqualTo("やまだ たろう")
  }

  @Test
  fun `a nickname is sorted by itself rather than the provider's phonetic name`() {
    assertThat(ContactDisplayName.collationNameFor("Taro", "やまだ たろう", hasNickname = true)).isEqualTo("Taro")
  }

  @Test
  fun `a blank phonetic name falls back to the display name`() {
    assertThat(ContactDisplayName.collationNameFor("山田太郎", "  ", hasNickname = false)).isEqualTo("山田太郎")
    assertThat(ContactDisplayName.collationNameFor("山田太郎", null, hasNickname = false)).isEqualTo("山田太郎")
  }

  @Test
  fun `a phonetic name in the search text lets a reading find a kanji name`() {
    val text = ContactDisplayName.searchTextOf("山田太郎", null, "やまだ たろう")
    val pattern = ContactDisplayName.searchPatternFor("やまだ").removeSurrounding("%").trimEnd('%')

    assertThat(text.contains(pattern)).isEqualTo(true)
  }

  @Test
  fun `fold lowercases and strips diacritics`() {
    assertThat(ContactDisplayName.normalize("Éric ÅKESSON")).isEqualTo("eric akesson")
  }

  @Test
  fun `search text is wrapped in spaces so word prefixes are matchable`() {
    assertThat(ContactDisplayName.searchTextOf("Alice Smith")).isEqualTo(" alice smith ")
  }

  @Test
  fun `search text merges every known name and dedupes`() {
    val text = ContactDisplayName.searchTextOf("Alice Smith", "Alice Smith", "Ali", null, "")

    assertThat(text).isEqualTo(" alice smith ali ")
  }

  @Test
  fun `search text collapses extra whitespace into single tokens`() {
    assertThat(ContactDisplayName.searchTextOf("  Alice   Smith  ")).isEqualTo(" alice smith ")
  }

  @Test
  fun `search text of nothing is still matchable without crashing`() {
    assertThat(ContactDisplayName.searchTextOf(null, "")).isEqualTo(" ")
  }

  @Test
  fun `name query becomes a word prefix pattern`() {
    assertThat(ContactDisplayName.searchPatternFor("ali")).isEqualTo("% ali%")
  }

  @Test
  fun `name query is folded so an unaccented query finds an accented name`() {
    assertThat(ContactDisplayName.searchPatternFor("ÉRIC")).isEqualTo("% eric%")
  }

  @Test
  fun `like wildcards typed by the user are escaped rather than treated as wildcards`() {
    assertThat(ContactDisplayName.searchPatternFor("100%")).isEqualTo("% 100\\%%")
    assertThat(ContactDisplayName.searchPatternFor("a_b")).isEqualTo("% a\\_b%")
    assertThat(ContactDisplayName.searchPatternFor("a%b")).isEqualTo("% a\\%b%")
    assertThat(ContactDisplayName.searchPatternFor("a\\b")).isEqualTo("% a\\\\b%")
  }

  @Test
  fun `numeric query matches anywhere so a partial number is findable`() {
    assertThat(ContactDisplayName.searchPatternFor("5551234")).isEqualTo("%5551234%")
    assertThat(ContactDisplayName.searchPatternFor("+1 (555) 123-4567")).isEqualTo("%15551234567%")
  }

  @Test
  fun `blank query is a word prefix pattern that matches every row`() {
    assertThat(ContactDisplayName.searchPatternFor("   ")).isEqualTo("% %")
  }
}
