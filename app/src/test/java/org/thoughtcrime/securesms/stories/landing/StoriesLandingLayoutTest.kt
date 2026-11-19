/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.stories.landing

import androidx.test.core.app.ApplicationProvider
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.SignalLayoutStressTest
import org.signal.emoji.EmojiDependenciesRule
import org.thoughtcrime.securesms.database.model.StoryViewState
import org.thoughtcrime.securesms.stories.landing.StoriesLandingState.StoryRow
import org.thoughtcrime.securesms.stories.landing.StoriesLandingTestData.row
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule
import org.thoughtcrime.securesms.testutil.SignalStoreRule

class StoriesLandingLayoutTest : SignalLayoutStressTest() {

  /**
   * Rows draw their avatars with AvatarImageView, which reads the recipient cache out of AppDependencies and chat colors
   * out of SignalStore, and render names with Emojifier.
   */
  @get:Rule
  val dependencies: RuleChain = RuleChain
    .outerRule(MockAppDependenciesRule())
    .around(SignalStoreRule())
    .around(EmojiDependenciesRule(ApplicationProvider.getApplicationContext()))

  private val populated = StoriesLandingState(
    isLoaded = true,
    isHiddenContentVisible = true,
    selfRecipientId = StoriesLandingTestData.SELF,
    stories = listOf(
      row(1, kind = StoryRow.Kind.MY_STORY, sendingCount = 12, failureCount = 3),
      row(2, name = "Signal", kind = StoryRow.Kind.RELEASE_NOTES, viewState = StoryViewState.UNVIEWED),
      row(3, name = "Weekend hiking crew and assorted friends from the climbing gym", kind = StoryRow.Kind.GROUP, hasReplies = true),
      row(4, name = "Alexandria Montgomery-Fitzgerald", isOutgoing = true, isFailed = true, isIdentityMismatchFailure = true),
      row(5, name = "Bartholomew Featherstonehaugh", isHidden = true, dateSent = System.currentTimeMillis() - 3 * 24 * 60 * 60 * 1000L)
    )
  )

  @Test
  fun `empty`() = assertPassesLayoutChecks {
    StoriesLandingScreen(state = StoriesLandingState(isLoaded = true, selfRecipientId = StoriesLandingTestData.SELF), onEvent = {})
  }

  @Test
  fun `populated`() = assertPassesLayoutChecks(ignoreTags = setOf(StoriesLandingTestTags.STORY_NAME)) {
    StoriesLandingScreen(state = populated, onEvent = {})
  }

  @Test
  fun `context menu open`() = assertPassesLayoutChecks(ignoreTags = setOf(StoriesLandingTestTags.STORY_NAME)) {
    StoriesLandingScreen(state = populated.copy(contextMenuRecipientId = RecipientId.from(3)), onEvent = {})
  }

  @Test
  fun `confirming hide`() = assertPassesLayoutChecks(ignoreTags = setOf(StoriesLandingTestTags.STORY_NAME)) {
    StoriesLandingScreen(state = populated.copy(dialog = StoriesLandingState.Dialog.ConfirmHide(RecipientId.from(4), "Alexandria")), onEvent = {})
  }

  @Test
  fun `confirming resend`() = assertPassesLayoutChecks(ignoreTags = setOf(StoriesLandingTestTags.STORY_NAME)) {
    StoriesLandingScreen(state = populated.copy(dialog = StoriesLandingState.Dialog.ConfirmResend(messageId = 40)), onEvent = {})
  }
}
