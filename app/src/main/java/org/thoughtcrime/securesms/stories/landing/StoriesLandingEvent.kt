/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.stories.landing

import org.signal.core.models.recipients.RecipientId

/**
 * Reminder that these events are logged, so don't include anything sensitive in the toString.
 */
sealed interface StoriesLandingEvent {

  /** The screen came back to the foreground. */
  data object ScreenResumed : StoriesLandingEvent

  /** The user typed in the main toolbar's search field, or closed it (an empty query). */
  data class SearchQueryChanged(val query: String) : StoriesLandingEvent {
    override fun toString(): String = "SearchQueryChanged(length=${query.length})"
  }

  /** The user tapped a story row. */
  data class StoryClicked(val recipientId: RecipientId) : StoriesLandingEvent

  /** The user long-pressed a story row. */
  data class StoryLongClicked(val recipientId: RecipientId) : StoriesLandingEvent

  /** The row's context menu was dismissed without choosing anything. */
  data object ContextMenuDismissed : StoriesLandingEvent

  /** The user tapped the "add to My Stories" row, or the avatar on their own story's row. */
  data object AddStoryClicked : StoriesLandingEvent

  /** The user tapped the "Hidden stories" header. */
  data object HiddenStoriesHeaderClicked : StoriesLandingEvent

  /** The user chose "Hide story" from a row's context menu. */
  data class HideStoryClicked(val recipientId: RecipientId) : StoriesLandingEvent

  /** The user confirmed hiding a story in the dialog. */
  data object HideStoryConfirmed : StoriesLandingEvent

  /** The user chose "Unhide story" from a row's context menu. */
  data class UnhideStoryClicked(val recipientId: RecipientId) : StoriesLandingEvent

  /** The user chose "Forward" from a row's context menu. */
  data class ForwardStoryClicked(val recipientId: RecipientId) : StoriesLandingEvent

  /** The user chose "Share" from a row's context menu. */
  data class ShareStoryClicked(val recipientId: RecipientId) : StoriesLandingEvent

  /** The user chose "Delete" from a row's context menu. */
  data class DeleteStoryClicked(val recipientId: RecipientId) : StoriesLandingEvent

  /** The user chose "Save" from a row's context menu. */
  data class SaveStoryClicked(val recipientId: RecipientId) : StoriesLandingEvent

  /** The user chose "Go to chat" from a row's context menu. */
  data class GoToChatClicked(val recipientId: RecipientId) : StoriesLandingEvent

  /** The user chose "Info" from a row's context menu. */
  data class InfoClicked(val recipientId: RecipientId) : StoriesLandingEvent

  /** The user confirmed resending a failed story in the dialog. */
  data object ResendConfirmed : StoriesLandingEvent

  /** Dismisses whatever is in [StoriesLandingState.dialog]. */
  data object DialogDismissed : StoriesLandingEvent
}
