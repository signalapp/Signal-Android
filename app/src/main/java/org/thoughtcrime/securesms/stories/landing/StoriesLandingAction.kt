/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.stories.landing

import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.conversation.ConversationMessage
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.stories.StoryViewerArgs

/**
 * One-shot side effects that need the Activity, the fragment manager, or the main navigation, and therefore have to be
 * carried out by the host.
 *
 * Actions are logged, so be sure `toString()` contains nothing sensitive.
 */
sealed interface StoriesLandingAction {

  /** Open the story viewer, transitioning from the thumbnail of [recipientId]'s row. */
  data class OpenStoryViewer(val recipientId: RecipientId, val args: StoryViewerArgs) : StoriesLandingAction {
    override fun toString(): String = "OpenStoryViewer(recipientId=$recipientId)"
  }

  /** Open the user's own stories. */
  data object OpenMyStories : StoriesLandingAction

  /** Open the camera to post a new story. */
  data object OpenStoryCapture : StoriesLandingAction

  /** Open the conversation with [recipientId]. */
  data class OpenConversation(val recipientId: RecipientId) : StoriesLandingAction

  /** A story partially failed to send because of a safety number change. */
  data class ShowSafetyNumberChange(val record: MessageRecord) : StoriesLandingAction {
    override fun toString(): String = "ShowSafetyNumberChange(messageId=${record.id})"
  }

  data class ForwardStory(val message: ConversationMessage) : StoriesLandingAction {
    override fun toString(): String = "ForwardStory(messageId=${message.messageRecord.id})"
  }

  data class ShareStory(val record: MmsMessageRecord) : StoriesLandingAction {
    override fun toString(): String = "ShareStory(messageId=${record.id})"
  }

  /** Confirms with the user and deletes the story. */
  data class DeleteStory(val record: MessageRecord) : StoriesLandingAction {
    override fun toString(): String = "DeleteStory(messageId=${record.id})"
  }

  data class SaveStory(val record: MessageRecord) : StoriesLandingAction {
    override fun toString(): String = "SaveStory(messageId=${record.id})"
  }

  /** Tell the user their story was hidden. Shown in the main chrome, which outlives this screen. */
  data object ShowStoryHidden : StoriesLandingAction
}
