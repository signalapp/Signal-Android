/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database.model

import android.app.Application
import android.text.Spanned
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.components.mention.MentionAnnotation
import org.thoughtcrime.securesms.mms.QuoteMissingState
import org.thoughtcrime.securesms.mms.QuoteModel
import org.thoughtcrime.securesms.mms.SlideDeck

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class QuoteTest {

  companion object {
    private val AUTHOR = RecipientId.from(1)
    private val MENTIONED = RecipientId.from(2)
    private val GROUP = RecipientId.from(3)
  }

  @Test
  fun `displayText is the provided text`() {
    val quote = createQuote(text = "Hello")

    assertThat(quote.displayText.toString()).isEqualTo("Hello")
  }

  @Test
  fun `displayText is empty when text is null`() {
    val quote = createQuote(text = null)

    assertThat(quote.displayText.toString()).isEqualTo("")
  }

  @Test
  fun `displayText has no mention annotations when there are no mentions`() {
    val quote = createQuote(text = "Hello")

    assertThat(MentionAnnotation.getMentionAnnotations(quote.displayText as Spanned)).hasSize(0)
  }

  @Test
  fun `displayText is annotated with mentions`() {
    val mention = Mention(MENTIONED, 6, 5)
    val quote = createQuote(text = "Hello @name", mentions = listOf(mention))

    assertThat(MentionAnnotation.getMentionsFromAnnotations(quote.displayText)).isEqualTo(listOf(mention))
  }

  @Test
  fun `constructor values are exposed unchanged`() {
    val attachment = SlideDeck()
    val quote = Quote(1000L, AUTHOR, "Hello", QuoteMissingState.Original, attachment, emptyList(), QuoteModel.Type.POLL)

    assertThat(quote.id).isEqualTo(1000L)
    assertThat(quote.author).isEqualTo(AUTHOR)
    assertThat(quote.isOriginalMissing).isTrue()
    assertThat(quote.attachment).isSameInstanceAs(attachment)
    assertThat(quote.quoteType).isEqualTo(QuoteModel.Type.POLL)
  }

  @Test
  fun `withAttachment replaces the attachment and keeps everything else`() {
    val original = createQuote(text = "Hello @name", mentions = listOf(Mention(MENTIONED, 6, 5)))
    val updatedAttachment = SlideDeck()

    val updated = original.withAttachment(updatedAttachment)

    assertThat(updated.attachment).isSameInstanceAs(updatedAttachment)
    assertThat(updated.id).isEqualTo(original.id)
    assertThat(updated.author).isEqualTo(original.author)
    assertThat(updated.displayText.toString()).isEqualTo("Hello @name")
    assertThat(updated.isOriginalMissing).isFalse()
    assertThat(updated.quoteType).isEqualTo(original.quoteType)
  }

  @Test
  fun `groupRecipientId defaults to null`() {
    val quote = createQuote()

    assertThat(quote.groupRecipientId).isNull()
  }

  @Test
  fun `withAttachment keeps the groupRecipientId`() {
    val original = createQuote(groupRecipientId = GROUP)

    val updated = original.withAttachment(SlideDeck())

    assertThat(updated.groupRecipientId).isEqualTo(GROUP)
  }

  @Test
  fun `None is missing neither the original nor the group`() {
    val quote = createQuote(missingState = QuoteMissingState.None)

    assertThat(quote.isOriginalMissing).isFalse()
    assertThat(quote.isGroupMissing).isFalse()
  }

  @Test
  fun `Original is missing only the original`() {
    val quote = createQuote(missingState = QuoteMissingState.Original)

    assertThat(quote.isOriginalMissing).isTrue()
    assertThat(quote.isGroupMissing).isFalse()
  }

  @Test
  fun `OriginalAndGroup is missing both the original and the group`() {
    val quote = createQuote(missingState = QuoteMissingState.OriginalAndGroup)

    assertThat(quote.isOriginalMissing).isTrue()
    assertThat(quote.isGroupMissing).isTrue()
  }

  @Test
  fun `withAttachment keeps the missing state`() {
    val original = createQuote(missingState = QuoteMissingState.OriginalAndGroup)

    val updated = original.withAttachment(SlideDeck())

    assertThat(updated.missingState).isEqualTo(QuoteMissingState.OriginalAndGroup)
  }

  private fun createQuote(
    text: CharSequence? = "Hello",
    mentions: List<Mention> = emptyList(),
    groupRecipientId: RecipientId? = null,
    missingState: QuoteMissingState = QuoteMissingState.None
  ): Quote {
    return Quote(1000L, AUTHOR, text, missingState, SlideDeck(), mentions, QuoteModel.Type.NORMAL, groupRecipientId)
  }
}
