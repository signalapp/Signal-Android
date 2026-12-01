/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.contacts.index

import android.icu.text.AlphabeticIndex
import android.os.Build
import android.os.LocaleList
import androidx.annotation.RequiresApi
import java.text.Collator
import java.util.Locale
import android.icu.text.Collator as IcuCollator

/**
 * Sort keys and sections drawn from one collation, so every section is one unbroken run of the sorted
 * list. Not thread safe, so use one instance per index build.
 */
class ContactCollation(locales: List<Locale> = defaultLocales()) {

  companion object {
    private fun defaultLocales(): List<Locale> {
      return if (Build.VERSION.SDK_INT >= 24) {
        val list = LocaleList.getDefault()
        List(list.size()) { list[it] }
      } else {
        listOf(Locale.getDefault())
      }
    }
  }

  private val strategy: Strategy = if (Build.VERSION.SDK_INT >= 24) IcuStrategy(locales) else FirstLetterStrategy(locales.first())

  fun sortKeyOf(displayName: String): ByteArray {
    return strategy.sortKeyOf(displayName)
  }

  /** A name that is only a company, email, or phone number goes to "#" unless a nickname overrides it. */
  fun sectionFor(displayName: String, hasPersonalName: Boolean, hasNickname: Boolean): String {
    if (!hasPersonalName && !hasNickname) {
      return ContactDisplayName.SECTION_OTHER
    }

    val trimmed = displayName.trim()
    if (trimmed.isEmpty()) {
      return ContactDisplayName.SECTION_OTHER
    }

    return strategy.sectionOf(trimmed)
  }

  private interface Strategy {
    fun sortKeyOf(displayName: String): ByteArray
    fun sectionOf(displayName: String): String
  }

  @RequiresApi(24)
  private class IcuStrategy(locales: List<Locale>) : Strategy {

    private val index: AlphabeticIndex.ImmutableIndex<Any>
    private val collator: IcuCollator

    init {
      val builder = AlphabeticIndex<Any>(locales.first())
        .addLabels(*(locales.drop(1) + Locale.ENGLISH).toTypedArray())

      collator = builder.collator.cloneAsThawed().apply { strength = IcuCollator.PRIMARY }
      index = builder.buildImmutableIndex()
    }

    override fun sortKeyOf(displayName: String): ByteArray {
      return collator.getCollationKey(displayName).toByteArray()
    }

    override fun sectionOf(displayName: String): String {
      val bucket = index.getBucket(index.getBucketIndex(displayName))

      return when (bucket.labelType) {
        AlphabeticIndex.Bucket.LabelType.NORMAL -> bucket.label
        AlphabeticIndex.Bucket.LabelType.UNDERFLOW -> ContactDisplayName.SECTION_OTHER
        else -> ContactDisplayName.SECTION_OTHER_LETTERS
      }
    }
  }

  private class FirstLetterStrategy(locale: Locale) : Strategy {

    private val collator: Collator = Collator.getInstance(locale).apply { strength = Collator.PRIMARY }

    override fun sortKeyOf(displayName: String): ByteArray {
      return collator.getCollationKey(displayName).toByteArray()
    }

    override fun sectionOf(displayName: String): String {
      val first = ContactDisplayName.normalize(displayName).firstOrNull() ?: return ContactDisplayName.SECTION_OTHER

      return if (first.isLetter()) first.uppercaseChar().toString() else ContactDisplayName.SECTION_OTHER
    }
  }
}
