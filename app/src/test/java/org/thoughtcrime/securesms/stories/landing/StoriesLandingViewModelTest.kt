/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.stories.landing

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.hasSize
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNull
import assertk.assertions.isTrue
import assertk.assertions.prop
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.conversation.ConversationMessage
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.database.model.StoryViewState
import org.thoughtcrime.securesms.stories.landing.StoriesLandingState.StoryRow
import org.thoughtcrime.securesms.stories.landing.StoriesLandingTestData.row
import org.thoughtcrime.securesms.testing.CoroutineDispatcherRule
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

@OptIn(ExperimentalCoroutinesApi::class)
class StoriesLandingViewModelTest {

  private val testDispatcher = UnconfinedTestDispatcher()

  @get:Rule
  val dispatcherRule = CoroutineDispatcherRule(testDispatcher)

  private val stories = MutableStateFlow<List<StoryRow>>(emptyList())
  private val record = mockk<MmsMessageRecord> { every { id } returns 20L }

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
    mockkObject(StoriesLandingRepository)

    every { StoriesLandingRepository.getStories() } returns stories
    every { StoriesLandingRepository.getSelfRecipientId() } returns StoriesLandingTestData.SELF
    every { StoriesLandingRepository.markStoriesRead() } just Runs
    every { StoriesLandingRepository.markFailedStoriesNotified() } just Runs
    every { StoriesLandingRepository.scheduleStoryExpiration() } just Runs
    coEvery { StoriesLandingRepository.getMessageRecord(any()) } returns record
    coEvery { StoriesLandingRepository.setHideStory(any(), any()) } just Runs
    coEvery { StoriesLandingRepository.resend(any()) } just Runs
  }

  @After
  fun tearDown() {
    unmockkObject(StoriesLandingRepository)
    Dispatchers.resetMain()
  }

  @Test
  fun `nothing is loaded until the repository emits`() = runTest(testDispatcher) {
    every { StoriesLandingRepository.getStories() } returns MutableSharedFlow()
    val viewModel = StoriesLandingViewModel()

    assertThat(viewModel.state.value.isLoaded).isFalse()
    assertThat(viewModel.state.value.displayMyStoryItem).isFalse()
  }

  @Test
  fun `stories from the repository are loaded into state`() = runTest(testDispatcher) {
    val viewModel = StoriesLandingViewModel()

    stories.value = listOf(row(1), row(2))

    assertThat(viewModel.state.value.isLoaded).isTrue()
    assertThat(viewModel.state.value.stories.map { it.recipientId }).containsExactly(RecipientId.from(1), RecipientId.from(2))
    assertThat(viewModel.state.value.selfRecipientId).isEqualTo(StoriesLandingTestData.SELF)
  }

  @Test
  fun `ScreenResumed marks stories read and schedules expiration`() = runTest(testDispatcher) {
    val viewModel = StoriesLandingViewModel()

    viewModel.onEvent(StoriesLandingEvent.ScreenResumed)

    verify { StoriesLandingRepository.markStoriesRead() }
    verify { StoriesLandingRepository.markFailedStoriesNotified() }
    verify { StoriesLandingRepository.scheduleStoryExpiration() }
  }

  @Test
  fun `StoryClicked opens the viewer with the other stories in the same section`() = runTest(testDispatcher) {
    stories.value = listOf(row(1), row(2), row(3, isHidden = true))
    val viewModel = StoriesLandingViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(StoriesLandingEvent.StoryClicked(RecipientId.from(1)))

    val action = actions.single() as StoriesLandingAction.OpenStoryViewer
    assertThat(action.recipientId).isEqualTo(RecipientId.from(1))
    assertThat(action.args.recipientIds).containsExactly(RecipientId.from(1), RecipientId.from(2))
    assertThat(action.args.isFromInfoContextMenuAction).isFalse()
    assertThat(action.args.isJumpToUnviewed).isFalse()
  }

  @Test
  fun `StoryClicked on an unviewed story jumps through only the unviewed stories`() = runTest(testDispatcher) {
    stories.value = listOf(row(1, viewState = StoryViewState.UNVIEWED), row(2), row(3, viewState = StoryViewState.UNVIEWED))
    val viewModel = StoriesLandingViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(StoriesLandingEvent.StoryClicked(RecipientId.from(1)))

    val action = actions.single() as StoriesLandingAction.OpenStoryViewer
    assertThat(action.args.recipientIds).containsExactly(RecipientId.from(1), RecipientId.from(3))
    assertThat(action.args.isJumpToUnviewed).isTrue()
  }

  @Test
  fun `a second StoryClicked before the screen resumes is ignored`() = runTest(testDispatcher) {
    stories.value = listOf(row(1), row(2))
    val viewModel = StoriesLandingViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(StoriesLandingEvent.StoryClicked(RecipientId.from(1)))
    viewModel.onEvent(StoriesLandingEvent.StoryClicked(RecipientId.from(2)))

    assertThat(actions).hasSize(1)

    viewModel.onEvent(StoriesLandingEvent.ScreenResumed)
    viewModel.onEvent(StoriesLandingEvent.StoryClicked(RecipientId.from(2)))

    assertThat(actions).hasSize(2)
  }

  @Test
  fun `a second StoryClicked is allowed once the launch guard expires without a resume`() = runTest(testDispatcher) {
    stories.value = listOf(row(1), row(2))
    val timeSource = TestTimeSource()
    val viewModel = StoriesLandingViewModel(timeSource)
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(StoriesLandingEvent.StoryClicked(RecipientId.from(1)))
    timeSource += 999.milliseconds
    viewModel.onEvent(StoriesLandingEvent.StoryClicked(RecipientId.from(2)))

    assertThat(actions).hasSize(1)

    timeSource += 1.milliseconds
    viewModel.onEvent(StoriesLandingEvent.StoryClicked(RecipientId.from(2)))

    assertThat(actions).hasSize(2)
  }

  @Test
  fun `StoryClicked on my story opens My Stories`() = runTest(testDispatcher) {
    stories.value = listOf(row(1, kind = StoryRow.Kind.MY_STORY))
    val viewModel = StoriesLandingViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(StoriesLandingEvent.StoryClicked(RecipientId.from(1)))

    assertThat(actions).containsExactly(StoriesLandingAction.OpenMyStories)
  }

  @Test
  fun `StoryClicked on a failed story offers to resend it`() = runTest(testDispatcher) {
    stories.value = listOf(row(1, isOutgoing = true, isFailed = true))
    val viewModel = StoriesLandingViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(StoriesLandingEvent.StoryClicked(RecipientId.from(1)))

    assertThat(actions).isEmpty()
    assertThat(viewModel.state.value.dialog).isEqualTo(StoriesLandingState.Dialog.ConfirmResend(messageId = 10))
  }

  @Test
  fun `ResendConfirmed resends the story and closes the dialog`() = runTest(testDispatcher) {
    stories.value = listOf(row(1, isOutgoing = true, isFailed = true))
    val viewModel = StoriesLandingViewModel()

    viewModel.onEvent(StoriesLandingEvent.StoryClicked(RecipientId.from(1)))
    viewModel.onEvent(StoriesLandingEvent.ResendConfirmed)

    coVerify { StoriesLandingRepository.getMessageRecord(10) }
    coVerify { StoriesLandingRepository.resend(record) }
    assertThat(viewModel.state.value.dialog).isEqualTo(StoriesLandingState.Dialog.None)
  }

  @Test
  fun `ResendConfirmed without the dialog showing does nothing`() = runTest(testDispatcher) {
    val viewModel = StoriesLandingViewModel()

    viewModel.onEvent(StoriesLandingEvent.ResendConfirmed)

    coVerify(exactly = 0) { StoriesLandingRepository.resend(any()) }
  }

  @Test
  fun `StoryClicked on a story that failed over a safety number change shows the safety number sheet`() = runTest(testDispatcher) {
    stories.value = listOf(row(1, isOutgoing = true, isFailed = true, isIdentityMismatchFailure = true))
    val viewModel = StoriesLandingViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(StoriesLandingEvent.StoryClicked(RecipientId.from(1)))

    assertThat(actions).containsExactly(StoriesLandingAction.ShowSafetyNumberChange(record))
  }

  @Test
  fun `StoryLongClicked opens the context menu and ContextMenuDismissed closes it`() = runTest(testDispatcher) {
    stories.value = listOf(row(1))
    val viewModel = StoriesLandingViewModel()

    viewModel.onEvent(StoriesLandingEvent.StoryLongClicked(RecipientId.from(1)))
    assertThat(viewModel.state.value.contextMenuRecipientId).isEqualTo(RecipientId.from(1))

    viewModel.onEvent(StoriesLandingEvent.ContextMenuDismissed)
    assertThat(viewModel.state.value.contextMenuRecipientId).isNull()
  }

  @Test
  fun `HideStoryClicked closes the menu and asks for confirmation`() = runTest(testDispatcher) {
    stories.value = listOf(row(1, name = "Alex Rivera"))
    val viewModel = StoriesLandingViewModel()

    viewModel.onEvent(StoriesLandingEvent.StoryLongClicked(RecipientId.from(1)))
    viewModel.onEvent(StoriesLandingEvent.HideStoryClicked(RecipientId.from(1)))

    assertThat(viewModel.state.value.contextMenuRecipientId).isNull()
    assertThat(viewModel.state.value.dialog).isEqualTo(StoriesLandingState.Dialog.ConfirmHide(RecipientId.from(1), "Alex"))
    coVerify(exactly = 0) { StoriesLandingRepository.setHideStory(any(), any()) }
  }

  @Test
  fun `HideStoryConfirmed hides the story and tells the user`() = runTest(testDispatcher) {
    stories.value = listOf(row(1))
    val viewModel = StoriesLandingViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(StoriesLandingEvent.HideStoryClicked(RecipientId.from(1)))
    viewModel.onEvent(StoriesLandingEvent.HideStoryConfirmed)

    coVerify { StoriesLandingRepository.setHideStory(RecipientId.from(1), true) }
    assertThat(actions).containsExactly(StoriesLandingAction.ShowStoryHidden)
    assertThat(viewModel.state.value.dialog).isEqualTo(StoriesLandingState.Dialog.None)
  }

  @Test
  fun `DialogDismissed cancels hiding the story`() = runTest(testDispatcher) {
    stories.value = listOf(row(1))
    val viewModel = StoriesLandingViewModel()

    viewModel.onEvent(StoriesLandingEvent.HideStoryClicked(RecipientId.from(1)))
    viewModel.onEvent(StoriesLandingEvent.DialogDismissed)

    assertThat(viewModel.state.value.dialog).isEqualTo(StoriesLandingState.Dialog.None)
    coVerify(exactly = 0) { StoriesLandingRepository.setHideStory(any(), any()) }
  }

  @Test
  fun `UnhideStoryClicked unhides without asking`() = runTest(testDispatcher) {
    stories.value = listOf(row(1, isHidden = true))
    val viewModel = StoriesLandingViewModel()

    viewModel.onEvent(StoriesLandingEvent.UnhideStoryClicked(RecipientId.from(1)))

    coVerify { StoriesLandingRepository.setHideStory(RecipientId.from(1), false) }
    assertThat(viewModel.state.value.dialog).isEqualTo(StoriesLandingState.Dialog.None)
  }

  @Test
  fun `ForwardStoryClicked closes the menu and forwards the story`() = runTest(testDispatcher) {
    val message = mockk<ConversationMessage> { every { messageRecord } returns record }
    coEvery { StoriesLandingRepository.getConversationMessage(10, RecipientId.from(1)) } returns message
    stories.value = listOf(row(1, kind = StoryRow.Kind.MY_STORY))
    val viewModel = StoriesLandingViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(StoriesLandingEvent.StoryLongClicked(RecipientId.from(1)))
    viewModel.onEvent(StoriesLandingEvent.ForwardStoryClicked(RecipientId.from(1)))

    assertThat(viewModel.state.value.contextMenuRecipientId).isNull()
    assertThat(actions).containsExactly(StoriesLandingAction.ForwardStory(message))
  }

  @Test
  fun `share, delete and save act on the row's primary story`() = runTest(testDispatcher) {
    stories.value = listOf(row(1, kind = StoryRow.Kind.MY_STORY))
    val viewModel = StoriesLandingViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(StoriesLandingEvent.ShareStoryClicked(RecipientId.from(1)))
    viewModel.onEvent(StoriesLandingEvent.DeleteStoryClicked(RecipientId.from(1)))
    viewModel.onEvent(StoriesLandingEvent.SaveStoryClicked(RecipientId.from(1)))

    assertThat(actions).containsExactly(
      StoriesLandingAction.ShareStory(record),
      StoriesLandingAction.DeleteStory(record),
      StoriesLandingAction.SaveStory(record)
    )
    coVerify(exactly = 3) { StoriesLandingRepository.getMessageRecord(10) }
  }

  @Test
  fun `ShareStoryClicked does nothing when the story is not a media message`() = runTest(testDispatcher) {
    coEvery { StoriesLandingRepository.getMessageRecord(10) } returns mockk<MessageRecord> { every { id } returns 10L }
    stories.value = listOf(row(1, kind = StoryRow.Kind.MY_STORY))
    val viewModel = StoriesLandingViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(StoriesLandingEvent.ShareStoryClicked(RecipientId.from(1)))

    assertThat(actions).isEmpty()
  }

  @Test
  fun `GoToChatClicked opens the conversation`() = runTest(testDispatcher) {
    stories.value = listOf(row(1))
    val viewModel = StoriesLandingViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(StoriesLandingEvent.GoToChatClicked(RecipientId.from(1)))

    assertThat(actions).containsExactly(StoriesLandingAction.OpenConversation(RecipientId.from(1)))
  }

  @Test
  fun `InfoClicked opens the viewer at the story's info`() = runTest(testDispatcher) {
    stories.value = listOf(row(1))
    val viewModel = StoriesLandingViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(StoriesLandingEvent.StoryLongClicked(RecipientId.from(1)))
    viewModel.onEvent(StoriesLandingEvent.InfoClicked(RecipientId.from(1)))

    assertThat(viewModel.state.value.contextMenuRecipientId).isNull()
    assertThat(actions.single()).isInstanceOf(StoriesLandingAction.OpenStoryViewer::class)
      .prop(StoriesLandingAction.OpenStoryViewer::args)
      .prop("isFromInfoContextMenuAction") { it.isFromInfoContextMenuAction }
      .isTrue()
  }

  @Test
  fun `AddStoryClicked opens the story camera`() = runTest(testDispatcher) {
    val viewModel = StoriesLandingViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(StoriesLandingEvent.AddStoryClicked)

    assertThat(actions).containsExactly(StoriesLandingAction.OpenStoryCapture)
  }

  @Test
  fun `HiddenStoriesHeaderClicked toggles the hidden section`() = runTest(testDispatcher) {
    val viewModel = StoriesLandingViewModel()

    viewModel.onEvent(StoriesLandingEvent.HiddenStoriesHeaderClicked)
    assertThat(viewModel.state.value.isHiddenContentVisible).isTrue()

    viewModel.onEvent(StoriesLandingEvent.HiddenStoriesHeaderClicked)
    assertThat(viewModel.state.value.isHiddenContentVisible).isFalse()
  }

  @Test
  fun `SearchQueryChanged filters stories by recipient name`() = runTest(testDispatcher) {
    stories.value = listOf(row(1, name = "Alex Rivera"), row(2, name = "Weekend hiking crew"), row(3, name = "Alexandria", isHidden = true))
    val viewModel = StoriesLandingViewModel()

    viewModel.onEvent(StoriesLandingEvent.SearchQueryChanged("alex"))

    assertThat(viewModel.state.value.visibleStories.map { it.recipientId }).containsExactly(RecipientId.from(1))
    assertThat(viewModel.state.value.hiddenStories.map { it.recipientId }).containsExactly(RecipientId.from(3))
  }

  private fun TestScope.collectActions(actions: Flow<StoriesLandingAction>): List<StoriesLandingAction> {
    val collected = mutableListOf<StoriesLandingAction>()
    backgroundScope.launch { actions.toList(collected) }
    return collected
  }
}
