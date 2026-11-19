package org.thoughtcrime.securesms.mms

import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.attachments.Attachment
import org.thoughtcrime.securesms.database.model.Mention
import org.thoughtcrime.securesms.database.model.databaseprotos.BodyRangeList
import org.whispersystems.signalservice.api.messages.SignalServiceDataMessage
import org.whispersystems.signalservice.internal.push.DataMessage

class QuoteModel @JvmOverloads constructor(
  val id: Long,
  val author: RecipientId,
  val text: String,
  val missingState: QuoteMissingState,
  val attachment: Attachment?,
  mentions: List<Mention>?,
  val type: Type,
  val bodyRanges: BodyRangeList?,
  val groupRecipientId: RecipientId? = null
) {
  val mentions: List<Mention>

  val isOriginalMissing: Boolean
    get() = missingState != QuoteMissingState.None

  val isGroupMissing: Boolean
    get() = missingState == QuoteMissingState.OriginalAndGroup

  init {
    this.mentions = mentions ?: emptyList()
  }

  enum class Type(val code: Int, val dataMessageType: SignalServiceDataMessage.Quote.Type) {

    NORMAL(0, SignalServiceDataMessage.Quote.Type.NORMAL),
    GIFT_BADGE(1, SignalServiceDataMessage.Quote.Type.GIFT_BADGE),
    POLL(2, SignalServiceDataMessage.Quote.Type.POLL);

    companion object {
      @JvmStatic
      fun fromCode(code: Int): Type {
        for (value in entries) {
          if (value.code == code) {
            return value
          }
        }
        throw IllegalArgumentException("Invalid code: $code")
      }

      @JvmStatic
      fun fromDataMessageType(dataMessageType: SignalServiceDataMessage.Quote.Type): Type {
        for (value in entries) {
          if (value.dataMessageType === dataMessageType) {
            return value
          }
        }
        return NORMAL
      }

      fun fromProto(type: DataMessage.Quote.Type?): Type {
        return when (type) {
          DataMessage.Quote.Type.NORMAL -> NORMAL
          DataMessage.Quote.Type.GIFT_BADGE -> GIFT_BADGE
          DataMessage.Quote.Type.POLL -> POLL
          null -> NORMAL
        }
      }
    }
  }
}
