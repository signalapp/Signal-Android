/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.contacts.index

import android.app.Application
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class ContactCollationTest {

  private val english = ContactCollation(listOf(Locale.US))

  @Test
  fun `section is the uppercased first letter`() {
    assertThat(english.section("alice")).isEqualTo("A")
    assertThat(english.section("Bob")).isEqualTo("B")
  }

  @Test
  fun `section folds accents so accented names are not stranded`() {
    assertThat(english.section("Éric")).isEqualTo("E")
    assertThat(english.section("Ólafur")).isEqualTo("O")
  }

  @Test
  fun `section is other for names that do not start with a letter`() {
    assertThat(english.section("+15551234567")).isEqualTo(ContactDisplayName.SECTION_OTHER)
    assertThat(english.section("911")).isEqualTo(ContactDisplayName.SECTION_OTHER)
    assertThat(english.section("")).isEqualTo(ContactDisplayName.SECTION_OTHER)
  }

  @Test
  fun `section ignores leading whitespace`() {
    assertThat(english.section("   Zoe")).isEqualTo("Z")
  }

  @Test
  fun `a name standing in for a personal name is sectioned as other`() {
    assertThat(english.sectionFor("Pacific Plumbing", hasPersonalName = false, hasNickname = false)).isEqualTo(ContactDisplayName.SECTION_OTHER)
    assertThat(english.sectionFor("paige@signal.org", hasPersonalName = false, hasNickname = false)).isEqualTo(ContactDisplayName.SECTION_OTHER)
  }

  @Test
  fun `a nicknamed entry is sectioned under the nickname even without a personal name`() {
    assertThat(english.sectionFor("Plumber Dave", hasPersonalName = false, hasNickname = true)).isEqualTo("P")
  }

  @Test
  fun `japanese groups hiragana, katakana, and small kana into one gojuon row`() {
    val japanese = ContactCollation(listOf(Locale.JAPAN))

    assertThat(japanese.section("あいこ")).isEqualTo("あ")
    assertThat(japanese.section("アキラ")).isEqualTo("あ")
    assertThat(japanese.section("ぁゆみ")).isEqualTo("あ")
    assertThat(japanese.section("カナ")).isEqualTo("か")
    assertThat(japanese.section("ごろう")).isEqualTo("か")
  }

  @Test
  fun `kanji with no reading go to the other letters section rather than with numbers`() {
    val japanese = ContactCollation(listOf(Locale.JAPAN))

    assertThat(japanese.section("山田太郎")).isEqualTo(ContactDisplayName.SECTION_OTHER_LETTERS)
    assertThat(japanese.section("090-1234-5678")).isEqualTo(ContactDisplayName.SECTION_OTHER)
  }

  @Test
  fun `kanji with a phonetic reading are sectioned by the reading`() {
    val japanese = ContactCollation(listOf(Locale.JAPAN))
    val collationName = ContactDisplayName.collationNameFor("山田太郎", "やまだ たろう", hasNickname = false)

    assertThat(japanese.section(collationName)).isEqualTo("や")
  }

  @Test
  fun `a script no system language covers goes to the other letters section`() {
    assertThat(english.section("Борис")).isEqualTo(ContactDisplayName.SECTION_OTHER_LETTERS)
  }

  @Test
  fun `latin names still get latin sections in a non latin locale`() {
    assertThat(ContactCollation(listOf(Locale.JAPAN)).section("Bob")).isEqualTo("B")
  }

  @Test
  fun `swedish letters after z get their own sections`() {
    val swedish = ContactCollation(listOf(Locale.forLanguageTag("sv-SE")))

    assertThat(swedish.section("Olsson")).isEqualTo("O")
    assertThat(swedish.section("Öberg")).isEqualTo("Ö")
    assertThat(swedish.section("Åsa")).isEqualTo("Å")
  }

  @Test
  fun `czech ch is its own section`() {
    val czech = ContactCollation(listOf(Locale.forLanguageTag("cs-CZ")))

    assertThat(czech.section("Cibulka")).isEqualTo("C")
    assertThat(czech.section("Chalupa")).isEqualTo("CH")
  }

  @Test
  fun `korean names are sectioned by initial consonant`() {
    assertThat(ContactCollation(listOf(Locale.KOREA)).section("김민수")).isEqualTo("ㄱ")
  }

  @Test
  fun `a secondary system language contributes its sections`() {
    val collation = ContactCollation(listOf(Locale.US, Locale.forLanguageTag("ru-RU")))

    assertThat(collation.section("Борис")).isEqualTo("Б")
  }

  @Test
  fun `every section is one unbroken run of the sorted list`() {
    val names = listOf(
      "あいこ", "アキラ", "あさみ", "ぁゆみ", "カナ", "かずき", "ごろう", "山田", "田中",
      "Olsson", "Öberg", "Oscar", "Åsa", "Aaron", "Ærø", "Ørjan", "Zoe",
      "Cibulka", "Chalupa", "Hana", "Ivan", "Éric", "Eve",
      "김민수", "가영", "나래", "王伟", "李娜", "Борис", "Анна",
      "911", "+15551234567", "@handle"
    )

    val locales = listOf("en-US", "ja-JP", "sv-SE", "da-DK", "nb-NO", "cs-CZ", "de-DE", "zh-CN", "zh-TW", "ko-KR", "ru-RU")

    for (tag in locales) {
      val collation = ContactCollation(listOf(Locale.forLanguageTag(tag)))

      val sections = names
        .map { Triple(collation.section(it), collation.sortKeyOf(it), it) }
        .sortedWith { a, b ->
          compareValues(ContactDisplayName.sortRankOf(a.first), ContactDisplayName.sortRankOf(b.first)).takeIf { it != 0 }
            ?: compare(a.second, b.second).takeIf { it != 0 }
            ?: a.third.compareTo(b.third)
        }
        .map { it.first }

      val runs = sections.zipWithNext().count { (a, b) -> a != b } + 1
      assertThat(runs == sections.distinct().size, "$tag: $sections").isTrue()
    }
  }

  @Test
  fun `sort keys order names case and accent insensitively`() {
    assertThat(compare(english.sortKeyOf("alice"), english.sortKeyOf("ALICE"))).isEqualTo(0)
    assertThat(compare(english.sortKeyOf("alice"), english.sortKeyOf("Bob")) < 0).isTrue()
  }

  @Test
  fun `sort keys put accented names next to their unaccented form rather than after z`() {
    assertThat(compare(english.sortKeyOf("Eric"), english.sortKeyOf("Éric"))).isEqualTo(0)
    assertThat(compare(english.sortKeyOf("Éric"), english.sortKeyOf("Zoe")) < 0).isTrue()
  }

  private fun ContactCollation.section(name: String): String {
    return sectionFor(name, hasPersonalName = true, hasNickname = false)
  }

  /** Mirrors SQLite's blob comparison, which is a memcmp over the stored bytes. */
  private fun compare(left: ByteArray, right: ByteArray): Int {
    for (i in 0 until minOf(left.size, right.size)) {
      val diff = (left[i].toInt() and 0xFF) - (right[i].toInt() and 0xFF)
      if (diff != 0) {
        return diff
      }
    }
    return left.size - right.size
  }
}
