/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.contactmanagement.delete

import androidx.activity.compose.BackHandler
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import org.signal.contactmanagement.R
import org.signal.contactmanagement.delete.DeleteContactState.Dialog
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.WindowBreakpoint
import org.signal.core.ui.compose.AllDevicePreviews
import org.signal.core.ui.compose.Buttons
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.Dialogs
import org.signal.core.ui.compose.Dividers
import org.signal.core.ui.compose.Scaffolds
import org.signal.core.ui.compose.SignalIcons
import org.signal.core.ui.compose.SignalPreviewWrapper
import org.signal.core.ui.compose.Texts
import org.signal.core.ui.rememberWindowBreakpoint
import org.signal.core.ui.R as CoreUiR

@VisibleForTesting
object DeleteContactTestTags {
  const val SCROLLER = "scroller"
  const val GROUP_LIST = "group-list"
  const val BUTTON_DELETE = "button-delete"
  const val ROW_GROUP = "row-group"
  const val DIALOG_CONFIRM = "dialog-confirm"
  const val DIALOG_PROGRESS = "dialog-progress"
  const val DIALOG_NETWORK_ERROR = "dialog-network-error"
  const val DIALOG_GROUPS_REMAIN = "dialog-groups-remain"
}

/**
 * Confirms permanently deleting a contact, listing the groups we'd have to leave to do it.
 *
 * @param avatar Draws the avatar of the given contact or group, filling a circular box sized by the screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeleteContactScreen(
  state: DeleteContactState,
  onEvent: (DeleteContactEvent) -> Unit,
  modifier: Modifier = Modifier,
  avatar: @Composable (RecipientId) -> Unit = {}
) {
  BackHandler {
    onEvent(DeleteContactEvent.NavigateBackClicked)
  }

  val isSplit = rememberWindowBreakpoint() !is WindowBreakpoint.Small

  Scaffold(
    topBar = {
      Scaffolds.DefaultTopAppBar(
        title = "",
        titleContent = { _, _ -> },
        onNavigationClick = { onEvent(DeleteContactEvent.NavigateBackClicked) },
        navigationIcon = SignalIcons.ArrowStart.imageVector,
        navigationContentDescription = stringResource(CoreUiR.string.DefaultTopAppBar__navigate_up_content_description)
      )
    },
    bottomBar = {
      if (!isSplit) {
        DeleteButton(
          state = state,
          onClick = { onEvent(DeleteContactEvent.DeleteClicked) },
          modifier = Modifier.navigationBarsPadding()
        )
      }
    },
    modifier = modifier
  ) { contentPadding ->
    if (isSplit) {
      SplitContent(
        state = state,
        onEvent = onEvent,
        avatar = avatar,
        modifier = Modifier.padding(contentPadding)
      )
    } else {
      SingleColumnContent(
        state = state,
        avatar = avatar,
        modifier = Modifier.padding(contentPadding)
      )
    }
  }

  when (val dialog = state.dialog) {
    Dialog.None -> Unit
    Dialog.ConfirmDelete -> ConfirmDeleteDialog(groupCount = state.groups.size, onEvent = onEvent)
    is Dialog.Progress -> ProgressDialog(stage = dialog.stage)
    Dialog.NetworkError -> NetworkErrorDialog(onEvent = onEvent)
    is Dialog.GroupsRemain -> GroupsRemainDialog(remainingCount = dialog.remainingCount, contactName = state.contactName, onEvent = onEvent)
  }
}

@Composable
private fun SingleColumnContent(state: DeleteContactState, avatar: @Composable (RecipientId) -> Unit, modifier: Modifier) {
  LazyColumn(
    modifier = modifier.testTag(DeleteContactTestTags.SCROLLER)
  ) {
    item {
      Header(recipientId = state.recipientId, contactName = state.contactName, avatar = avatar)
    }

    item {
      Consequences(hasGroups = state.groups.isNotEmpty())
    }

    if (state.groups.isNotEmpty()) {
      item {
        Spacer(modifier = Modifier.size(20.dp))
        Dividers.Default()
        GroupsHeader(groupCount = state.groups.size)
      }

      items(state.groups, key = { it.recipientId.toLong() }) { group ->
        GroupRow(group = group, avatar = avatar)
      }
    }
  }
}

/**
 * Groups on the left and the contact on the right, with the delete button under the contact. Without groups, the contact's column is centered.
 */
