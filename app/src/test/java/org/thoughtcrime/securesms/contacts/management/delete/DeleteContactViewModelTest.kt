/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.contacts.management.delete

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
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
import org.signal.contactmanagement.delete.DeleteContactAction
import org.signal.contactmanagement.delete.DeleteContactEvent
import org.signal.contactmanagement.delete.DeleteContactState.Dialog
import org.signal.contactmanagement.delete.DeleteContactState.Stage
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository.DeleteEligibility
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository.DeleteResult
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository.LeaveGroupsResult
import org.thoughtcrime.securesms.database.model.GroupRecord
import org.thoughtcrime.securesms.testing.CoroutineDispatcherRule

@OptIn(ExperimentalCoroutinesApi::class)
class DeleteContactViewModelTest {

  private val testDispatcher = UnconfinedTestDispatcher()

  @get:Rule
  val dispatcherRule = CoroutineDispatcherRule(testDispatcher)

  private val recipientId = RecipientId.from(1)
  private val repository = mockk<ContactsManagementRepository>()

  private val group1 = group(recipientId = 10, title = "Parkdale Run Club")
  private val group2 = group(recipientId = 11, title = "Photography")

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)

    coEvery { repository.getDisplayName(recipientId) } returns "Katie Hall"
    coEvery { repository.getDeleteEligibility(recipientId) } returns DeleteEligibility.Eligible
    coEvery { repository.leaveGroups(any()) } returns LeaveGroupsResult.Success
    coEvery { repository.deleteContactFromDisk(recipientId) } returns DeleteResult.Success
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `initial state has the contact's name and shared groups`() = runTest(testDispatcher) {
    coEvery { repository.getDeleteEligibility(recipientId) } returns DeleteEligibility.SharedGroups(listOf(group1, group2))

    val state = createViewModel().state.value

    assertThat(state.contactName).isEqualTo("Katie Hall")
    assertThat(state.groups.map { it.title }).containsExactly("Parkdale Run Club", "Photography")
    assertThat(state.isLoading).isFalse()
  }

  @Test
  fun `a contact that can no longer be deleted closes the screen`() = runTest(testDispatcher) {
    coEvery { repository.getDeleteEligibility(recipientId) } returns DeleteEligibility.SystemContact

    val viewModel = createViewModel()
    val actions = collectActions(viewModel.actions)

    assertThat(actions).containsExactly(DeleteContactAction.NavigateBack)
    assertThat(viewModel.state.value.isLoading).isTrue()
  }

  @Test
  fun `DeleteClicked asks for confirmation before deleting`() = runTest(testDispatcher) {
    val viewModel = createViewModel()

    viewModel.onEvent(DeleteContactEvent.DeleteClicked)

    assertThat(viewModel.state.value.dialog).isEqualTo(Dialog.ConfirmDelete)
    coVerify(exactly = 0) { repository.deleteContactFromDisk(any()) }
  }

  @Test
  fun `DialogDismissed cancels the confirmation`() = runTest(testDispatcher) {
    val viewModel = createViewModel()

    viewModel.onEvent(DeleteContactEvent.DeleteClicked)
    viewModel.onEvent(DeleteContactEvent.DialogDismissed)

    assertThat(viewModel.state.value.dialog).isEqualTo(Dialog.None)
  }

  @Test
  fun `DeleteConfirmed without shared groups deletes the contact and reports their name`() = runTest(testDispatcher) {
    val viewModel = createViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(DeleteContactEvent.DeleteClicked)
    viewModel.onEvent(DeleteContactEvent.DeleteConfirmed)

    coVerify(exactly = 0) { repository.leaveGroups(any()) }
    coVerify { repository.deleteContactFromDisk(recipientId) }
    assertThat(actions).containsExactly(DeleteContactAction.ContactDeleted("Katie Hall"))
  }

  @Test
  fun `DeleteConfirmed leaves the shared groups before deleting`() = runTest(testDispatcher) {
    coEvery { repository.getDeleteEligibility(recipientId) } returns DeleteEligibility.SharedGroups(listOf(group1, group2))

    val viewModel = createViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(DeleteContactEvent.DeleteClicked)
    viewModel.onEvent(DeleteContactEvent.DeleteConfirmed)

    val groupRecipientIds = listOf(group1.recipientId, group2.recipientId)
    coVerify { repository.leaveGroups(groupRecipientIds) }
    coVerify { repository.deleteContactFromDisk(recipientId) }
    assertThat(actions).containsExactly(DeleteContactAction.ContactDeleted("Katie Hall"))
  }

  @Test
  fun `failing to leave any group shows the network error`() = runTest(testDispatcher) {
    coEvery { repository.getDeleteEligibility(recipientId) } returns DeleteEligibility.SharedGroups(listOf(group1, group2))
    coEvery { repository.leaveGroups(any()) } returns LeaveGroupsResult.Failure

    val viewModel = createViewModel()

    viewModel.onEvent(DeleteContactEvent.DeleteClicked)
    viewModel.onEvent(DeleteContactEvent.DeleteConfirmed)

    assertThat(viewModel.state.value.dialog).isEqualTo(Dialog.NetworkError)
    coVerify(exactly = 0) { repository.deleteContactFromDisk(any()) }
  }

  @Test
  fun `leaving only some groups shows the remaining ones`() = runTest(testDispatcher) {
    coEvery { repository.getDeleteEligibility(recipientId) } returns DeleteEligibility.SharedGroups(listOf(group1, group2))
    coEvery { repository.leaveGroups(any()) } answers {
      coEvery { repository.getDeleteEligibility(recipientId) } returns DeleteEligibility.SharedGroups(listOf(group2))
      LeaveGroupsResult.Failure
    }

    val viewModel = createViewModel()

    viewModel.onEvent(DeleteContactEvent.DeleteClicked)
    viewModel.onEvent(DeleteContactEvent.DeleteConfirmed)

    assertThat(viewModel.state.value.dialog).isEqualTo(Dialog.GroupsRemain(1))
    assertThat(viewModel.state.value.groups.map { it.title }).containsExactly("Photography")
    coVerify(exactly = 0) { repository.deleteContactFromDisk(any()) }
  }

  @Test
  fun `RetryClicked leaves the remaining groups and finishes the delete`() = runTest(testDispatcher) {
    coEvery { repository.getDeleteEligibility(recipientId) } returns DeleteEligibility.SharedGroups(listOf(group1, group2))
    coEvery { repository.leaveGroups(any()) } returns LeaveGroupsResult.Failure

    val viewModel = createViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(DeleteContactEvent.DeleteClicked)
    viewModel.onEvent(DeleteContactEvent.DeleteConfirmed)

    coEvery { repository.leaveGroups(any()) } returns LeaveGroupsResult.Success
    viewModel.onEvent(DeleteContactEvent.RetryClicked)

    assertThat(actions).containsExactly(DeleteContactAction.ContactDeleted("Katie Hall"))
  }

  @Test
  fun `a delete that finds a newly shared group asks to leave it`() = runTest(testDispatcher) {
    coEvery { repository.deleteContactFromDisk(recipientId) } returns DeleteResult.NotEligible(DeleteEligibility.SharedGroups(listOf(group1)))

    val viewModel = createViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(DeleteContactEvent.DeleteClicked)
    viewModel.onEvent(DeleteContactEvent.DeleteConfirmed)

    assertThat(viewModel.state.value.dialog).isEqualTo(Dialog.GroupsRemain(1))
    assertThat(viewModel.state.value.groups.map { it.title }).containsExactly("Parkdale Run Club")
    assertThat(actions).isEmpty()
  }

  @Test
  fun `NavigateBackClicked leaves the screen`() = runTest(testDispatcher) {
    val viewModel = createViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(DeleteContactEvent.NavigateBackClicked)

    assertThat(actions).containsExactly(DeleteContactAction.NavigateBack)
  }

  @Test
  fun `the progress dialog reflects the stage being run`() = runTest(testDispatcher) {
    coEvery { repository.getDeleteEligibility(recipientId) } returns DeleteEligibility.SharedGroups(listOf(group1))

    lateinit var viewModel: DeleteContactViewModel
    val dialogs = mutableListOf<Dialog>()
    coEvery { repository.leaveGroups(any()) } answers {
      dialogs += viewModel.state.value.dialog
      LeaveGroupsResult.Success
    }
    coEvery { repository.deleteContactFromDisk(recipientId) } answers {
      dialogs += viewModel.state.value.dialog
      DeleteResult.Success
    }

    viewModel = createViewModel()
    viewModel.onEvent(DeleteContactEvent.DeleteClicked)
    viewModel.onEvent(DeleteContactEvent.DeleteConfirmed)

    assertThat(dialogs).containsExactly(Dialog.Progress(Stage.LEAVING_GROUPS), Dialog.Progress(Stage.DELETING_MESSAGES))
  }

  private fun createViewModel(): DeleteContactViewModel = DeleteContactViewModel(recipientId, repository)

  private fun TestScope.collectActions(actions: Flow<DeleteContactAction>): List<DeleteContactAction> {
    val collected = mutableListOf<DeleteContactAction>()
    backgroundScope.launch { actions.toList(collected) }
    return collected
  }

  private fun group(recipientId: Long, title: String): GroupRecord {
    return mockk {
      every { this@mockk.recipientId } returns RecipientId.from(recipientId)
      every { this@mockk.title } returns title
    }
  }
}
