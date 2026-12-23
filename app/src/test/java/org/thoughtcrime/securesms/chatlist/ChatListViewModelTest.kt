/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import androidx.lifecycle.SavedStateHandle
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.containsExactly
import assertk.assertions.doesNotContain
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.signal.core.models.badges.Badge
import org.signal.core.models.recipients.RecipientId
import org.signal.paging.PagingController
import org.signal.paging.StateFlowPagedData
import org.thoughtcrime.securesms.chatlist.ChatListTestData.thread
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderRecord
import org.thoughtcrime.securesms.conversationlist.chatfilter.ConversationFilterRequest
import org.thoughtcrime.securesms.conversationlist.chatfilter.ConversationFilterSource
import org.thoughtcrime.securesms.conversationlist.chatfilter.FilterPullState
import org.thoughtcrime.securesms.conversationlist.model.ConversationFilter
import org.thoughtcrime.securesms.database.ThreadTable
import org.thoughtcrime.securesms.search.SearchFilter
import org.thoughtcrime.securesms.testing.CoroutineDispatcherRule
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ChatListViewModelTest {

  companion object {
    private val ALL_CHATS = ChatFolderRecord(id = 1, folderType = ChatFolderRecord.FolderType.ALL)
    private val FAMILY = ChatFolderRecord(id = 2, name = "Family", includedChats = listOf(4L))
    private val WORK = ChatFolderRecord(id = 3, name = "Work", includedChats = listOf(5L))
    private val UNFILTERED = ConversationFilterRequest(ConversationFilter.OFF, ConversationFilterSource.DRAG)
  }

  private val testDispatcher = UnconfinedTestDispatcher()

  @get:Rule
  val dispatcherRule = CoroutineDispatcherRule(testDispatcher)

  private val rows = MutableStateFlow<List<ChatListRow?>>(emptyList())
  private val changes = MutableSharedFlow<Unit>()
  private val typing = MutableStateFlow<Set<Long>>(emptySet())
  private val folderChanges = MutableSharedFlow<Unit>()
  private var folders = listOf(ChatListFolderData(ALL_CHATS))
  private var isColdStart = true
  private val recipientChanges = MutableSharedFlow<Unit>()
  private val savedStateHandle = SavedStateHandle()
  private val pinnedCount = MutableStateFlow(0)
  private val controller = mockk<PagingController<Long>>(relaxed = true)

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
    mockkObject(ChatListRepository)

    coEvery { ChatListRepository.getFolders() } answers { folders }
    every { ChatListRepository.getFolderChanges() } returns folderChanges
    coEvery { ChatListRepository.markAllRead() } just Runs
    every { ChatListRepository.getPinnedCount() } returns pinnedCount
    every { ChatListRepository.getPinLimit() } returns 4
    every { ChatListRepository.isIncognitoEnabled() } returns false
    every { ChatListRepository.isMultiDevice() } returns false
    coEvery { ChatListRepository.getAllThreads(any(), any(), any()) } returns emptyList()
    coEvery { ChatListRepository.markRead(any()) } just Runs
    coEvery { ChatListRepository.markUnread(any()) } just Runs
    coEvery { ChatListRepository.setArchived(any(), any()) } just Runs
    coEvery { ChatListRepository.delete(any()) } just Runs
    coEvery { ChatListRepository.pin(any()) } just Runs
    coEvery { ChatListRepository.unpin(any()) } just Runs
    coEvery { ChatListRepository.setMutedUntil(any(), any()) } just Runs
    coEvery { ChatListRepository.removeFromFolder(any(), any()) } just Runs
    coEvery { ChatListRepository.archive(any()) } returns emptyList()
    every { ChatListRepository.onFilterPulledOpen() } just Runs
    coEvery { ChatListRepository.getMessagePosition(any(), any()) } returns 0
    every { ChatListRepository.refreshOwnProfileIfUsernameOutOfSync() } just Runs
    every { ChatListRepository.shouldShowSelfVerificationFailure() } returns false
    every { ChatListRepository.onScreenResumed() } just Runs
    every { ChatListRepository.needsRecaptcha() } returns false
    every { ChatListRepository.consumeUnexpectedDonationCancellation() } returns false
    every { ChatListRepository.consumeExpiredBoostBadge() } returns null
    coEvery { ChatListRepository.getThreadIdFor(any()) } returns -1
    coEvery { ChatListRepository.unarchive(any(), any()) } just Runs
    every { ChatListRepository.getRecipientChanges(any()) } answers { if (firstArg<Set<RecipientId>>().isEmpty()) emptyFlow() else recipientChanges }
    every { ChatListRepository.consumeColdStart() } answers { isColdStart.also { isColdStart = false } }
    coEvery { ChatListRepository.markFolderRead(any()) } just Runs
    coEvery { ChatListRepository.setFolderMutedUntil(any(), any()) } just Runs
    every { ChatListRepository.createPagedData(any(), any(), any(), any()) } returns StateFlowPagedData(rows, controller)
    every { ChatListRepository.getChatListChanges() } returns changes
    every { ChatListRepository.getTypingThreads() } returns typing
    every { ChatListRepository.notifyChatListChanged() } just Runs
    coEvery { ChatListRepository.finishOnboardingIfNeeded() } just Runs
    coEvery { ChatListRepository.startOnboardingIfNoChats() } just Runs
  }

  @After
  fun tearDown() {
    unmockkObject(ChatListRepository)
    Dispatchers.resetMain()
  }

  @Test
  fun `nothing is paged until the folders are known`() = runTest(testDispatcher) {
    val loaded = CompletableDeferred<List<ChatListFolderData>>()
    coEvery { ChatListRepository.getFolders() } coAnswers { loaded.await() }

    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    verify(exactly = 0) { ChatListRepository.createPagedData(any(), any(), any(), any()) }
    assertThat(viewModel.state.value.isLoaded).isFalse()

    loaded.complete(folders)

    verify { ChatListRepository.createPagedData(ALL_CHATS, UNFILTERED, false, emptyList()) }
  }

  @Test
  fun `a single folder is not offered as a choice`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    assertThat(viewModel.state.value.folders).isEmpty()
  }

  @Test
  fun `several folders are offered with the first selected`() = runTest(testDispatcher) {
    folders = listOf(
      ChatListFolderData(ALL_CHATS, unreadCount = 7),
      ChatListFolderData(FAMILY, unreadCount = 2, isMuted = true),
      ChatListFolderData(WORK, isEmpty = true)
    )

    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    assertThat(viewModel.state.value.folders).containsExactly(
      ChatListFolder(id = 1, name = "", isAllChats = true, unreadCount = 7, isSelected = true),
      ChatListFolder(id = 2, name = "Family", isAllChats = false, unreadCount = 2, isMuted = true),
      ChatListFolder(id = 3, name = "Work", isAllChats = false, isEmpty = true)
    )
  }

  @Test
  fun `the archive offers no folders`() = runTest(testDispatcher) {
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(FAMILY))

    val viewModel = ChatListViewModel(isArchived = true, savedStateHandle = savedStateHandle)

    assertThat(viewModel.state.value.folders).isEmpty()
  }

  @Test
  fun `FolderClicked selects the folder and pages its chats`() = runTest(testDispatcher) {
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(FAMILY))
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)
    rows.value = listOf(thread(1))

    viewModel.onEvent(ChatListEvent.FolderClicked(2))

    assertThat(viewModel.state.value.folders.map { it.isSelected }).containsExactly(false, true)
    verify { ChatListRepository.createPagedData(FAMILY, UNFILTERED, false, listOf(thread(1))) }
  }

  @Test
  fun `FolderClicked on the selected folder does not page again`() = runTest(testDispatcher) {
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(FAMILY))
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    viewModel.onEvent(ChatListEvent.FolderClicked(1))

    verify(exactly = 1) { ChatListRepository.createPagedData(any(), any(), any(), any()) }
  }

  @Test
  fun `a folder change refreshes counts without paging again`() = runTest(testDispatcher) {
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(FAMILY))
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    folders = listOf(ChatListFolderData(ALL_CHATS, unreadCount = 3), ChatListFolderData(FAMILY.copy(name = "Parkers"), unreadCount = 1))
    folderChanges.emit(Unit)

    assertThat(viewModel.state.value.folders.map { it.unreadCount }).containsExactly(3, 1)
    assertThat(viewModel.state.value.folders.map { it.name }).containsExactly("", "Parkers")
    verify(exactly = 1) { ChatListRepository.createPagedData(any(), any(), any(), any()) }
  }

  @Test
  fun `a change to which chats the selected folder holds pages it again`() = runTest(testDispatcher) {
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(FAMILY))
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)
    viewModel.onEvent(ChatListEvent.FolderClicked(2))

    val changed = FAMILY.copy(includedChats = listOf(4L, 6L))
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(changed))
    folderChanges.emit(Unit)

    verify { ChatListRepository.createPagedData(changed, UNFILTERED, false, any()) }
  }

  @Test
  fun `when the selected folder goes away the first folder is selected`() = runTest(testDispatcher) {
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(FAMILY), ChatListFolderData(WORK))
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)
    viewModel.onEvent(ChatListEvent.FolderClicked(2))

    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(WORK))
    folderChanges.emit(Unit)

    assertThat(viewModel.state.value.folders.map { it.isSelected }).containsExactly(true, false)
  }

  @Test
  fun `long-pressing a folder opens its menu, and dismissing closes it`() = runTest(testDispatcher) {
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(FAMILY))
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    viewModel.onEvent(ChatListEvent.FolderLongClicked(2))
    assertThat(viewModel.state.value.folderMenuId).isEqualTo(2L)

    viewModel.onEvent(ChatListEvent.FolderMenuDismissed)
    assertThat(viewModel.state.value.folderMenuId).isNull()
  }

  @Test
  fun `marking the all chats folder read marks everything read`() = runTest(testDispatcher) {
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(FAMILY))
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)
    viewModel.onEvent(ChatListEvent.FolderLongClicked(1))

    viewModel.onEvent(ChatListEvent.FolderMarkAllReadClicked(1))

    coVerify { ChatListRepository.markAllRead() }
    assertThat(viewModel.state.value.folderMenuId).isNull()
  }

  @Test
  fun `marking another folder read marks only its chats read`() = runTest(testDispatcher) {
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(FAMILY))
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    viewModel.onEvent(ChatListEvent.FolderMarkAllReadClicked(2))

    coVerify { ChatListRepository.markFolderRead(FAMILY) }
    coVerify(exactly = 0) { ChatListRepository.markAllRead() }
  }

  @Test
  fun `muting a folder asks for how long, then mutes its chats`() = runTest(testDispatcher) {
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(FAMILY))
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.FolderMuteAllClicked(2))
    assertThat(actions).containsExactly(ChatListAction.ShowMuteFolderDialog(2))
    coVerify(exactly = 0) { ChatListRepository.setFolderMutedUntil(any(), any()) }

    viewModel.onEvent(ChatListEvent.FolderMuteUntilSelected(2, until = 5000))
    coVerify { ChatListRepository.setFolderMutedUntil(FAMILY, 5000) }
  }

  @Test
  fun `unmuting a folder unmutes its chats`() = runTest(testDispatcher) {
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(FAMILY))
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    viewModel.onEvent(ChatListEvent.FolderUnmuteAllClicked(2))

    coVerify { ChatListRepository.setFolderMutedUntil(FAMILY, 0) }
  }

  @Test
  fun `FolderEditClicked opens that folder's editor`() = runTest(testDispatcher) {
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(FAMILY))
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.FolderEditClicked(2))

    assertThat(actions).containsExactly(ChatListAction.OpenChatFolderEditor(2))
  }

  @Test
  fun `the archive pages archived chats`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = true, savedStateHandle = savedStateHandle)

    verify { ChatListRepository.createPagedData(ALL_CHATS, UNFILTERED, true, emptyList()) }
    assertThat(viewModel.state.value.isArchived).isTrue()
  }

  @Test
  fun `the list is not loaded until a row has been paged in`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)
    assertThat(viewModel.state.value.isLoaded).isFalse()

    rows.value = listOf(null, null)
    assertThat(viewModel.state.value.isLoaded).isFalse()

    rows.value = listOf(thread(1), null)
    assertThat(viewModel.state.value.isLoaded).isTrue()
    assertThat(viewModel.state.value.rows).containsExactly(thread(1), null)
  }

  @Test
  fun `the list stays loaded when everything is paged out again`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    rows.value = listOf(thread(1))
    rows.value = listOf(null)

    assertThat(viewModel.state.value.isLoaded).isTrue()
  }

  @Test
  fun `a row repeated across pages is treated as unloaded`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    rows.value = listOf(thread(1), thread(2), thread(1), ChatListRow.ArchivedFooter(3))

    assertThat(viewModel.state.value.rows).containsExactly(thread(1), thread(2), null, ChatListRow.ArchivedFooter(3))
  }

  @Test
  fun `a chat list change invalidates the paged data`() = runTest(testDispatcher) {
    ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    changes.emit(Unit)

    verify(exactly = 1) { controller.onDataInvalidated() }
  }

  @Test
  fun `the chats being typed in follow the repository`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    typing.value = setOf(3L, 9L)

    assertThat(viewModel.state.value.typingThreadIds).isEqualTo(setOf(3L, 9L))
  }

  @Test
  fun `timestamps tick once a minute while the screen is resumed`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    viewModel.onEvent(ChatListEvent.ScreenResumed)
    val resumed = viewModel.state.value.timestampTick

    advanceTimeBy(2.minutes + 1.seconds)

    assertThat(viewModel.state.value.timestampTick).isEqualTo(resumed + 2)
    viewModel.onEvent(ChatListEvent.ScreenPaused)
  }

  @Test
  fun `resuming picks the minute up where pausing left it`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle, timeSource = testScheduler.timeSource)
    val initial = viewModel.state.value.timestampTick

    viewModel.onEvent(ChatListEvent.ScreenResumed)
    advanceTimeBy(40.seconds)
    viewModel.onEvent(ChatListEvent.ScreenPaused)
    viewModel.onEvent(ChatListEvent.ScreenResumed)
    val resumed = viewModel.state.value.timestampTick
    advanceTimeBy(21.seconds)
    val afterTheMinute = viewModel.state.value.timestampTick
    viewModel.onEvent(ChatListEvent.ScreenPaused)

    assertThat(resumed).isEqualTo(initial)
    assertThat(afterTheMinute).isEqualTo(initial + 1)
  }

  @Test
  fun `resuming after more than a minute away works dates out again straight away`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle, timeSource = testScheduler.timeSource)
    val initial = viewModel.state.value.timestampTick

    viewModel.onEvent(ChatListEvent.ScreenResumed)
    viewModel.onEvent(ChatListEvent.ScreenPaused)
    advanceTimeBy(5.minutes)
    viewModel.onEvent(ChatListEvent.ScreenResumed)
    val resumed = viewModel.state.value.timestampTick
    viewModel.onEvent(ChatListEvent.ScreenPaused)

    assertThat(resumed).isEqualTo(initial + 1)
  }

  @Test
  fun `timestamps stop ticking once the screen is paused`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    viewModel.onEvent(ChatListEvent.ScreenResumed)
    viewModel.onEvent(ChatListEvent.ScreenPaused)
    val paused = viewModel.state.value.timestampTick

    advanceTimeBy(5.minutes)

    assertThat(viewModel.state.value.timestampTick).isEqualTo(paused)
  }

  @Test
  fun `resuming twice does not tick twice as fast`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    viewModel.onEvent(ChatListEvent.ScreenResumed)
    viewModel.onEvent(ChatListEvent.ScreenResumed)
    val resumed = viewModel.state.value.timestampTick

    advanceTimeBy(1.minutes + 1.seconds)

    assertThat(viewModel.state.value.timestampTick).isEqualTo(resumed + 1)
    viewModel.onEvent(ChatListEvent.ScreenPaused)
  }

  @Test
  fun `the first time the app is foregrounded after it starts, the list is left alone`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    viewModel.onEvent(ChatListEvent.AppForegrounded)

    verify(exactly = 0) { ChatListRepository.notifyChatListChanged() }
  }

  @Test
  fun `coming back to the foreground reloads the list`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    viewModel.onEvent(ChatListEvent.AppForegrounded)
    viewModel.onEvent(ChatListEvent.AppForegrounded)

    verify(exactly = 1) { ChatListRepository.notifyChatListChanged() }
  }

  @Test
  fun `the archive reloads on foreground once the chat list has used up the cold start`() = runTest(testDispatcher) {
    ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle).onEvent(ChatListEvent.AppForegrounded)
    val archive = ChatListViewModel(isArchived = true, savedStateHandle = SavedStateHandle())

    archive.onEvent(ChatListEvent.AppForegrounded)

    verify(exactly = 1) { ChatListRepository.notifyChatListChanged() }
  }

  @Test
  fun `a change to someone in a loaded chat reloads the list`() = runTest(testDispatcher) {
    ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)
    rows.value = listOf(thread(1), thread(2), null)

    verify { ChatListRepository.getRecipientChanges(setOf(thread(1).recipientId, thread(2).recipientId)) }

    recipientChanges.emit(Unit)

    verify(exactly = 1) { controller.onDataInvalidated() }
  }

  @Test
  fun `the selected folder survives the view model being recreated`() = runTest(testDispatcher) {
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(FAMILY))
    ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle).onEvent(ChatListEvent.FolderClicked(2))

    val recreated = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    assertThat(recreated.state.value.folders.map { it.isSelected }).containsExactly(false, true)
  }

  @Test
  fun `a recreated view model shows the saved folders before they are loaded again`() = runTest(testDispatcher) {
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(FAMILY))
    ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle).onEvent(ChatListEvent.FolderClicked(2))
    coEvery { ChatListRepository.getFolders() } coAnswers { CompletableDeferred<List<ChatListFolderData>>().await() }

    val recreated = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    assertThat(recreated.state.value.folders.map { it.id }).containsExactly(1L, 2L)
    verify { ChatListRepository.createPagedData(FAMILY, UNFILTERED, false, emptyList()) }
  }

  @Test
  fun `AvatarClicked shows the person for a one to one chat and the settings for a group`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)
    val actions = collectActions(viewModel)
    rows.value = listOf(thread(1), thread(2, isPushGroup = true))

    viewModel.onEvent(ChatListEvent.AvatarClicked(1))
    viewModel.onEvent(ChatListEvent.AvatarClicked(2))

    assertThat(actions).containsExactly(
      ChatListAction.ShowRecipientSheet(thread(1).recipientId),
      ChatListAction.OpenConversationSettings(thread(2).recipientId)
    )
  }

  @Test
  fun `ActiveConversationChanged tracks the chat open beside the list`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    viewModel.onEvent(ChatListEvent.ActiveConversationChanged(RecipientId.from(7)))
    assertThat(viewModel.state.value.activeRecipientId).isEqualTo(RecipientId.from(7))

    viewModel.onEvent(ChatListEvent.ActiveConversationChanged(null))
    assertThat(viewModel.state.value.activeRecipientId).isNull()
  }

  @Test
  fun `onboarding is finished once the list is six rows long`() = runTest(testDispatcher) {
    ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    rows.value = (1L..5L).map { thread(it) }
    coVerify(exactly = 0) { ChatListRepository.finishOnboardingIfNeeded() }

    rows.value = (1L..6L).map { thread(it) }
    rows.value = (1L..7L).map { thread(it) }
    coVerify(exactly = 1) { ChatListRepository.finishOnboardingIfNeeded() }
  }

  @Test
  fun `the chat list checks whether the user needs onboarding, and the archive does not`() = runTest(testDispatcher) {
    ChatListViewModel(isArchived = true, savedStateHandle = savedStateHandle)
    coVerify(exactly = 0) { ChatListRepository.startOnboardingIfNoChats() }

    ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)
    coVerify(exactly = 1) { ChatListRepository.startOnboardingIfNoChats() }
  }

  @Test
  fun `the archive does not finish onboarding`() = runTest(testDispatcher) {
    ChatListViewModel(isArchived = true, savedStateHandle = savedStateHandle)

    rows.value = (1L..8L).map { thread(it) }

    coVerify(exactly = 0) { ChatListRepository.finishOnboardingIfNeeded() }
  }

  @Test
  fun `VisibleRowsChanged asks for data around both ends of what is on screen`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    viewModel.onEvent(ChatListEvent.VisibleRowsChanged(firstIndex = 30, lastIndex = 41))

    verify { controller.onDataNeededAroundIndex(30) }
    verify { controller.onDataNeededAroundIndex(41) }
  }

  @Test
  fun `ThreadClicked opens that chat`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)
    val actions = collectActions(viewModel)
    rows.value = listOf(thread(1), thread(2, distributionType = 7))

    viewModel.onEvent(ChatListEvent.ThreadClicked(2))

    assertThat(actions).containsExactly(ChatListAction.OpenConversation(thread(2).recipientId, 2, 7))
  }

  @Test
  fun `long-pressing a chat opens its menu, and only one menu opens at a time`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1), thread(2))

    viewModel.onEvent(ChatListEvent.ThreadLongClicked(1))
    viewModel.onEvent(ChatListEvent.ThreadLongClicked(2))
    assertThat(viewModel.state.value.contextMenuThreadId).isEqualTo(1L)

    viewModel.onEvent(ChatListEvent.ContextMenuDismissed)
    assertThat(viewModel.state.value.contextMenuThreadId).isNull()
  }

  @Test
  fun `Select starts a selection with that chat and offers what can be done to it`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1, unreadCount = 2), thread(2))
    viewModel.onEvent(ChatListEvent.ThreadLongClicked(1))

    viewModel.onEvent(ChatListEvent.ContextMenuActionClicked(1, ChatListMenuAction.SELECT))

    assertThat(viewModel.state.value.contextMenuThreadId).isNull()
    assertThat(viewModel.state.value.selection).isEqualTo(setOf(1L))
    assertThat(viewModel.state.value.selectionActions).isEqualTo(
      ChatListMenus.selectionBar(listOf(thread(1, unreadCount = 2)), isArchived = false, pinnedCount = 0, pinLimit = 4)
    )
  }

  @Test
  fun `while selecting, taps and long presses toggle chats instead of opening them`() = runTest(testDispatcher) {
    val viewModel = selecting(thread(1), thread(2), selected = setOf(1L))
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.ThreadClicked(2))
    assertThat(viewModel.state.value.selection).isEqualTo(setOf(1L, 2L))

    viewModel.onEvent(ChatListEvent.ThreadLongClicked(1))
    assertThat(viewModel.state.value.selection).isEqualTo(setOf(2L))
    assertThat(viewModel.state.value.contextMenuThreadId).isNull()
    assertThat(actions).isEmpty()
  }

  @Test
  fun `deselecting the last chat leaves selection mode`() = runTest(testDispatcher) {
    val viewModel = selecting(thread(1), selected = setOf(1L))

    viewModel.onEvent(ChatListEvent.ThreadClicked(1))

    assertThat(viewModel.state.value.isSelecting).isFalse()
    assertThat(viewModel.state.value.selectionActions).isEmpty()
  }

  @Test
  fun `SelectionClosed leaves selection mode`() = runTest(testDispatcher) {
    val viewModel = selecting(thread(1), thread(2), selected = setOf(1L, 2L))

    viewModel.onEvent(ChatListEvent.SelectionClosed)

    assertThat(viewModel.state.value.selection).isEmpty()
  }

  @Test
  fun `what the selection offers follows the chats as they change`() = runTest(testDispatcher) {
    val viewModel = selecting(thread(1, unreadCount = 2), selected = setOf(1L))
    assertThat(viewModel.state.value.selectionActions.first()).isEqualTo(ChatListMenuAction.MARK_READ)

    rows.value = listOf(thread(1))

    assertThat(viewModel.state.value.selectionActions.first()).isEqualTo(ChatListMenuAction.MARK_UNREAD)
  }

  @Test
  fun `pinning is offered to the selection only while there is room for more pins`() = runTest(testDispatcher) {
    val viewModel = selecting(thread(1), selected = setOf(1L))
    assertThat(viewModel.state.value.selectionActions).contains(ChatListMenuAction.PIN)

    pinnedCount.value = 4

    assertThat(viewModel.state.value.selectionActions).doesNotContain(ChatListMenuAction.PIN)
  }

  @Test
  fun `Select all selects every chat in the list, loaded or not`() = runTest(testDispatcher) {
    coEvery { ChatListRepository.getAllThreads(ALL_CHATS, UNFILTERED, false) } returns listOf(thread(1), thread(2), thread(3))
    val viewModel = selecting(thread(1), null, selected = setOf(1L))

    viewModel.onEvent(ChatListEvent.SelectionActionClicked(ChatListMenuAction.SELECT_ALL))

    assertThat(viewModel.state.value.selection).isEqualTo(setOf(1L, 2L, 3L))
  }

  @Test
  fun `marking read and unread act on the chats and leave selection mode`() = runTest(testDispatcher) {
    val viewModel = selecting(thread(1, unreadCount = 1), thread(2), selected = setOf(1L, 2L))

    viewModel.onEvent(ChatListEvent.SelectionActionClicked(ChatListMenuAction.MARK_READ))
    coVerify { ChatListRepository.markRead(setOf(1L, 2L)) }
    assertThat(viewModel.state.value.isSelecting).isFalse()

    viewModel.onEvent(ChatListEvent.ContextMenuActionClicked(2, ChatListMenuAction.MARK_UNREAD))
    coVerify { ChatListRepository.markUnread(setOf(2L)) }
  }

  @Test
  fun `pinning pins only the chats that are not pinned yet`() = runTest(testDispatcher) {
    val viewModel = selecting(thread(1, isPinned = true), thread(2), selected = setOf(1L, 2L))

    viewModel.onEvent(ChatListEvent.SelectionActionClicked(ChatListMenuAction.PIN))

    coVerify { ChatListRepository.pin(setOf(2L)) }
    assertThat(viewModel.state.value.isSelecting).isFalse()
  }

  @Test
  fun `pinning past the limit says so instead`() = runTest(testDispatcher) {
    pinnedCount.value = 3
    val viewModel = selecting(thread(1), thread(2), selected = setOf(1L, 2L))
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.SelectionActionClicked(ChatListMenuAction.PIN))

    coVerify(exactly = 0) { ChatListRepository.pin(any()) }
    assertThat(actions).containsExactly(ChatListAction.ShowPinLimitNotice(4))
    assertThat(viewModel.state.value.isSelecting).isFalse()
  }

  @Test
  fun `unpinning unpins the chats`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1, isPinned = true))

    viewModel.onEvent(ChatListEvent.ContextMenuActionClicked(1, ChatListMenuAction.UNPIN))

    coVerify { ChatListRepository.unpin(setOf(1L)) }
  }

  @Test
  fun `muting asks for how long, then mutes the people in those chats`() = runTest(testDispatcher) {
    val viewModel = selecting(thread(1), thread(2), selected = setOf(1L, 2L))
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.SelectionActionClicked(ChatListMenuAction.MUTE))
    assertThat(actions).containsExactly(ChatListAction.ShowMuteDialog(setOf(1L, 2L)))
    assertThat(viewModel.state.value.isSelecting).isTrue()

    viewModel.onEvent(ChatListEvent.MuteUntilSelected(setOf(1L, 2L), until = 9000))

    coVerify { ChatListRepository.setMutedUntil(listOf(thread(1).recipientId, thread(2).recipientId), 9000) }
    assertThat(viewModel.state.value.isSelecting).isFalse()
    assertThat(viewModel.state.value.dialog).isEqualTo(ChatListState.Dialog.None)
  }

  @Test
  fun `the screen is held while chats are muted`() = runTest(testDispatcher) {
    val muted = CompletableDeferred<Unit>()
    coEvery { ChatListRepository.setMutedUntil(any(), any()) } coAnswers { muted.await() }
    val viewModel = loaded(thread(1))

    viewModel.onEvent(ChatListEvent.ContextMenuActionClicked(1, ChatListMenuAction.UNMUTE))
    assertThat(viewModel.state.value.dialog).isEqualTo(ChatListState.Dialog.Working)

    muted.complete(Unit)
    assertThat(viewModel.state.value.dialog).isEqualTo(ChatListState.Dialog.None)
    coVerify { ChatListRepository.setMutedUntil(listOf(thread(1).recipientId), 0) }
  }

  @Test
  fun `archiving one chat does it straight away and offers to undo`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1))
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.ContextMenuActionClicked(1, ChatListMenuAction.ARCHIVE))

    coVerify { ChatListRepository.setArchived(setOf(1L), true) }
    assertThat(actions).containsExactly(ChatListAction.ShowArchivedNotice(setOf(1L)))
  }

  @Test
  fun `archiving several chats holds the screen until it is done`() = runTest(testDispatcher) {
    val archived = CompletableDeferred<Unit>()
    coEvery { ChatListRepository.setArchived(any(), any()) } coAnswers { archived.await() }
    val viewModel = selecting(thread(1), thread(2), selected = setOf(1L, 2L))

    viewModel.onEvent(ChatListEvent.SelectionActionClicked(ChatListMenuAction.ARCHIVE))
    assertThat(viewModel.state.value.dialog).isEqualTo(ChatListState.Dialog.Working)

    archived.complete(Unit)
    assertThat(viewModel.state.value.dialog).isEqualTo(ChatListState.Dialog.None)
    assertThat(viewModel.state.value.isSelecting).isFalse()
  }

  @Test
  fun `undoing an archive unarchives, which can itself be undone`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1))
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.ArchiveUndone(setOf(1L)))
    coVerify { ChatListRepository.setArchived(setOf(1L), false) }
    assertThat(actions).containsExactly(ChatListAction.ShowUnarchivedNotice(setOf(1L)))

    viewModel.onEvent(ChatListEvent.UnarchiveUndone(setOf(1L)))
    coVerify { ChatListRepository.setArchived(setOf(1L), true) }
  }

  @Test
  fun `unarchiving from the archive offers to undo`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = true, savedStateHandle = savedStateHandle)
    val actions = collectActions(viewModel)
    rows.value = listOf(thread(1, isArchived = true))

    viewModel.onEvent(ChatListEvent.ContextMenuActionClicked(1, ChatListMenuAction.UNARCHIVE))

    coVerify { ChatListRepository.setArchived(setOf(1L), false) }
    assertThat(actions).containsExactly(ChatListAction.ShowUnarchivedNotice(setOf(1L)))
  }

  @Test
  fun `deleting asks first, saying whether a group or linked devices are involved`() = runTest(testDispatcher) {
    every { ChatListRepository.isMultiDevice() } returns true
    val viewModel = selecting(thread(1), thread(2, isActiveGroup = true), selected = setOf(1L, 2L))

    viewModel.onEvent(ChatListEvent.SelectionActionClicked(ChatListMenuAction.DELETE))

    assertThat(viewModel.state.value.dialog).isEqualTo(
      ChatListState.Dialog.ConfirmDelete(threadIds = setOf(1L, 2L), isMultiDevice = true, containsActiveGroup = true)
    )
    coVerify(exactly = 0) { ChatListRepository.delete(any()) }
  }

  @Test
  fun `confirming a delete holds the screen, deletes, and leaves selection mode`() = runTest(testDispatcher) {
    val deleted = CompletableDeferred<Unit>()
    coEvery { ChatListRepository.delete(any()) } coAnswers { deleted.await() }
    val viewModel = selecting(thread(1), thread(2), selected = setOf(1L, 2L))
    viewModel.onEvent(ChatListEvent.SelectionActionClicked(ChatListMenuAction.DELETE))

    viewModel.onEvent(ChatListEvent.DeleteConfirmed)
    assertThat(viewModel.state.value.dialog).isEqualTo(ChatListState.Dialog.Deleting(count = 2))

    deleted.complete(Unit)
    coVerify { ChatListRepository.delete(setOf(1L, 2L)) }
    assertThat(viewModel.state.value.dialog).isEqualTo(ChatListState.Dialog.None)
    assertThat(viewModel.state.value.isSelecting).isFalse()
  }

  @Test
  fun `dismissing the delete question deletes nothing and keeps the selection`() = runTest(testDispatcher) {
    val viewModel = selecting(thread(1), selected = setOf(1L))
    viewModel.onEvent(ChatListEvent.SelectionActionClicked(ChatListMenuAction.DELETE))

    viewModel.onEvent(ChatListEvent.DialogDismissed)
    viewModel.onEvent(ChatListEvent.DeleteConfirmed)

    assertThat(viewModel.state.value.dialog).isEqualTo(ChatListState.Dialog.None)
    assertThat(viewModel.state.value.selection).isEqualTo(setOf(1L))
    coVerify(exactly = 0) { ChatListRepository.delete(any()) }
  }

  @Test
  fun `adding to a folder offers the folders, and leaves selection mode once that is done with`() = runTest(testDispatcher) {
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(FAMILY))
    val viewModel = selecting(thread(1), thread(2), selected = setOf(1L, 2L))
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.SelectionActionClicked(ChatListMenuAction.ADD_TO_FOLDER))
    assertThat(actions).containsExactly(ChatListAction.ShowAddToFolderSheet(folders = listOf(ALL_CHATS, FAMILY), threads = listOf(thread(1), thread(2))))
    assertThat(viewModel.state.value.isSelecting).isTrue()

    viewModel.onEvent(ChatListEvent.AddToFolderSheetDismissed)
    assertThat(viewModel.state.value.isSelecting).isFalse()
  }

  @Test
  fun `adding to a folder leaves out the selected chats that folders cannot hold`() = runTest(testDispatcher) {
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(FAMILY))
    val releaseNotes = thread(2, isIndividual = false, isPushV2Group = false)
    val viewModel = selecting(thread(1), releaseNotes, selected = setOf(1L, 2L))
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.SelectionActionClicked(ChatListMenuAction.ADD_TO_FOLDER))

    assertThat(actions).containsExactly(ChatListAction.ShowAddToFolderSheet(folders = listOf(ALL_CHATS, FAMILY), threads = listOf(thread(1))))
  }

  @Test
  fun `removing from a folder takes the chat out of the folder on show`() = runTest(testDispatcher) {
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(FAMILY))
    val viewModel = loaded(thread(1))
    assertThat(viewModel.state.value.isAllChatsFolder).isTrue()

    viewModel.onEvent(ChatListEvent.FolderClicked(2))
    assertThat(viewModel.state.value.isAllChatsFolder).isFalse()

    viewModel.onEvent(ChatListEvent.ContextMenuActionClicked(1, ChatListMenuAction.REMOVE_FROM_FOLDER))
    coVerify { ChatListRepository.removeFromFolder(2, 1) }
  }

  @Test
  fun `opening incognito opens the chat that way`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1, distributionType = 7))
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.ContextMenuActionClicked(1, ChatListMenuAction.OPEN_INCOGNITO))

    assertThat(actions).containsExactly(ChatListAction.OpenConversation(thread(1).recipientId, 1, 7, isIncognito = true))
  }

  @Test
  fun `whether incognito is offered is read again when the screen resumes`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1))
    assertThat(viewModel.state.value.isIncognitoEnabled).isFalse()

    every { ChatListRepository.isIncognitoEnabled() } returns true
    viewModel.onEvent(ChatListEvent.ScreenResumed)

    assertThat(viewModel.state.value.isIncognitoEnabled).isTrue()
    viewModel.onEvent(ChatListEvent.ScreenPaused)
  }

  @Test
  fun `swiping a chat away archives it and offers to undo, remembering what was pinned`() = runTest(testDispatcher) {
    coEvery { ChatListRepository.archive(1) } returns listOf(1L, 5L)
    val viewModel = loaded(thread(1, isPinned = true))
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.ThreadSwiped(1))

    assertThat(actions).containsExactly(ChatListAction.ShowSwipeArchivedNotice(threadId = 1, pinnedThreadIds = listOf(1L, 5L)))
  }

  @Test
  fun `undoing a swiped archive brings the chat back with its pins`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(2))

    viewModel.onEvent(ChatListEvent.SwipeArchiveUndone(threadId = 1, pinnedThreadIds = listOf(1L, 5L)))

    coVerify { ChatListRepository.unarchive(1, listOf(1L, 5L)) }
  }

  @Test
  fun `swiping a chat away in the archive moves it back to the chat list, which can be undone`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = true, savedStateHandle = savedStateHandle)
    val actions = collectActions(viewModel)
    rows.value = listOf(thread(1, isArchived = true))

    viewModel.onEvent(ChatListEvent.ThreadSwiped(1))
    coVerify { ChatListRepository.unarchive(1, null) }
    assertThat(actions).containsExactly(ChatListAction.ShowSwipeUnarchivedNotice(threadId = 1))

    viewModel.onEvent(ChatListEvent.SwipeUnarchiveUndone(1))
    coVerify { ChatListRepository.archive(1) }
  }

  @Test
  fun `rows start a new generation with each folder, and keep it as they change`() = runTest(testDispatcher) {
    folders = listOf(ChatListFolderData(ALL_CHATS), ChatListFolderData(FAMILY))
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)
    val initial = viewModel.state.value.rowsGeneration

    rows.value = listOf(thread(1))
    val first = viewModel.state.value.rowsGeneration
    assertThat(first).isEqualTo(initial + 1)

    rows.value = listOf(thread(1), thread(2))
    assertThat(viewModel.state.value.rowsGeneration).isEqualTo(first)

    viewModel.onEvent(ChatListEvent.FolderClicked(2))
    assertThat(viewModel.state.value.rowsGeneration).isEqualTo(first + 1)
  }

  @Test
  fun `pulling the latch open filters to unread chats and pages them`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1))

    viewModel.onEvent(ChatListEvent.FilterPullStateChanged(FilterPullState.OPENING, ConversationFilterSource.DRAG))

    assertThat(viewModel.state.value.filter).isEqualTo(ConversationFilter.UNREAD)
    verify { ChatListRepository.createPagedData(ALL_CHATS, ConversationFilterRequest(ConversationFilter.UNREAD, ConversationFilterSource.DRAG), false, any()) }
  }

  @Test
  fun `the latch closing removes the filter`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1))
    viewModel.onEvent(ChatListEvent.FilterPullStateChanged(FilterPullState.OPENING, ConversationFilterSource.DRAG))

    viewModel.onEvent(ChatListEvent.FilterPullStateChanged(FilterPullState.CLOSING, ConversationFilterSource.DRAG))

    assertThat(viewModel.state.value.filter).isEqualTo(ConversationFilter.OFF)
  }

  @Test
  fun `the stages in between leave the filter as it is`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1))

    listOf(FilterPullState.OPEN_APEX, FilterPullState.CANCELING, FilterPullState.CLOSED, FilterPullState.OPEN, FilterPullState.CLOSE_APEX).forEach {
      viewModel.onEvent(ChatListEvent.FilterPullStateChanged(it, ConversationFilterSource.DRAG))
    }

    assertThat(viewModel.state.value.filter).isEqualTo(ConversationFilter.OFF)
    verify(exactly = 1) { ChatListRepository.createPagedData(any(), any(), any(), any()) }
  }

  @Test
  fun `pulling the latch all the way by hand is noted, opening it from the menu is not`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1))

    viewModel.onEvent(ChatListEvent.FilterPullStateChanged(FilterPullState.OPEN_APEX, ConversationFilterSource.OVERFLOW))
    verify(exactly = 0) { ChatListRepository.onFilterPulledOpen() }

    viewModel.onEvent(ChatListEvent.FilterPullStateChanged(FilterPullState.OPEN_APEX, ConversationFilterSource.DRAG))
    verify(exactly = 1) { ChatListRepository.onFilterPulledOpen() }
  }

  @Test
  fun `the toolbar's menu turns the filter on and off`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1))

    viewModel.onEvent(ChatListEvent.ToolbarFilterChanged(ConversationFilter.UNREAD))
    assertThat(viewModel.state.value.filter).isEqualTo(ConversationFilter.UNREAD)
    verify { ChatListRepository.createPagedData(ALL_CHATS, ConversationFilterRequest(ConversationFilter.UNREAD, ConversationFilterSource.OVERFLOW), false, any()) }

    viewModel.onEvent(ChatListEvent.ToolbarFilterChanged(ConversationFilter.OFF))
    assertThat(viewModel.state.value.filter).isEqualTo(ConversationFilter.OFF)
  }

  @Test
  fun `being told about a filter that is already on does not change how it was turned on`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1))
    viewModel.onEvent(ChatListEvent.FilterPullStateChanged(FilterPullState.OPENING, ConversationFilterSource.DRAG))

    viewModel.onEvent(ChatListEvent.ToolbarFilterChanged(ConversationFilter.UNREAD))

    verify(exactly = 0) { ChatListRepository.createPagedData(any(), ConversationFilterRequest(ConversationFilter.UNREAD, ConversationFilterSource.OVERFLOW), any(), any()) }
  }

  @Test
  fun `ClearFilterClicked removes the filter`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1))
    viewModel.onEvent(ChatListEvent.ToolbarFilterChanged(ConversationFilter.UNREAD))

    viewModel.onEvent(ChatListEvent.ClearFilterClicked)

    assertThat(viewModel.state.value.filter).isEqualTo(ConversationFilter.OFF)
  }

  @Test
  fun `a filter set before the folders are known is applied once they are`() = runTest(testDispatcher) {
    val loadedFolders = CompletableDeferred<List<ChatListFolderData>>()
    coEvery { ChatListRepository.getFolders() } coAnswers { loadedFolders.await() }
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    viewModel.onEvent(ChatListEvent.ToolbarFilterChanged(ConversationFilter.UNREAD))
    assertThat(viewModel.state.value.filter).isEqualTo(ConversationFilter.UNREAD)
    verify(exactly = 0) { ChatListRepository.createPagedData(any(), any(), any(), any()) }

    loadedFolders.complete(folders)
    verify { ChatListRepository.createPagedData(ALL_CHATS, ConversationFilterRequest(ConversationFilter.UNREAD, ConversationFilterSource.OVERFLOW), false, any()) }
  }

  @Test
  fun `the filter survives the view model being recreated`() = runTest(testDispatcher) {
    loaded(thread(1)).onEvent(ChatListEvent.FilterPullStateChanged(FilterPullState.OPENING, ConversationFilterSource.DRAG))

    val recreated = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    assertThat(recreated.state.value.filter).isEqualTo(ConversationFilter.UNREAD)
  }

  @Test
  fun `results take over from the list once something is typed into the search`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1))

    viewModel.onEvent(ChatListEvent.SearchOpened)
    assertThat(viewModel.state.value.isSearchOpen).isTrue()
    assertThat(viewModel.state.value.isShowingSearchResults).isFalse()

    viewModel.onEvent(ChatListEvent.SearchQueryChanged("  miles "))
    assertThat(viewModel.state.value.searchQuery).isEqualTo("miles")
    assertThat(viewModel.state.value.isShowingSearchResults).isTrue()

    viewModel.onEvent(ChatListEvent.SearchQueryChanged("   "))
    assertThat(viewModel.state.value.isShowingSearchResults).isFalse()
  }

  @Test
  fun `closing the search goes back to the list and drops the search's limits`() = runTest(testDispatcher) {
    val viewModel = searching("miles")
    viewModel.onEvent(ChatListEvent.SearchFilterChanged(SearchFilter(startDate = 5)))

    viewModel.onEvent(ChatListEvent.SearchClosed)

    assertThat(viewModel.state.value.isSearchOpen).isFalse()
    assertThat(viewModel.state.value.searchQuery).isEqualTo("")
    assertThat(viewModel.state.value.searchFilter).isEqualTo(SearchFilter.EMPTY)
  }

  @Test
  fun `going back while searching ends the search and takes the toolbar out of search`() = runTest(testDispatcher) {
    val viewModel = searching("miles")
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.SearchBackPressed)

    assertThat(viewModel.state.value.isSearchOpen).isFalse()
    assertThat(actions).containsExactly(ChatListAction.CloseToolbarSearch)
  }

  @Test
  fun `a message being sent ends a search, and is ignored otherwise`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1))
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.MessageSent)
    assertThat(actions).isEmpty()

    viewModel.onEvent(ChatListEvent.SearchOpened)
    viewModel.onEvent(ChatListEvent.MessageSent)
    assertThat(actions).containsExactly(ChatListAction.CloseToolbarSearch)
    assertThat(viewModel.state.value.isSearchOpen).isFalse()
  }

  @Test
  fun `the search's limits are offered for changing, and kept once chosen`() = runTest(testDispatcher) {
    val viewModel = searching("miles")
    val actions = collectActions(viewModel)
    val filter = SearchFilter(startDate = 5, endDate = 9, author = RecipientId.from(3))

    viewModel.onEvent(ChatListEvent.SearchFilterChanged(filter))
    viewModel.onEvent(ChatListEvent.SearchFilterClicked)

    assertThat(viewModel.state.value.searchFilter).isEqualTo(filter)
    assertThat(actions).containsExactly(ChatListAction.ShowSearchFilterSheet(filter))
  }

  @Test
  fun `tapping a chat among the results opens it and puts the keyboard away`() = runTest(testDispatcher) {
    val viewModel = searching("miles")
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.SearchThreadClicked(RecipientId.from(3), threadId = 8, distributionType = 7))

    assertThat(actions).containsExactly(ChatListAction.OpenConversation(RecipientId.from(3), 8, 7, hideKeyboard = true))
  }

  @Test
  fun `tapping a message among the results opens its chat at that message`() = runTest(testDispatcher) {
    coEvery { ChatListRepository.getMessagePosition(8, 1234) } returns 42
    val viewModel = searching("miles")
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.SearchMessageClicked(RecipientId.from(3), threadId = 8, receivedTimestamp = 1234))

    assertThat(actions).containsExactly(
      ChatListAction.OpenConversation(RecipientId.from(3), 8, ThreadTable.DistributionTypes.DEFAULT, startingPosition = 42, hideKeyboard = true)
    )
  }

  @Test
  fun `tapping a contact among the results opens their chat, if they have one`() = runTest(testDispatcher) {
    coEvery { ChatListRepository.getThreadIdFor(RecipientId.from(3)) } returns 8
    val viewModel = searching("miles")
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.SearchContactClicked(RecipientId.from(3)))
    viewModel.onEvent(ChatListEvent.SearchContactClicked(RecipientId.from(4)))

    assertThat(actions).containsExactly(
      ChatListAction.OpenConversation(RecipientId.from(3), 8, ThreadTable.DistributionTypes.DEFAULT, hideKeyboard = true),
      ChatListAction.OpenConversation(RecipientId.from(4), -1, ThreadTable.DistributionTypes.DEFAULT, hideKeyboard = true)
    )
  }

  @Test
  fun `actions on a chat among the results work on chats that are not in the list`() = runTest(testDispatcher) {
    val viewModel = searching("miles")

    viewModel.onEvent(ChatListEvent.SearchContextMenuActionClicked(thread(77), ChatListMenuAction.MARK_UNREAD))

    coVerify { ChatListRepository.markUnread(setOf(77L)) }
  }

  @Test
  fun `a chat among the results that is not in the list can be muted and unmuted`() = runTest(testDispatcher) {
    val viewModel = searching("miles")

    viewModel.onEvent(ChatListEvent.SearchContextMenuActionClicked(thread(77), ChatListMenuAction.MUTE))
    viewModel.onEvent(ChatListEvent.MuteUntilSelected(setOf(77L), until = 9000))
    viewModel.onEvent(ChatListEvent.SearchContextMenuActionClicked(thread(77), ChatListMenuAction.UNMUTE))

    coVerify { ChatListRepository.setMutedUntil(listOf(thread(77).recipientId), 9000) }
    coVerify { ChatListRepository.setMutedUntil(listOf(thread(77).recipientId), 0) }
  }

  @Test
  fun `the archive does not open while chats are being selected`() = runTest(testDispatcher) {
    val viewModel = selecting(thread(1), thread(2), selected = setOf(1L))
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.ArchivedChatsClicked)

    assertThat(actions).isEmpty()
  }

  @Test
  fun `a chat that leaves the list takes its open menu with it`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1), thread(2))
    viewModel.onEvent(ChatListEvent.ThreadLongClicked(1))

    rows.value = listOf(thread(2))

    assertThat(viewModel.state.value.contextMenuThreadId).isNull()
  }

  @Test
  fun `a slow change does not hold up the events behind it`() = runTest(testDispatcher) {
    val marked = CompletableDeferred<Unit>()
    coEvery { ChatListRepository.markUnread(any()) } coAnswers { marked.await() }
    val viewModel = loaded(thread(1), thread(2))
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.ContextMenuActionClicked(1, ChatListMenuAction.MARK_UNREAD))
    viewModel.onEvent(ChatListEvent.FolderSettingsClicked)
    val whileWaiting = actions.toList()
    marked.complete(Unit)

    assertThat(whileWaiting).containsExactly(ChatListAction.OpenChatFolderSettings)
  }

  @Test
  fun `how the filter was turned on is kept for the search to use`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1))

    viewModel.onEvent(ChatListEvent.ToolbarFilterChanged(ConversationFilter.UNREAD))

    assertThat(viewModel.state.value.filterSource).isEqualTo(ConversationFilterSource.OVERFLOW)
  }

  @Test
  fun `each time the screen is put up the username is checked and the rating prompt is given its chance`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1))
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.ScreenShown)

    verify { ChatListRepository.refreshOwnProfileIfUsernameOutOfSync() }
    assertThat(actions).containsExactly(ChatListAction.ShowRatingPromptIfDue)
  }

  @Test
  fun `a failed check of the user's own keys is brought up when the screen is put up`() = runTest(testDispatcher) {
    every { ChatListRepository.shouldShowSelfVerificationFailure() } returns true
    val viewModel = loaded(thread(1))
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.ScreenShown)

    assertThat(actions).containsExactly(ChatListAction.ShowSelfVerificationFailureSheet, ChatListAction.ShowRatingPromptIfDue)
  }

  @Test
  fun `resuming with nothing outstanding prompts for nothing`() = runTest(testDispatcher) {
    val viewModel = loaded(thread(1))
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.ScreenResumed)

    verify { ChatListRepository.onScreenResumed() }
    assertThat(actions).isEmpty()
    viewModel.onEvent(ChatListEvent.ScreenPaused)
  }

  @Test
  fun `resuming brings up whatever is outstanding`() = runTest(testDispatcher) {
    val badge = mockk<Badge>()
    every { ChatListRepository.needsRecaptcha() } returns true
    every { ChatListRepository.consumeUnexpectedDonationCancellation() } returns true
    every { ChatListRepository.consumeExpiredBoostBadge() } returns badge
    val viewModel = loaded(thread(1))
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.ScreenResumed)

    assertThat(actions).containsExactly(
      ChatListAction.ShowRecaptchaSheet,
      ChatListAction.ShowDonationCanceledSheet,
      ChatListAction.ShowExpiredBadgeSheet(badge)
    )
    viewModel.onEvent(ChatListEvent.ScreenPaused)
  }

  @Test
  fun `ThreadClicked for a chat that is no longer listed does nothing`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)
    val actions = collectActions(viewModel)
    rows.value = listOf(thread(1))

    viewModel.onEvent(ChatListEvent.ThreadClicked(2))

    assertThat(actions).isEmpty()
  }

  @Test
  fun `ArchivedChatsClicked opens the archive`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.ArchivedChatsClicked)

    assertThat(actions).containsExactly(ChatListAction.OpenArchive)
  }

  @Test
  fun `FolderSettingsClicked opens chat folder settings`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)
    val actions = collectActions(viewModel)

    viewModel.onEvent(ChatListEvent.FolderSettingsClicked)

    assertThat(actions).containsExactly(ChatListAction.OpenChatFolderSettings)
  }

  @Test
  fun `ClearFilterClicked on an unfiltered list does not page again`() = runTest(testDispatcher) {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)

    viewModel.onEvent(ChatListEvent.ClearFilterClicked)

    verify(exactly = 1) { ChatListRepository.createPagedData(any(), any(), any(), any()) }
    assertThat(viewModel.state.value.isArchived).isEqualTo(false)
  }

  private fun loaded(vararg threads: ChatListRow?): ChatListViewModel {
    val viewModel = ChatListViewModel(isArchived = false, savedStateHandle = savedStateHandle)
    rows.value = threads.toList()
    return viewModel
  }

  private fun searching(query: String): ChatListViewModel {
    val viewModel = loaded(thread(1))
    viewModel.onEvent(ChatListEvent.SearchOpened)
    viewModel.onEvent(ChatListEvent.SearchQueryChanged(query))
    return viewModel
  }

  private fun selecting(vararg threads: ChatListRow?, selected: Set<Long>): ChatListViewModel {
    val viewModel = loaded(*threads)
    viewModel.onEvent(ChatListEvent.ContextMenuActionClicked(selected.first(), ChatListMenuAction.SELECT))
    selected.drop(1).forEach { viewModel.onEvent(ChatListEvent.ThreadClicked(it)) }
    return viewModel
  }

  private fun TestScope.collectActions(viewModel: ChatListViewModel): List<ChatListAction> {
    val actions = mutableListOf<ChatListAction>()
    backgroundScope.launch { viewModel.actions.toList(actions) }
    return actions
  }
}
