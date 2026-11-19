/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.appsettings.hiddencontacts

import androidx.activity.compose.BackHandler
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import org.signal.appsettings.AppSettingsLazyColumn
import org.signal.appsettings.R
import org.signal.appsettings.appSettingsScreen
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.Dialogs
import org.signal.core.ui.compose.Rows
import org.signal.core.ui.compose.Scaffolds
import org.signal.core.ui.compose.SignalIcons
import org.signal.core.ui.compose.SignalPreviewWrapper
import org.signal.core.ui.compose.Snackbars
import org.signal.core.ui.R as CoreUiR

@VisibleForTesting
object HiddenContactsTestTags {
  const val SCROLLER = "hidden-contacts-scroller"
  const val TEXT_EMPTY = "hidden-contacts-text-empty"
  const val TEXT_CONTACT_NAME = "hidden-contacts-text-contact-name"
  const val TEXT_CONTACT_DATE = "hidden-contacts-text-contact-date"
  const val ROW_ADD_CONTACT = "hidden-contacts-row-add-contact"
  const val ROW_CONTACT = "hidden-contacts-row-contact-"
  const val PICKER = "hidden-contacts-picker"
  const val DIALOG_CONFIRM_HIDE = "hidden-contacts-dialog-confirm-hide"
  const val DIALOG_CONFIRM_UNHIDE = "hidden-contacts-dialog-confirm-unhide"
}

/**
 * Lists everyone the user has hidden, and lets them unhide each one or hide someone else.
 *
 * @param avatar Draws the avatar of the given contact into a 40dp box at the start of its row.
 * @param contactPicker The searchable contact list shown while [HiddenContactsState.isPickingContact], which reports
 *   the person the user picks.
 */
@Composable
fun HiddenContactsScreen(
  state: HiddenContactsState,
  onEvent: (HiddenContactsEvent) -> Unit,
  modifier: Modifier = Modifier,
  avatar: @Composable (RecipientId) -> Unit = {},
  contactPicker: @Composable (onContactPicked: (RecipientId) -> Unit, modifier: Modifier) -> Unit = { _, _ -> }
) {
  LifecycleResumeEffect(Unit) {
    onEvent(HiddenContactsEvent.ScreenResumed)
    onPauseOrDispose {}
  }

  BackHandler(enabled = state.isPickingContact) {
    onEvent(HiddenContactsEvent.NavigateBackClicked)
  }

  Scaffolds.Settings(
    title = stringResource(if (state.isPickingContact) R.string.HiddenContactsScreen__select_contact else R.string.HiddenContactsScreen__hidden),
    onNavigationClick = { onEvent(HiddenContactsEvent.NavigateBackClicked) },
    navigationIcon = SignalIcons.ArrowStart.imageVector,
    navigationContentDescription = stringResource(CoreUiR.string.CloseButton__content_description),
    snackbarHost = {
      Snackbars.Host(
        message = state.snackbar.message(),
        onDismissed = { onEvent(HiddenContactsEvent.SnackbarDismissed) }
      )
    },
    modifier = modifier
  ) { paddingValues ->
    if (state.isPickingContact) {
      Box(
        modifier = Modifier
          .padding(paddingValues)
          .consumeWindowInsets(paddingValues)
          .imePadding()
          .fillMaxSize()
          .appSettingsScreen()
      ) {
        contactPicker(
          { onEvent(HiddenContactsEvent.ContactPicked(it)) },
          Modifier
            .fillMaxSize()
            .testTag(HiddenContactsTestTags.PICKER)
        )
      }
    } else {
      HiddenContactsList(
        state = state,
        onEvent = onEvent,
        avatar = avatar,
        scaffoldPadding = paddingValues
      )
    }

    when (val dialog = state.dialog) {
      HiddenContactsState.Dialog.None -> Unit
      is HiddenContactsState.Dialog.ConfirmHide -> ConfirmHideDialog(dialog = dialog, onEvent = onEvent)
      is HiddenContactsState.Dialog.ConfirmUnhide -> ConfirmUnhideDialog(dialog = dialog, onEvent = onEvent)
    }
  }
}

