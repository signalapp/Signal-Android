package org.thoughtcrime.securesms.conversation

import org.signal.core.models.ServiceId
import org.thoughtcrime.securesms.recipients.Recipient

/**
 * Represents metadata about a conversation.
 */
data class ConversationData(
  val threadRecipient: Recipient,
  val threadId: Long,
  val firstUnreadId: Long,
  val firstUnreadPosition: Int,
  val lastScrolledPosition: Int,
  val jumpToPosition: Int,
  val threadSize: Int,
  val messageRequestData: MessageRequestData,
  @get:JvmName("showUniversalExpireTimerMessage") val showUniversalExpireTimerMessage: Boolean,
  val unreadCount: Int,
  val groupMemberAcis: List<ServiceId>
) {

  fun shouldJumpToMessage(): Boolean {
    return jumpToPosition >= 0
  }

  fun shouldScrollToFirstUnread(): Boolean {
    return firstUnreadPosition in 1..MAX_INITIAL_SCROLL_POSITION
  }

  fun getStartPosition(): Int {
    return when {
      shouldJumpToMessage() -> jumpToPosition
      messageRequestData.isMessageRequestAccepted && shouldScrollToFirstUnread() -> firstUnreadPosition
      // Fallback for very large unread backlogs (or a very deep last-scrolled
      // position): opening at that depth means deep-offset paging through
      // thousands of rows before anything renders, which can leave the
      // conversation on a blank screen for minutes. Open at the newest
      // messages instead; the unread divider is still anchored by
      // firstUnreadId when the user scrolls up to it.
      messageRequestData.isMessageRequestAccepted && firstUnreadPosition > MAX_INITIAL_SCROLL_POSITION -> 0
      messageRequestData.isMessageRequestAccepted && lastScrolledPosition <= MAX_INITIAL_SCROLL_POSITION -> lastScrolledPosition
      messageRequestData.isMessageRequestAccepted -> 0
      else -> threadSize
    }
  }

  companion object {
    /**
     * Deepest initial scroll position (in messages from the newest) we are
     * willing to page to when opening a conversation. The conversation page
     * size is 25, so this is ten pages of history; beyond it we fall back to
     * opening at the newest messages.
     */
    const val MAX_INITIAL_SCROLL_POSITION = 250
  }

  data class MessageRequestData @JvmOverloads constructor(
    val isMessageRequestAccepted: Boolean,
    val isHidden: Boolean,
    private val groupsInCommon: Boolean = false,
    val isGroup: Boolean = false
  ) {

    fun includeWarningUpdateMessage(): Boolean {
      return !isMessageRequestAccepted && !groupsInCommon && !isHidden
    }
  }
}
