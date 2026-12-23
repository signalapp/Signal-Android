/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.groups.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.os.bundleOf
import androidx.fragment.app.FragmentManager
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.ComposeDialogFragment
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.Dialogs
import org.signal.core.ui.compose.Previews
import org.signal.core.util.getParcelableArrayListCompat
import org.signal.core.util.getParcelableCompat
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.avatar.AvatarImage
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.recipients.rememberRecipientField

/**
 * Lists the members whose clients can't delete group data after an admin confirms ending a group and deleting its
 * messages. Continuing ends the group through [EndGroupDialog].
 */
class EndGroupDeleteUnavailableDialog : ComposeDialogFragment() {

  companion object {
    private const val FRAGMENT_TAG = "EndGroupDeleteUnavailableDialog"
    private const val ARG_GROUP_ID = "group_id"
    private const val ARG_MEMBERS = "members"

    fun show(fragmentManager: FragmentManager, groupId: GroupId.V2, members: List<RecipientId>) {
      if (fragmentManager.findFragmentByTag(FRAGMENT_TAG) != null) {
        return
      }

      EndGroupDeleteUnavailableDialog().apply {
        arguments = bundleOf(
          ARG_GROUP_ID to groupId,
          ARG_MEMBERS to ArrayList(members)
        )
      }.show(fragmentManager, FRAGMENT_TAG)
    }
  }

  @Composable
  override fun DialogContent() {
    val arguments = requireArguments()
    val groupId: GroupId.V2 = arguments.getParcelableCompat(ARG_GROUP_ID, GroupId.V2::class.java)!!
    val members: List<RecipientId> = arguments.getParcelableArrayListCompat(ARG_MEMBERS, RecipientId::class.java)!!

    EndGroupDeleteUnavailableDialogContent(
      members = members,
      onDeleteAnyway = {
        EndGroupDialog.performEndGroup(requireActivity(), groupId, deleteData = true)
        dismissAllowingStateLoss()
      },
      onDismiss = { dismissAllowingStateLoss() }
    )
  }
}

@Composable
private fun EndGroupDeleteUnavailableDialogContent(
  members: List<RecipientId>,
  onDeleteAnyway: () -> Unit = {},
  onDismiss: () -> Unit = {}
) {
  Dialogs.BaseAlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(text = stringResource(R.string.EndGroupDialog__some_members_cannot_delete_messages)) },
    text = {
      Column {
        Text(text = stringResource(R.string.EndGroupDialog__delete_messages_is_not_available_for_some_members))

        LazyColumn(
          verticalArrangement = Arrangement.spacedBy(16.dp),
          modifier = Modifier
            .padding(top = 24.dp)
            .heightIn(max = 316.dp)
        ) {
          items(items = members, key = { it.toLong() }) { member ->
            MemberRow(recipientId = member)
          }
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDeleteAnyway) {
        Text(text = stringResource(R.string.EndGroupDialog__delete_messages_anyway), color = MaterialTheme.colorScheme.error)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text(text = stringResource(android.R.string.cancel))
      }
    },
    modifier = Modifier
  )
}

@Composable
private fun MemberRow(recipientId: RecipientId) {
  val context = LocalContext.current
  val name by rememberRecipientField(recipientId) { getDisplayName(context) }

  Row(verticalAlignment = Alignment.CenterVertically) {
    AvatarImage(recipientId = recipientId, modifier = Modifier.size(36.dp))
    Text(
      text = name,
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.padding(start = 16.dp)
    )
  }
}

@DayNightPreviews
@Composable
private fun EndGroupDeleteUnavailableDialogContentPreview() {
  Previews.Preview {
    EndGroupDeleteUnavailableDialogContent(members = listOf(RecipientId.from(1), RecipientId.from(2)))
  }
}