@Composable
private fun HiddenContactsList(
  state: HiddenContactsState,
  onEvent: (HiddenContactsEvent) -> Unit,
  avatar: @Composable (RecipientId) -> Unit,
  scaffoldPadding: PaddingValues
) {
  AppSettingsLazyColumn(
    scaffoldPadding = scaffoldPadding,
    modifier = Modifier.testTag(HiddenContactsTestTags.SCROLLER)
  ) {
    item {
      Text(
        text = stringResource(R.string.HiddenContactsScreen__hidden_contacts_wont_show_up),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
      )
    }

    item {
      Rows.TextRow(
        text = {
          Text(
            text = stringResource(R.string.HiddenContactsScreen__add_a_contact),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
          )
        },
        icon = {
          Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
              .size(40.dp)
              .clip(CircleShape)
              .background(MaterialTheme.colorScheme.surfaceVariant)
          ) {
            Icon(
              painter = SignalIcons.Plus.painter,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onSurface
            )
          }
        },
        onClick = { onEvent(HiddenContactsEvent.AddContactClicked) },
        modifier = Modifier.testTag(HiddenContactsTestTags.ROW_ADD_CONTACT)
      )
    }

    if (state.showEmptyState) {
      item {
        Box(
          contentAlignment = Alignment.Center,
          modifier = Modifier
            .fillParentMaxWidth()
            .fillParentMaxHeight(0.5f)
        ) {
          Text(
            text = stringResource(R.string.HiddenContactsScreen__no_hidden_contacts_title),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
              .padding(horizontal = 24.dp, vertical = 16.dp)
              .testTag(HiddenContactsTestTags.TEXT_EMPTY)
          )
        }
      }
    }

    items(state.contacts, key = { it.id.toLong() }) { contact ->
      Rows.TextRow(
        text = {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = contact.name,
              style = MaterialTheme.typography.bodyLarge,
              color = MaterialTheme.colorScheme.onSurface,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.testTag(HiddenContactsTestTags.TEXT_CONTACT_NAME)
            )

            if (contact.hiddenDate != null) {
              Text(
                text = contact.hiddenDate,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(HiddenContactsTestTags.TEXT_CONTACT_DATE)
              )
            }
          }
        },
        icon = {
          Box(modifier = Modifier.size(40.dp)) {
            avatar(contact.id)
          }
        },
        onClick = { onEvent(HiddenContactsEvent.ContactClicked(contact.id)) },
        modifier = Modifier.testTag(HiddenContactsTestTags.ROW_CONTACT + contact.id.toLong())
      )
    }
  }
}

@Composable
private fun HiddenContactsState.Snackbar.message(): String? {
  return when (this) {
    HiddenContactsState.Snackbar.None -> null
    is HiddenContactsState.Snackbar.Hidden -> stringResource(R.string.HiddenContactsScreen__s_has_been_hidden, name)
    is HiddenContactsState.Snackbar.Unhidden -> stringResource(R.string.HiddenContactsScreen__s_has_been_unhidden, name)
  }
}

@Composable
private fun ConfirmHideDialog(
  dialog: HiddenContactsState.Dialog.ConfirmHide,
  onEvent: (HiddenContactsEvent) -> Unit
) {
  Dialogs.SimpleAlertDialog(
    title = stringResource(R.string.HiddenContactsScreen__hide_s, dialog.contact.name),
    body = stringResource(R.string.HiddenContactsScreen__hide_body),
    confirm = stringResource(R.string.HiddenContactsScreen__hide),
    dismiss = stringResource(android.R.string.cancel),
    onConfirm = { onEvent(HiddenContactsEvent.HideConfirmed) },
    onDeny = { onEvent(HiddenContactsEvent.DialogDismissed) },
    onDismissRequest = { onEvent(HiddenContactsEvent.DialogDismissed) },
    modifier = Modifier.testTag(HiddenContactsTestTags.DIALOG_CONFIRM_HIDE)
  )
}

@Composable
private fun ConfirmUnhideDialog(
  dialog: HiddenContactsState.Dialog.ConfirmUnhide,
  onEvent: (HiddenContactsEvent) -> Unit
) {
  Dialogs.SimpleAlertDialog(
    title = stringResource(R.string.HiddenContactsScreen__unhide_s, dialog.contact.name),
    body = stringResource(R.string.HiddenContactsScreen__this_person_will_appear),
    confirm = stringResource(R.string.HiddenContactsScreen__unhide),
    dismiss = stringResource(android.R.string.cancel),
    onConfirm = { onEvent(HiddenContactsEvent.UnhideConfirmed) },
    onDeny = { onEvent(HiddenContactsEvent.DialogDismissed) },
    onDismissRequest = { onEvent(HiddenContactsEvent.DialogDismissed) },
    modifier = Modifier.testTag(HiddenContactsTestTags.DIALOG_CONFIRM_UNHIDE)
  )
}

private val previewContacts = listOf(
  HiddenContactsState.Contact(RecipientId.from(1), "Peter Parker", "12/11/2026"),
  HiddenContactsState.Contact(RecipientId.from(2), "Miles Morales", "05/10/2026"),
  HiddenContactsState.Contact(RecipientId.from(3), "Gwen Stacy")
)

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun HiddenContactsScreenPreview() {
  HiddenContactsScreen(
    state = HiddenContactsState(contacts = previewContacts, isLoading = false),
    onEvent = {}
  )
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun HiddenContactsScreenEmptyPreview() {
  HiddenContactsScreen(
    state = HiddenContactsState(isLoading = false),
    onEvent = {}
  )
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun HiddenContactsScreenConfirmUnhidePreview() {
  HiddenContactsScreen(
    state = HiddenContactsState(
      contacts = previewContacts,
      isLoading = false,
      dialog = HiddenContactsState.Dialog.ConfirmUnhide(previewContacts.first())
    ),
    onEvent = {}
  )
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun HiddenContactsScreenConfirmHidePreview() {
  HiddenContactsScreen(
    state = HiddenContactsState(
      contacts = previewContacts,
      isLoading = false,
      isPickingContact = true,
      dialog = HiddenContactsState.Dialog.ConfirmHide(previewContacts.last())
    ),
    onEvent = {}
  )
}