@Composable
private fun SplitContent(
  state: DeleteContactState,
  onEvent: (DeleteContactEvent) -> Unit,
  avatar: @Composable (RecipientId) -> Unit,
  modifier: Modifier
) {
  Row(modifier = modifier.fillMaxSize()) {
    if (state.groups.isNotEmpty()) {
      LazyColumn(
        modifier = Modifier
          .weight(1f)
          .fillMaxHeight()
          .testTag(DeleteContactTestTags.GROUP_LIST)
      ) {
        item {
          GroupsHeader(groupCount = state.groups.size)
        }

        items(state.groups, key = { it.recipientId.toLong() }) { group ->
          GroupRow(group = group, avatar = avatar)
        }
      }

      Dividers.Vertical(modifier = Modifier.fillMaxHeight())
    } else {
      Spacer(modifier = Modifier.weight(0.5f))
    }

    Column(
      modifier = Modifier
        .weight(1f)
        .fillMaxHeight()
    ) {
      Column(
        modifier = Modifier
          .weight(1f)
          .verticalScroll(rememberScrollState())
          .testTag(DeleteContactTestTags.SCROLLER)
      ) {
        Header(recipientId = state.recipientId, contactName = state.contactName, avatar = avatar)
        Consequences(hasGroups = state.groups.isNotEmpty())
      }

      DeleteButton(
        state = state,
        onClick = { onEvent(DeleteContactEvent.DeleteClicked) }
      )
    }

    if (state.groups.isEmpty()) {
      Spacer(modifier = Modifier.weight(0.5f))
    }
  }
}

@Composable
private fun GroupsHeader(groupCount: Int) {
  Texts.SectionHeader(text = pluralStringResource(R.plurals.DeleteContactScreen__youll_leave_these_n_groups, groupCount, groupCount))
}

@Composable
private fun Header(recipientId: RecipientId, contactName: String, avatar: @Composable (RecipientId) -> Unit) {
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 24.dp)
  ) {
    Box(modifier = Modifier.size(80.dp)) {
      Box(
        modifier = Modifier
          .size(80.dp)
          .clip(CircleShape)
      ) {
        avatar(recipientId)
      }

      Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
          .align(Alignment.BottomEnd)
          .offset(x = (-2).dp, y = 2.dp)
          .size(28.dp)
          .background(color = MaterialTheme.colorScheme.error, shape = CircleShape)
      ) {
        Icon(
          painter = painterResource(R.drawable.symbol_trash_fill_16),
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onError,
          modifier = Modifier.size(16.dp)
        )
      }
    }

    Text(
      text = stringResource(R.string.DeleteContactScreen__delete_s, contactName),
      style = MaterialTheme.typography.headlineMedium,
      color = MaterialTheme.colorScheme.onSurface,
      textAlign = TextAlign.Center,
      modifier = Modifier.padding(top = 20.dp)
    )
  }
}

@Composable
private fun Consequences(hasGroups: Boolean) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(start = 24.dp, end = 24.dp, top = 20.dp)
  ) {
    Text(
      text = stringResource(R.string.DeleteContactScreen__deleting_this_contact_will),
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(bottom = 12.dp)
    )

    Bullet(text = stringResource(R.string.DeleteContactScreen__remove_them_from_your_contact_list))
    Bullet(text = stringResource(R.string.DeleteContactScreen__delete_their_chat_and_all_its_messages))
    Bullet(text = stringResource(R.string.DeleteContactScreen__delete_their_messages_in_mutual_groups))
    if (hasGroups) {
      Bullet(text = stringResource(R.string.DeleteContactScreen__leave_all_mutual_groups))
    }
  }
}

