/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.fonts.SignalSymbols
import org.signal.uicomponents.styledtext.StyledString

object ChatListTestData {

  fun thread(
    id: Long,
    title: String = "Chat $id",
    snippet: ChatListSnippet = ChatListSnippet(text = StyledString("Message $id")),
    isSelf: Boolean = false,
    date: Long = 1_700_000_000_000L,
    unreadCount: Int = 0,
    isForcedUnread: Boolean = false,
    distributionType: Int = 2,
    showUnreadMention: Boolean = false,
    deliveryStatus: ChatListRow.DeliveryStatus = ChatListRow.DeliveryStatus.NONE,
    hasFailedAlert: Boolean = false,
    isMuted: Boolean = false,
    isVerified: Boolean = false,
    showPin: Boolean = false,
    isArchived: Boolean = false,
    isPushGroup: Boolean = false,
    isPushV2Group: Boolean = false,
    isIndividual: Boolean = true,
    isActiveGroup: Boolean = false,
    isPinned: Boolean = false
  ): ChatListRow.Thread {
    return ChatListRow.Thread(
      threadId = id,
      recipientId = RecipientId.from(id + 1000),
      title = title,
      isSelf = isSelf,
      isPushGroup = isPushGroup,
      isPushV2Group = isPushV2Group,
      isIndividual = isIndividual,
      isActiveGroup = isActiveGroup,
      isPinned = isPinned,
      snippet = snippet,
      date = date,
      isRead = unreadCount == 0 && !isForcedUnread,
      unreadCount = unreadCount,
      distributionType = distributionType,
      showUnreadCount = unreadCount > 0 || isForcedUnread,
      showUnreadMention = showUnreadMention,
      deliveryStatus = deliveryStatus,
      hasFailedAlert = hasFailedAlert,
      isMuted = isMuted,
      isVerified = isVerified,
      showPin = showPin,
      isArchived = isArchived
    )
  }

  fun snippet(text: String, glyph: SignalSymbols.Glyph? = null, sender: String? = null): ChatListSnippet {
    return ChatListSnippet(text = StyledString(text), glyph = glyph, sender = sender)
  }
}
