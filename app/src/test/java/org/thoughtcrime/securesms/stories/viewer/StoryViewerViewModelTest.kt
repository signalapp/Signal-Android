package org.thoughtcrime.securesms.stories.viewer

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.plugins.RxJavaPlugins
import io.reactivex.rxjava3.schedulers.TestScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.stories.StoryViewerArgs

class StoryViewerViewModelTest {
  private val testScheduler = TestScheduler()
  private val repository = mockk<StoryViewerRepository>()

  @Before
  fun setUp() {
    RxJavaPlugins.setInitComputationSchedulerHandler { testScheduler }
    RxJavaPlugins.setComputationSchedulerHandler { testScheduler }
    RxAndroidPlugins.setInitMainThreadSchedulerHandler { testScheduler }
    RxAndroidPlugins.setMainThreadSchedulerHandler { testScheduler }

    every { repository.getFirstStory(any(), any()) } returns Single.just(mockk())
  }

  @After
  fun tearDown() {
    RxJavaPlugins.reset()
    RxAndroidPlugins.reset()
  }

  @Test
  fun `Given a list of recipients, when I initialize, then I expect the list`() {
    // GIVEN
    val injectedStories: List<RecipientId> = (6L..10L).map(RecipientId::from)

    // WHEN
    val testSubject = StoryViewerViewModel(
      StoryViewerArgs(
        recipientId = injectedStories.first(),
        isInHiddenStoryMode = false,
        recipientIds = injectedStories
      ),
      repository
    )
    testSubject.refresh()
    testScheduler.triggerActions()

    // THEN
    verify(exactly = 0) { repository.getStories(any(), any()) }
    assertEquals(injectedStories, testSubject.stateSnapshot.pages)
  }

  @Test
  fun `Given five stories, when I initialize with story 2, then I expect to be on the right page`() {
    // GIVEN
    val stories: List<RecipientId> = (1L..5L).map(RecipientId::from)
    val startStory = RecipientId.from(2L)
    every { repository.getStories(any(), any()) } returns Single.just(stories)

    // WHEN
    val testSubject = StoryViewerViewModel(
      StoryViewerArgs(
        recipientId = startStory,
        isInHiddenStoryMode = false
      ),
      repository
    )
    testScheduler.triggerActions()

    // THEN
    val expectedStartIndex = testSubject.stateSnapshot.pages.indexOf(startStory)
    val actualStartIndex = testSubject.stateSnapshot.page

    assertEquals(expectedStartIndex, actualStartIndex)
  }

  @Test
  fun `Given five stories and am on 1, when I onGoToNext, then I expect to go to 2`() {
    // GIVEN
    val stories: List<RecipientId> = (1L..5L).map(RecipientId::from)
    val startStory = RecipientId.from(1L)
    every { repository.getStories(any(), any()) } returns Single.just(stories)
    val testSubject = StoryViewerViewModel(
      StoryViewerArgs(
        recipientId = startStory,
        isInHiddenStoryMode = false
      ),
      repository
    )
    testSubject.refresh()
    testScheduler.triggerActions()

    // WHEN
    testSubject.onGoToNext(RecipientId.from(1L))
    testScheduler.triggerActions()

    // THEN
    val expectedIndex = 1
    val actualIndex = testSubject.stateSnapshot.page

    assertEquals(expectedIndex, actualIndex)
  }

  @Test
  fun `Given five stories and am on last, when I onGoToNext, then I expect to go to size`() {
    // GIVEN
    val stories: List<RecipientId> = (1L..5L).map(RecipientId::from)
    val startStory = stories.last()
    every { repository.getStories(any(), any()) } returns Single.just(stories)
    val testSubject = StoryViewerViewModel(
      StoryViewerArgs(
        recipientId = startStory,
        isInHiddenStoryMode = false
      ),
      repository
    )
    testSubject.refresh()
    testScheduler.triggerActions()

    // WHEN
    testSubject.onGoToNext(startStory)
    testScheduler.triggerActions()

    // THEN
    val expectedIndex = stories.size
    val actualIndex = testSubject.stateSnapshot.page

    assertEquals(expectedIndex, actualIndex)
  }