@Composable
private fun Bullet(text: String) {
  Row {
    Text(
      text = "•",
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = TextAlign.Center,
      modifier = Modifier.width(24.dp)
    )

    Text(
      text = text,
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurfaceVariant
    )
  }
}

@Composable
private fun GroupRow(group: DeleteContactState.Group, avatar: @Composable (RecipientId) -> Unit) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 24.dp, vertical = 12.dp)
      .testTag(DeleteContactTestTags.ROW_GROUP)
  ) {
    Box(
      modifier = Modifier
        .size(40.dp)
        .clip(CircleShape)
    ) {
      avatar(group.recipientId)
    }

    Text(
      text = group.title,
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.padding(start = 16.dp)
    )
  }
}

@Composable
private fun DeleteButton(state: DeleteContactState, onClick: () -> Unit, modifier: Modifier = Modifier) {
  Buttons.LargePrimary(
    onClick = onClick,
    enabled = !state.isLoading,
    colors = ButtonDefaults.buttonColors(
      containerColor = MaterialTheme.colorScheme.error,
      contentColor = MaterialTheme.colorScheme.onError
    ),
    modifier = modifier
      .fillMaxWidth()
      .padding(horizontal = 40.dp, vertical = 16.dp)
      .testTag(DeleteContactTestTags.BUTTON_DELETE)
  ) {
    Text(text = deleteLabel(groupCount = state.groups.size))
  }
}

@Composable
private fun deleteLabel(groupCount: Int): String {
  return if (groupCount == 0) {
    stringResource(R.string.DeleteContactScreen__delete)
  } else {
    pluralStringResource(R.plurals.DeleteContactScreen__delete_and_leave_n_groups, groupCount, groupCount)
  }
}

@Composable
private fun ConfirmDeleteDialog(groupCount: Int, onEvent: (DeleteContactEvent) -> Unit) {
  val body = if (groupCount == 0) {
    stringResource(R.string.DeleteContactScreen__this_will_permanently_delete_messages)
  } else {
    pluralStringResource(R.plurals.DeleteContactScreen__this_will_permanently_delete_messages_and_leave_n_groups, groupCount, groupCount)
  }

  Dialogs.SimpleAlertDialog(
    title = stringResource(R.string.DeleteContactScreen__are_you_sure),
    body = body,
    confirm = deleteLabel(groupCount = groupCount),
    dismiss = stringResource(android.R.string.cancel),
    onConfirm = { onEvent(DeleteContactEvent.DeleteConfirmed) },
    onDeny = { onEvent(DeleteContactEvent.DialogDismissed) },
    onDismissRequest = { onEvent(DeleteContactEvent.DialogDismissed) },
    modifier = Modifier.testTag(DeleteContactTestTags.DIALOG_CONFIRM)
  )
}

@Composable
private fun ProgressDialog(stage: DeleteContactState.Stage) {
  val title = when (stage) {
    DeleteContactState.Stage.LEAVING_GROUPS -> stringResource(R.string.DeleteContactScreen__leaving_groups)
    DeleteContactState.Stage.DELETING_MESSAGES -> stringResource(R.string.DeleteContactScreen__deleting_messages)
  }

  Dialogs.BaseAlertDialog(
    onDismissRequest = {},
    confirmButton = {},
    text = {
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth()
      ) {
        CircularProgressIndicator(
          strokeWidth = 4.dp,
          trackColor = MaterialTheme.colorScheme.primaryContainer,
          strokeCap = StrokeCap.Round,
          modifier = Modifier
            .padding(top = 24.dp)
            .size(48.dp)
        )

        Text(
          text = title,
          style = MaterialTheme.typography.bodyLarge,
          color = MaterialTheme.colorScheme.onSurface,
          textAlign = TextAlign.Center,
          modifier = Modifier.padding(top = 16.dp)
        )

        Text(
          text = stringResource(R.string.DeleteContactScreen__this_might_take_a_few_minutes),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center,
          modifier = Modifier.padding(top = 4.dp)
        )
      }
    },
    properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    modifier = Modifier
      .width(240.dp)
      .testTag(DeleteContactTestTags.DIALOG_PROGRESS)
  )
}

