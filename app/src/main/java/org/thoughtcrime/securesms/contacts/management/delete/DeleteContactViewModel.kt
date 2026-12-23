/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.contacts.management.delete

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.signal.contactmanagement.delete.DeleteContactAction
import org.signal.contactmanagement.delete.DeleteContactEvent
import org.signal.contactmanagement.delete.DeleteContactScreen
import org.signal.contactmanagement.delete.DeleteContactState
import org.signal.contactmanagement.delete.DeleteContactState.Dialog
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.EventDrivenViewModel
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository.DeleteEligibility
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository.DeleteResult
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository.LeaveGroupsResult

/**
 * Drives [DeleteContactScreen]: leaves any groups shared with the contact, then deletes them.
 */
class DeleteContactViewModel(
  private val recipientId: RecipientId,
  private val repository: ContactsManagementRepository
) : EventDrivenViewModel<DeleteContactEvent>(TAG, shouldLogEvents = true) {

  companion object {
    private val TAG = Log.tag(DeleteContactViewModel::class)
  }

  private val _state = MutableStateFlow(DeleteContactState(recipientId = recipientId))
  private val _actions = Channel<DeleteContactAction>(Channel.BUFFERED)

  val state: StateFlow<DeleteContactState> = _state.asStateFlow()
  val actions: Flow<DeleteContactAction> = _actions.receiveAsFlow()

  init {
    _state
      .onEach { Log.d(TAG, "[State] $it") }
      .launchIn(viewModelScope)

    viewModelScope.launch {
      val contactName = repository.getDisplayName(recipientId)
      _state.update { it.copy(contactName = contactName) }

      if (applyEligibility(repository.getDeleteEligibility(recipientId))) {
        _state.update { it.copy(isLoading = false) }
      }
    }
  }

  override suspend fun processEvent(event: DeleteContactEvent) {
    when (event) {
      DeleteContactEvent.NavigateBackClicked -> {
        _actions.send(DeleteContactAction.NavigateBack)
      }
      DeleteContactEvent.DeleteClicked -> {
        if (_state.value.canDelete) {
          _state.update { it.copy(dialog = Dialog.ConfirmDelete) }
        }
      }
      DeleteContactEvent.DeleteConfirmed -> {
        if (_state.value.dialog == Dialog.ConfirmDelete) {
          delete()
        }
      }
      DeleteContactEvent.RetryClicked -> {
        val dialog = _state.value.dialog
        if (dialog == Dialog.NetworkError || dialog is Dialog.GroupsRemain) {
          delete()
        }
      }
      DeleteContactEvent.DialogDismissed -> {
        _state.update { it.copy(dialog = Dialog.None) }
      }
    }
  }

  private suspend fun delete() {
    val groupIds = _state.value.groups.map { it.recipientId }

    if (groupIds.isNotEmpty()) {
      _state.update { it.copy(dialog = Dialog.Progress(DeleteContactState.Stage.LEAVING_GROUPS)) }

      if (repository.leaveGroups(groupIds) == LeaveGroupsResult.Failure) {
        if (!applyEligibility(repository.getDeleteEligibility(recipientId))) {
          return
        }

        val remaining = _state.value.groups.size
        if (remaining > 0) {
          _state.update { it.copy(dialog = if (remaining == groupIds.size) Dialog.NetworkError else Dialog.GroupsRemain(remaining)) }
          return
        }
      }
    }

    _state.update { it.copy(dialog = Dialog.Progress(DeleteContactState.Stage.DELETING_MESSAGES)) }

    when (val result = repository.beginContactDelete(recipientId)) {
      DeleteResult.Success -> {
        _actions.send(DeleteContactAction.ContactDeleted(_state.value.contactName))
      }
      is DeleteResult.NotEligible -> {
        if (applyEligibility(result.reason)) {
          _state.update { it.copy(dialog = Dialog.GroupsRemain(it.groups.size)) }
        }
      }
    }
  }

  /**
   * Updates the groups we'd have to leave, or leaves the screen if the contact can't be deleted from here at all.
   *
   * @return Whether the contact can still be deleted.
   */
  private suspend fun applyEligibility(eligibility: DeleteEligibility): Boolean {
    return when (eligibility) {
      DeleteEligibility.Eligible -> {
        _state.update { it.copy(groups = emptyList()) }
        true
      }
      is DeleteEligibility.SharedGroups -> {
        val groups = eligibility.groups.map { DeleteContactState.Group(recipientId = it.recipientId, title = it.title.orEmpty()) }
        _state.update { it.copy(groups = groups) }
        true
      }
      DeleteEligibility.SystemContact, DeleteEligibility.NotAContact, DeleteEligibility.NoServiceId -> {
        Log.w(TAG, "Contact can no longer be deleted: ${eligibility.javaClass.simpleName}")
        _state.update { it.copy(dialog = Dialog.None) }
        _actions.send(DeleteContactAction.NavigateBack)
        false
      }
    }
  }
}
