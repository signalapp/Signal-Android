/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.stories.landing

import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.database.model.StoryViewState
import org.thoughtcrime.securesms.stories.landing.StoriesLandingState.StoryRow

object StoriesLandingTestData {

  val SELF: RecipientId = RecipientId.from(100)

  fun row(
    id: Long,
    name: String = "Recipient $id",
    kind: StoryRow.Kind = StoryRow.Kind.INDIVIDUAL,
    viewState: StoryViewState = StoryViewState.VIEWED,
    isHidden: Boolean = false,
    hasReplies: Boolean = false,
    sendingCount: Long = 0,
    failureCount: Long = 0,
    isOutgoing: Boolean = kind == StoryRow.Kind.MY_STORY,
    isFailed: Boolean = false,
    isIdentityMismatchFailure: Boolean = false,
    dateSent: Long = System.currentTimeMillis() - 60_000
  ): StoryRow {
    return StoryRow(
      recipientId = RecipientId.from(id),
      avatarRecipientId = if (kind == StoryRow.Kind.MY_STORY) SELF else RecipientId.from(id),
      name = name,
      shortName = name.substringBefore(' '),
      senderName = name,
      badge = null,
      kind = kind,
      viewState = viewState,
      isHidden = isHidden,
      hasReplies = hasReplies,
      hasRepliesFromSelf = false,
      sendingCount = sendingCount,
      failureCount = failureCount,
      primaryStory = StoriesLandingState.Story(
        messageId = id * 10,
        dateSent = dateSent,
        thumbnail = null,
        isOutgoing = isOutgoing,
        isPending = false,
        isFailed = isFailed,
        isIdentityMismatchFailure = isIdentityMismatchFailure
      ),
      secondaryThumbnail = null
    )
  }
}
