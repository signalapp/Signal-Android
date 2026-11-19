/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.main

import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.split.ListDetailBackStack
import org.signal.core.ui.compose.split.ListNavKey
import org.signal.core.ui.compose.split.detailLocation
import org.signal.core.ui.compose.split.listLocation
import org.thoughtcrime.securesms.calls.log.CallLogRow

/**
 * The list currently being displayed.
 */
val ListDetailBackStack.listLocation: MainListRoute
  get() = listLocation<MainListRoute>()

/**
 * The detail content displayed above the current list, or null when the list is showing on its own.
 */
val ListDetailBackStack.detailLocation: MainDetailRoute?
  get() = detailLocation<MainDetailRoute>()

/**
 * The recipient that keys the displayed detail stack: the top-most conversation, or the bottom-most detail
 * entry that has a recipient when no conversation is open. Screens stacked above it, such as another
 * recipient's settings, belong to that stack rather than starting their own.
 */
val ListDetailBackStack.activeRecipientId: RecipientId?
  get() {
    return activeConversation?.conversationArgs?.recipientId
      ?: takeLastWhile { it !is ListNavKey }.firstNotNullOfOrNull { (it as? MainDetailRoute.Chats)?.controllerKey }
  }

/**
 * The chat displayed by the detail stack: the top-most conversation, beneath any sub-screens stacked above it, or
 * null when the detail stack shows no chat.
 */
val ListDetailBackStack.activeConversation: MainDetailRoute.Conversation?
  get() = takeLastWhile { it !is ListNavKey }.lastOrNull { it is MainDetailRoute.Conversation } as? MainDetailRoute.Conversation

/**
 * The call whose content is displayed by the topmost entry that has one.
 */
val ListDetailBackStack.activeCallId: CallLogRow.Id?
  get() = asReversed().firstNotNullOfOrNull {
    when (it) {
      is MainDetailRoute.Calls -> it.controllerKey
      is MainDetailRoute.CallLinkDetails -> it.controllerKey
      else -> null
    }
  }
