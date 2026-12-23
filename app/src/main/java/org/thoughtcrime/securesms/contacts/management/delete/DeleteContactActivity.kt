/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.contacts.management.delete

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.signal.contactmanagement.delete.DeleteContactAction
import org.signal.contactmanagement.delete.DeleteContactScreen
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.CollectActions
import org.signal.core.ui.compose.theme.SignalTheme
import org.signal.core.ui.viewModel
import org.signal.core.util.getParcelableExtraCompat
import org.thoughtcrime.securesms.PassphraseRequiredActivity
import org.thoughtcrime.securesms.avatar.AvatarImage
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository

/**
 * Hosts [DeleteContactScreen]. Returns the deleted contact's name, so the caller can confirm the delete.
 */
class DeleteContactActivity : PassphraseRequiredActivity() {

  companion object {
    private const val EXTRA_RECIPIENT_ID = "recipient_id"
    private const val EXTRA_CONTACT_NAME = "contact_name"
  }

  private val viewModel by viewModel {
    DeleteContactViewModel(
      recipientId = intent.getParcelableExtraCompat(EXTRA_RECIPIENT_ID, RecipientId::class.java)!!,
      repository = ContactsManagementRepository(this)
    )
  }

  override fun onCreate(savedInstanceState: Bundle?, ready: Boolean) {
    super.onCreate(savedInstanceState, ready)

    setContent {
      val state by viewModel.state.collectAsStateWithLifecycle()

      CollectActions(viewModel.actions) { action -> handleAction(action) }

      SignalTheme {
        DeleteContactScreen(
          state = state,
          onEvent = viewModel::onEvent,
          avatar = { recipientId -> AvatarImage(recipientId = recipientId, modifier = Modifier.fillMaxSize()) }
        )
      }
    }
  }

  private fun handleAction(action: DeleteContactAction) {
    when (action) {
      DeleteContactAction.NavigateBack -> {
        finish()
      }
      is DeleteContactAction.ContactDeleted -> {
        setResult(RESULT_OK, Intent().putExtra(EXTRA_CONTACT_NAME, action.contactName))
        finish()
      }
    }
  }

  /** Launches the screen for a contact, and produces their name if they were deleted. */
  class Contract : ActivityResultContract<RecipientId, String?>() {
    override fun createIntent(context: Context, input: RecipientId): Intent {
      return Intent(context, DeleteContactActivity::class.java).putExtra(EXTRA_RECIPIENT_ID, input)
    }

    override fun parseResult(resultCode: Int, intent: Intent?): String? {
      return if (resultCode == RESULT_OK) intent?.getStringExtra(EXTRA_CONTACT_NAME) else null
    }
  }
}
