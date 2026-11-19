/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.contacts.management.delete

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import org.signal.contactmanagement.delete.DeleteContactAction
import org.signal.contactmanagement.delete.DeleteContactEvent
import org.signal.contactmanagement.delete.DeleteContactScreen
import org.signal.contactmanagement.delete.DeleteContactState
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.EventDrivenViewModel
import org.signal.core.util.logging.Log

/**
 * Drives [DeleteContactScreen]: leaves any groups shared with the contact, then deletes them.
 */
class DeleteContactViewModel(
  recipientId: RecipientId
) : EventDrivenViewModel<DeleteContactEvent>(TAG) {

  companion object {
    private val TAG = Log.tag(DeleteContactViewModel::class)
  }

  private val _state = MutableStateFlow(DeleteContactState(recipientId = recipientId))
  private val _actions = Channel<DeleteContactAction>(Channel.BUFFERED)

  val state: StateFlow<DeleteContactState> = _state.asStateFlow()
  val actions: Flow<DeleteContactAction> = _actions.receiveAsFlow()

  override suspend fun processEvent(event: DeleteContactEvent) = Unit
}