@Composable
private fun NetworkErrorDialog(onEvent: (DeleteContactEvent) -> Unit) {
  Dialogs.SimpleAlertDialog(
    title = stringResource(R.string.DeleteContactScreen__couldnt_delete_contact),
    body = stringResource(R.string.DeleteContactScreen__check_your_network_connection),
    confirm = stringResource(R.string.DeleteContactScreen__try_again),
    dismiss = stringResource(android.R.string.cancel),
    onConfirm = { onEvent(DeleteContactEvent.RetryClicked) },
    onDeny = { onEvent(DeleteContactEvent.DialogDismissed) },
    onDismissRequest = { onEvent(DeleteContactEvent.DialogDismissed) },
    modifier = Modifier.testTag(DeleteContactTestTags.DIALOG_NETWORK_ERROR)
  )
}

@Composable
private fun GroupsRemainDialog(remainingCount: Int, contactName: String, onEvent: (DeleteContactEvent) -> Unit) {
  Dialogs.SimpleAlertDialog(
    title = stringResource(R.string.DeleteContactScreen__couldnt_finish_deleting_contact),
    body = pluralStringResource(R.plurals.DeleteContactScreen__youre_still_a_member_of_n_groups_with_s, remainingCount, remainingCount, contactName),
    confirm = stringResource(R.string.DeleteContactScreen__delete_and_leave_groups),
    dismiss = stringResource(android.R.string.cancel),
    onConfirm = { onEvent(DeleteContactEvent.RetryClicked) },
    onDeny = { onEvent(DeleteContactEvent.DialogDismissed) },
    onDismissRequest = { onEvent(DeleteContactEvent.DialogDismissed) },
    modifier = Modifier.testTag(DeleteContactTestTags.DIALOG_GROUPS_REMAIN)
  )
}

private val previewGroups = listOf(
  DeleteContactState.Group(RecipientId.from(10), "Parkdale Run Club"),
  DeleteContactState.Group(RecipientId.from(11), "Sarah's Birthday"),
  DeleteContactState.Group(RecipientId.from(12), "Photography"),
  DeleteContactState.Group(RecipientId.from(13), "NYC Rock Climbers")
)

private val previewState = DeleteContactState(
  recipientId = RecipientId.from(1),
  contactName = "Katie Hall",
  groups = previewGroups,
  isLoading = false
)

@PreviewWrapper(SignalPreviewWrapper::class)
@AllDevicePreviews
@Composable
private fun DeleteContactScreenWithGroupsPreview() {
  DeleteContactScreen(state = previewState, onEvent = {})
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun DeleteContactScreenNoGroupsPreview() {
  DeleteContactScreen(state = previewState.copy(groups = emptyList()), onEvent = {})
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun DeleteContactScreenConfirmPreview() {
  DeleteContactScreen(state = previewState.copy(dialog = Dialog.ConfirmDelete), onEvent = {})
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun DeleteContactScreenProgressPreview() {
  DeleteContactScreen(state = previewState.copy(dialog = Dialog.Progress(DeleteContactState.Stage.LEAVING_GROUPS)), onEvent = {})
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun DeleteContactScreenNetworkErrorPreview() {
  DeleteContactScreen(state = previewState.copy(dialog = Dialog.NetworkError), onEvent = {})
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun DeleteContactScreenGroupsRemainPreview() {
  DeleteContactScreen(state = previewState.copy(groups = previewGroups.take(2), dialog = Dialog.GroupsRemain(2)), onEvent = {})
}