  @Test
  fun `Given five stories and am on last, when I onGoToPrevious, then I expect to go to last - 1`() {
    // GIVEN
    val stories: List<RecipientId> = (1L..5L).map(RecipientId::from)
    val startStory = stories.last()
    every { repository.getStories(any(), any()) } returns Single.just(stories)
    val testSubject = StoryViewerViewModel(
      StoryViewerArgs(
        recipientId = startStory,
        isInHiddenStoryMode = false
      ),
      repository
    )
    testSubject.refresh()
    testScheduler.triggerActions()

    // WHEN
    testSubject.onGoToPrevious(startStory)
    testScheduler.triggerActions()

    // THEN
    val expectedIndex = stories.lastIndex - 1
    val actualIndex = testSubject.stateSnapshot.page

    assertEquals(expectedIndex, actualIndex)
  }

  @Test
  fun `Given five stories and am on first, when I onGoToPrevious, then I expect stay at 0`() {
    // GIVEN
    val stories: List<RecipientId> = (1L..5L).map(RecipientId::from)
    val startStory = stories.first()
    every { repository.getStories(any(), any()) } returns Single.just(stories)
    val testSubject = StoryViewerViewModel(
      StoryViewerArgs(
        recipientId = startStory,
        isInHiddenStoryMode = false
      ),
      repository
    )
    testSubject.refresh()
    testScheduler.triggerActions()

    // WHEN
    testSubject.onGoToPrevious(startStory)
    testScheduler.triggerActions()

    // THEN
    val expectedIndex = 0
    val actualIndex = testSubject.stateSnapshot.page

    assertEquals(expectedIndex, actualIndex)
  }

  @Test
  fun `Given five stories and am on first, when I setSelectedPage, then I expect to go to the page I selected`() {
    // GIVEN
    val stories: List<RecipientId> = (1L..5L).map(RecipientId::from)
    val startStory = stories.first()
    every { repository.getStories(any(), any()) } returns Single.just(stories)
    val testSubject = StoryViewerViewModel(
      StoryViewerArgs(
        recipientId = startStory,
        isInHiddenStoryMode = false
      ),
      repository
    )
    testScheduler.triggerActions()

    // WHEN
    testSubject.setSelectedPage(2)
    testScheduler.triggerActions()

    // THEN
    val expectedIndex = 2
    val actualIndex = testSubject.stateSnapshot.page

    assertEquals(expectedIndex, actualIndex)
  }

  @Test
  fun `Given an archived story id, when I initialize, then I expect a single page for the given recipient`() {
    // GIVEN
    val recipientId = RecipientId.from(9L)
    every { repository.isArchivedStory(42L) } returns Single.just(true)

    // WHEN
    val testSubject = StoryViewerViewModel(
      StoryViewerArgs(
        recipientId = recipientId,
        isInHiddenStoryMode = false,
        storyId = 42L,
        isFromQuote = true
      ),
      repository
    )
    testSubject.refresh()
    testScheduler.triggerActions()

    // THEN
    verify(exactly = 0) { repository.getStories(any(), any()) }
    assertEquals(listOf(recipientId), testSubject.stateSnapshot.pages)
  }

  @Test
  fun `Given an active story id, when I initialize, then I expect the active stories`() {
    // GIVEN
    val stories: List<RecipientId> = (1L..5L).map(RecipientId::from)
    every { repository.isArchivedStory(42L) } returns Single.just(false)
    every { repository.getStories(any(), any()) } returns Single.just(stories)

    // WHEN
    val testSubject = StoryViewerViewModel(
      StoryViewerArgs(
        recipientId = stories[1],
        isInHiddenStoryMode = false,
        storyId = 42L
      ),
      repository
    )
    testSubject.refresh()
    testScheduler.triggerActions()

    // THEN
    assertEquals(stories, testSubject.stateSnapshot.pages)
    assertEquals(1, testSubject.stateSnapshot.page)
  }
}
