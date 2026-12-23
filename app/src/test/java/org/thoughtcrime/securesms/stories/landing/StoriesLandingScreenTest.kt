/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.stories.landing

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.doesNotContain
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.Dialogs
import org.signal.emoji.EmojiDependenciesRule
import org.thoughtcrime.securesms.stories.landing.StoriesLandingState.StoryRow
import org.thoughtcrime.securesms.stories.landing.StoriesLandingTestData.row
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule
import org.thoughtcrime.securesms.testutil.SignalStoreRule

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class StoriesLandingScreenTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  /**
   * Rows draw their avatars with AvatarImageView, which reads the recipient cache out of AppDependencies and chat colors
   * out of SignalStore, and render names with Emojifier.
   */
  @get:Rule
  val dependencies: RuleChain = RuleChain
    .outerRule(MockAppDependenciesRule())
    .around(SignalStoreRule())
    .around(EmojiDependenciesRule(ApplicationProvider.getApplicationContext()))

  private val events = mutableListOf<StoriesLandingEvent>()

  @Test
  fun `nothing is shown until stories load`() {
    setContent(StoriesLandingState())

    composeTestRule.onNodeWithTag(StoriesLandingTestTags.ADD_STORY_ROW).assertDoesNotExist()
    composeTestRule.onNodeWithTag(StoriesLandingTestTags.EMPTY_NOTICE).assertDoesNotExist()
  }

  @Test
  fun `with no stories the add row and the empty notice are shown`() {
    setContent(StoriesLandingState(isLoaded = true))

    composeTestRule.onNodeWithTag(StoriesLandingTestTags.ADD_STORY_ROW).assertIsDisplayed()
    composeTestRule.onNodeWithTag(StoriesLandingTestTags.EMPTY_NOTICE).assertIsDisplayed()
  }

  @Test
  fun `clicking the add row emits AddStoryClicked`() {
    setContent(StoriesLandingState(isLoaded = true))

    composeTestRule.onNodeWithTag(StoriesLandingTestTags.ADD_STORY_ROW).performClick()

    assertThat(events).containsExactly(StoriesLandingEvent.AddStoryClicked)
  }

  @Test
  fun `the add row is replaced by the user's own story once they have one`() {
    setContent(StoriesLandingState(isLoaded = true, stories = listOf(row(1, kind = StoryRow.Kind.MY_STORY))))

    composeTestRule.onNodeWithTag(StoriesLandingTestTags.ADD_STORY_ROW).assertDoesNotExist()
    composeTestRule.onNodeWithTag(StoriesLandingTestTags.storyRow(RecipientId.from(1))).assertIsDisplayed()
  }

  @Test
  fun `clicking the avatar on my story emits AddStoryClicked`() {
    setContent(StoriesLandingState(isLoaded = true, stories = listOf(row(1, kind = StoryRow.Kind.MY_STORY))))

    composeTestRule.onNodeWithTag(StoriesLandingTestTags.MY_STORY_AVATAR).performClick()

    assertThat(events).containsExactly(StoriesLandingEvent.AddStoryClicked)
  }

  @Test
  fun `clicking a story emits StoryClicked`() {
    setContent(loadedState())

    composeTestRule.onNodeWithTag(StoriesLandingTestTags.storyRow(RecipientId.from(2))).performClick()

    assertThat(events).containsExactly(StoriesLandingEvent.StoryClicked(RecipientId.from(2)))
  }

  @Test
  fun `long-pressing a story emits StoryLongClicked`() {
    setContent(loadedState())

    composeTestRule.onNodeWithTag(StoriesLandingTestTags.storyRow(RecipientId.from(2))).performTouchInput { longClick() }

    assertThat(events).containsExactly(StoriesLandingEvent.StoryLongClicked(RecipientId.from(2)))
  }

  @Test
  fun `long-pressing my story does not open a context menu`() {
    setContent(StoriesLandingState(isLoaded = true, stories = listOf(row(1, kind = StoryRow.Kind.MY_STORY))))

    composeTestRule.onNodeWithTag(StoriesLandingTestTags.storyRow(RecipientId.from(1))).performTouchInput { longClick() }

    assertThat(events).doesNotContain(StoriesLandingEvent.StoryLongClicked(RecipientId.from(1)))
  }

  @Test
  fun `hidden stories are collapsed under their header until it is expanded`() {
    setContent(loadedState())

    composeTestRule.onNodeWithTag(StoriesLandingTestTags.storyRow(RecipientId.from(3))).assertDoesNotExist()
    composeTestRule.onNodeWithTag(StoriesLandingTestTags.HIDDEN_STORIES_HEADER).performClick()

    assertThat(events).containsExactly(StoriesLandingEvent.HiddenStoriesHeaderClicked)
  }

  @Test
  fun `expanded hidden stories are shown`() {
    setContent(loadedState().copy(isHiddenContentVisible = true))

    composeTestRule.onNodeWithTag(StoriesLandingTestTags.storyRow(RecipientId.from(3))).assertIsDisplayed()
  }

  @Test
  fun `the context menu for someone else's story offers hide, go to chat and info`() {
    setContent(loadedState().copy(contextMenuRecipientId = RecipientId.from(2)))

    composeTestRule.onNodeWithTag(StoriesLandingTestTags.MENU_HIDE).assertIsDisplayed()
    composeTestRule.onNodeWithTag(StoriesLandingTestTags.MENU_GO_TO_CHAT).assertIsDisplayed()
    composeTestRule.onNodeWithTag(StoriesLandingTestTags.MENU_INFO).assertIsDisplayed()
    composeTestRule.onNodeWithTag(StoriesLandingTestTags.MENU_FORWARD).assertDoesNotExist()
    composeTestRule.onNodeWithTag(StoriesLandingTestTags.MENU_UNHIDE).assertDoesNotExist()
  }

  @Test
  fun `the context menu for a hidden story offers unhide`() {
    setContent(loadedState().copy(isHiddenContentVisible = true, contextMenuRecipientId = RecipientId.from(3)))

    composeTestRule.onNodeWithTag(StoriesLandingTestTags.MENU_UNHIDE).performClick()

    assertThat(events).containsExactly(StoriesLandingEvent.UnhideStoryClicked(RecipientId.from(3)))
  }

  @Test
  fun `the context menu for a story the user sent to a group offers forward, share, delete and save`() {
    val groupStory = row(4, kind = StoryRow.Kind.GROUP, isOutgoing = true)
    setContent(StoriesLandingState(isLoaded = true, stories = listOf(groupStory), contextMenuRecipientId = groupStory.recipientId))

    composeTestRule.onNodeWithTag(StoriesLandingTestTags.MENU_HIDE).assertIsDisplayed()
    composeTestRule.onNodeWithTag(StoriesLandingTestTags.MENU_FORWARD).assertIsDisplayed()
    composeTestRule.onNodeWithTag(StoriesLandingTestTags.MENU_SHARE).assertIsDisplayed()
    composeTestRule.onNodeWithTag(StoriesLandingTestTags.MENU_DELETE).assertIsDisplayed()
    composeTestRule.onNodeWithTag(StoriesLandingTestTags.MENU_SAVE).performClick()

    assertThat(events).containsExactly(StoriesLandingEvent.SaveStoryClicked(groupStory.recipientId))
  }

  @Test
  fun `the context menu for release notes has no go to chat`() {
    val releaseNotes = row(5, kind = StoryRow.Kind.RELEASE_NOTES)
    setContent(StoriesLandingState(isLoaded = true, stories = listOf(releaseNotes), contextMenuRecipientId = releaseNotes.recipientId))

    composeTestRule.onNodeWithTag(StoriesLandingTestTags.MENU_GO_TO_CHAT).assertDoesNotExist()
    composeTestRule.onNodeWithTag(StoriesLandingTestTags.MENU_INFO).performClick()

    assertThat(events).containsExactly(StoriesLandingEvent.InfoClicked(releaseNotes.recipientId))
  }

  @Test
  fun `confirming the hide dialog emits only HideStoryConfirmed`() {
    setContent(loadedState().copy(dialog = StoriesLandingState.Dialog.ConfirmHide(RecipientId.from(2), "Alex")))

    composeTestRule.onNodeWithTag(Dialogs.TEST_TAG_ALERT_DIALOG_CONFIRM_BUTTON).performClick()

    assertThat(events).containsExactly(StoriesLandingEvent.HideStoryConfirmed)
  }

  @Test
  fun `cancelling the resend dialog emits DialogDismissed`() {
    setContent(loadedState().copy(dialog = StoriesLandingState.Dialog.ConfirmResend(messageId = 10)))

    composeTestRule.onNodeWithTag(Dialogs.TEST_TAG_ALERT_DIALOG_DISMISS_BUTTON).performClick()

    assertThat(events).containsExactly(StoriesLandingEvent.DialogDismissed)
  }

  private fun setContent(state: StoriesLandingState) {
    composeTestRule.setContent {
      StoriesLandingScreen(
        state = state,
        onEvent = { events += it }
      )
    }
  }

  private fun loadedState(): StoriesLandingState {
    return StoriesLandingState(
      isLoaded = true,
      selfRecipientId = StoriesLandingTestData.SELF,
      stories = listOf(
        row(1, kind = StoryRow.Kind.MY_STORY),
        row(2, name = "Alex Rivera"),
        row(3, name = "Jordan Lee", isHidden = true)
      )
    )
  }
}
