package org.thoughtcrime.securesms.database.model

import android.text.SpannableString
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.Util
import org.thoughtcrime.securesms.components.mention.MentionAnnotation
import org.thoughtcrime.securesms.mms.QuoteMissingState
import org.thoughtcrime.securesms.mms.QuoteModel
import org.thoughtcrime.securesms.mms.SlideDeck

class Quote(
  val id: Long,
  val author: RecipientId,
  text: CharSequence?,
  val missingState: QuoteMissingState,
  val attachment: SlideDeck,
  private val mentions: List<Mention>,
  val quoteType: QuoteModel.Type,
  /** The group the quoted message came from, when it was quoted into a different chat. */
  val groupRecipientId: RecipientId? = null
) {

  val isOriginalMissing: Boolean
    get() = missingState != QuoteMissingState.None

  val isGroupMissing: Boolean
    get() = missingState == QuoteMissingState.OriginalAndGroup

  val displayText: CharSequence? = SpannableString.valueOf(Util.emptyIfNull(text)).also {
    MentionAnnotation.setMentionAnnotations(it, mentions)
  }

  fun withAttachment(updatedAttachment: SlideDeck): Quote {
    return Quote(id, author, displayText, missingState, updatedAttachment, mentions, quoteType, groupRecipientId)
  }
}
