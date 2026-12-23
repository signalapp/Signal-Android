/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.stories.landing

import android.net.Uri
import org.signal.blurhash.BlurHash
import org.signal.core.models.badges.Badge
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.database.model.StoryViewState
import org.thoughtcrime.securesms.stories.StoryTextPostModel

/**
 * Everything [StoriesLandingScreen] needs to render.
 */
data class StoriesLandingState(
  val stories: List<StoryRow> = emptyList(),
  val selfRecipientId: RecipientId = RecipientId.UNKNOWN,
  val isLoaded: Boolean = false,
  val isHiddenContentVisible: Boolean = false,
  val searchQuery: String = "",
  val contextMenuRecipientId: RecipientId? = null,
  val dialog: Dialog = Dialog.None
) {

  /** The "add to My Stories" row stands in for the user's own story until they've posted one. */
  val displayMyStoryItem: Boolean
    get() = isLoaded && stories.none { it.kind == StoryRow.Kind.MY_STORY }

  val hasNoStories: Boolean
    get() = isLoaded && stories.isEmpty()

  val visibleStories: List<StoryRow>
    get() = matchingStories.filterNot { it.isHidden }

  val hiddenStories: List<StoryRow>
    get() = matchingStories.filter { it.isHidden }

  private val matchingStories: List<StoryRow>
    get() = if (searchQuery.isEmpty()) {
      stories
    } else {
      stories.filter { it.name.contains(searchQuery, ignoreCase = true) || it.senderName.contains(searchQuery, ignoreCase = true) }
    }

  override fun toString(): String {
    return "StoriesLandingState(stories=${stories.size}, isLoaded=$isLoaded, isHiddenContentVisible=$isHiddenContentVisible, searchQueryLength=${searchQuery.length}, contextMenuRecipientId=$contextMenuRecipientId, dialog=$dialog)"
  }

  /**
   * One recipient's stories, represented by their newest unviewed (or newest) story.
   */
  data class StoryRow(
    val recipientId: RecipientId,
    val avatarRecipientId: RecipientId,
    val name: String,
    val shortName: String,
    val senderName: String,
    val badge: Badge?,
    val kind: Kind,
    val viewState: StoryViewState,
    val isHidden: Boolean,
    val hasReplies: Boolean,
    val hasRepliesFromSelf: Boolean,
    val sendingCount: Long,
    val failureCount: Long,
    val primaryStory: Story,
    val secondaryThumbnail: Thumbnail?
  ) {

    val status: Status
      get() = when {
        sendingCount > 0 || (primaryStory.isOutgoing && primaryStory.isPending) -> Status.Sending(count = sendingCount, hasFailures = failureCount > 0)
        failureCount > 0 || (primaryStory.isOutgoing && primaryStory.isFailed) -> Status.Failed(isPartial = primaryStory.isIdentityMismatchFailure)
        else -> Status.Sent(primaryStory.dateSent)
      }

    val showReplyIcon: Boolean
      get() = (hasReplies || hasRepliesFromSelf) && kind != Kind.MY_STORY

    val canShowContextMenu: Boolean
      get() = kind != Kind.MY_STORY

    val canToggleHidden: Boolean
      get() = !primaryStory.isOutgoing || kind == Kind.GROUP

    val canManageOwnStory: Boolean
      get() = primaryStory.isOutgoing

    val canGoToChat: Boolean
      get() = (kind == Kind.GROUP || !primaryStory.isOutgoing) && kind != Kind.RELEASE_NOTES

    override fun toString(): String {
      return "StoryRow(recipientId=$recipientId, kind=$kind, viewState=$viewState, isHidden=$isHidden, sendingCount=$sendingCount, failureCount=$failureCount, primaryStory=$primaryStory)"
    }

    enum class Kind {
      MY_STORY,
      GROUP,
      RELEASE_NOTES,
      INDIVIDUAL
    }
  }

  data class Story(
    val messageId: Long,
    val dateSent: Long,
    val thumbnail: Thumbnail?,
    val isOutgoing: Boolean,
    val isPending: Boolean,
    val isFailed: Boolean,
    val isIdentityMismatchFailure: Boolean
  ) {
    override fun toString(): String {
      return "Story(messageId=$messageId, isOutgoing=$isOutgoing, isPending=$isPending, isFailed=$isFailed, isIdentityMismatchFailure=$isIdentityMismatchFailure)"
    }
  }

  sealed interface Thumbnail {
    data class Text(val model: StoryTextPostModel) : Thumbnail
    data class Media(val uri: Uri?, val blur: BlurHash?) : Thumbnail
  }

  sealed interface Status {
    data class Sending(val count: Long, val hasFailures: Boolean) : Status
    data class Failed(val isPartial: Boolean) : Status
    data class Sent(val dateSent: Long) : Status
  }

  /** Whichever dialog the screen is showing, if any. */
  sealed interface Dialog {
    data object None : Dialog

    /** Confirms hiding [recipientId]'s stories. */
    data class ConfirmHide(val recipientId: RecipientId, val name: String) : Dialog {
      override fun toString(): String = "ConfirmHide(recipientId=$recipientId)"
    }

    /** Offers to resend [messageId], an outgoing story that failed to send. */
    data class ConfirmResend(val messageId: Long) : Dialog
  }
}
