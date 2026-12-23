/*
 * Copyright 2025 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation

import android.app.Activity.RESULT_OK
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import kotlinx.coroutines.rx3.await
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.AllDevicePreviews
import org.signal.core.ui.compose.Dialogs
import org.signal.core.ui.compose.DropdownMenus
import org.signal.core.ui.compose.Previews
import org.signal.core.ui.compose.Scaffolds
import org.signal.core.ui.compose.theme.SignalTheme
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.BlockUnblockDialog
import org.thoughtcrime.securesms.PassphraseRequiredActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.components.settings.app.AppSettingsActivity
import org.thoughtcrime.securesms.contacts.management.delete.DeleteContactActivity
import org.thoughtcrime.securesms.conversation.NewConversationUiState.UserMessage
import org.thoughtcrime.securesms.groups.ui.creategroup.CreateGroupActivity
import org.thoughtcrime.securesms.profiles.manage.EditProfileActivity
import org.thoughtcrime.securesms.profiles.username.SetUpUsernameBanner
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.ui.RecipientLookupFailureMessage
import org.thoughtcrime.securesms.recipients.ui.RecipientPicker
import org.thoughtcrime.securesms.recipients.ui.RecipientPicker.DisplayMode
import org.thoughtcrime.securesms.recipients.ui.RecipientPickerCallbacks
import org.thoughtcrime.securesms.recipients.ui.RecipientSelection
import org.thoughtcrime.securesms.recipients.ui.findby.FindByActivity
import org.thoughtcrime.securesms.recipients.ui.findby.FindByMode
import org.thoughtcrime.securesms.util.CommunicationActions

/**
 * Allows the user to start a new conversation by selecting a recipient.
 */
class NewConversationActivity : PassphraseRequiredActivity() {
  companion object {
    @JvmOverloads
    @JvmStatic
    fun createIntent(context: Context, draftMessage: String? = null): Intent {
      return Intent(context, NewConversationActivity::class.java).apply {
        putExtra(Intent.EXTRA_TEXT, draftMessage)
      }
    }
  }

  override fun onCreate(savedInstanceState: Bundle?, ready: Boolean) {
    super.onCreate(savedInstanceState, ready)

    val navigateBack = onBackPressedDispatcher::onBackPressed

    setContent {
      SignalTheme {
        NewConversationScreen(
          activityIntent = intent,
          closeScreen = navigateBack
        )
      }
    }
  }
}

@Composable
private fun NewConversationScreen(
  viewModel: NewConversationViewModel = viewModel { NewConversationViewModel() },
  activityIntent: Intent,
  closeScreen: () -> Unit
) {
  val context = LocalActivity.current as FragmentActivity

  val createGroupLauncher: ActivityResultLauncher<Intent> = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.StartActivityForResult(),
    onResult = { result ->
      if (result.resultCode == RESULT_OK) {
        closeScreen()
      }
    }
  )

  val findByLauncher: ActivityResultLauncher<FindByMode> = rememberLauncherForActivityResult(
    contract = FindByActivity.Contract(),
    onResult = { recipientId ->
      if (recipientId != null) {
        viewModel.openConversation(selection = RecipientSelection.WithId(recipientId))
      }
    }
  )

  val deleteContactLauncher: ActivityResultLauncher<RecipientId> = rememberLauncherForActivityResult(
    contract = DeleteContactActivity.Contract(),
    onResult = { contactName ->
      if (contactName != null) {
        viewModel.onRecipientDeleted(contactName)
      }
    }
  )

  val coroutineScope = rememberCoroutineScope()
  val callbacks = remember {
    object : NewConversationUiCallbacks {
      override fun onSearchQueryChanged(query: String) = viewModel.onSearchQueryChanged(query)
      override fun onCreateNewGroup() = createGroupLauncher.launch(CreateGroupActivity.createIntent(context))
      override fun onFindByUsername() = findByLauncher.launch(FindByMode.USERNAME)
      override fun onFindByPhoneNumber() = findByLauncher.launch(FindByMode.PHONE_NUMBER)
      override suspend fun shouldAllowSelection(selection: RecipientSelection): Boolean = true
      override fun onRecipientSelected(selection: RecipientSelection) = viewModel.openConversation(selection)
      override fun onMessage(id: RecipientId) = viewModel.openConversation(RecipientSelection.WithId(id))
      override fun onVoiceCall(recipient: Recipient) = CommunicationActions.startVoiceCall(context, recipient, viewModel::showUserAlreadyInACall)
      override fun onVideoCall(recipient: Recipient) = CommunicationActions.startVideoCall(context, recipient, viewModel::showUserAlreadyInACall)

      override fun onRemove(recipient: Recipient) = viewModel.showRemoveConfirmation(recipient)
      override fun onRemoveConfirmed(recipient: Recipient) {
        coroutineScope.launch { viewModel.removeRecipient(recipient) }
      }

      override fun onDelete(recipient: Recipient) {
        coroutineScope.launch {
          if (viewModel.checkCanOpenDeleteScreen(recipient)) {
            deleteContactLauncher.launch(recipient.id)
          }
        }
      }

      override fun onBlock(recipient: Recipient) = viewModel.showBlockConfirmation(recipient)
      override fun onBlockConfirmed(recipient: Recipient) {
        coroutineScope.launch { viewModel.blockRecipient(recipient) }
      }

      override fun onInviteToSignal() = context.startActivity(AppSettingsActivity.invite(context))
      override fun onSetUpUsername() = context.startActivity(EditProfileActivity.getIntentForUsernameEdit(context))
      override fun onSetUpUsernameBannerDismissed() = viewModel.dismissSetUpUsernameBanner()
      override fun onRefresh() = viewModel.refresh()
      override fun onUserMessageDismissed(userMessage: UserMessage) = viewModel.clearUserMessage()
      override fun onContactsListReset() = viewModel.clearShouldResetContactsList()
      override fun onBackPressed() = closeScreen()
    }
  }

  val uiState by viewModel.uiState.collectAsStateWithLifecycle()

  LaunchedEffect(uiState.pendingDestination) {
    uiState.pendingDestination?.let { recipientId ->
      openConversation(context, recipientId, activityIntent, onComplete = closeScreen)
    }
  }

  NewConversationScreenUi(
    uiState = uiState,
    callbacks = callbacks
  )
}

private suspend fun openConversation(
  context: Context,
  recipientId: RecipientId,
  activityIntent: Intent? = null,
  onComplete: () -> Unit = {}
) {
  val intent: Intent = ConversationIntents.createBuilder(context, recipientId, -1L)
    .map { builder ->
      if (activityIntent != null) {
        builder
          .withDraftText(activityIntent.getStringExtra(Intent.EXTRA_TEXT))
          .withDataUri(activityIntent.data)
          .withDataType(activityIntent.type)
          .build()
      } else {
        builder.build()
      }
    }
    .await()

  context.startActivity(intent)
  onComplete()
}

@Composable
private fun NewConversationScreenUi(
  uiState: NewConversationUiState,
  callbacks: NewConversationUiCallbacks
) {
  val snackbarHostState = remember { SnackbarHostState() }

  Scaffolds.TitlePane(
    title = stringResource(R.string.NewConversationActivity__new_message),
    onNavigateUpClick = callbacks::onBackPressed,
    topAppBarActions = { TopAppBarActions(callbacks) },
    snackbarHostState = snackbarHostState,
    primaryContent = {
      NewConversationRecipientPicker(
        uiState = uiState,
        callbacks = callbacks
      )

      UserMessagesHost(
        userMessage = uiState.userMessage,
        onDismiss = callbacks::onUserMessageDismissed,
        onRemoveConfirmed = callbacks::onRemoveConfirmed,
        onBlockConfirmed = callbacks::onBlockConfirmed,
        snackbarHostState = snackbarHostState
      )

      if (uiState.isLookingUpRecipient) {
        Dialogs.IndeterminateProgressDialog()
      }
    }
  )
}

@Composable
private fun TopAppBarActions(callbacks: NewConversationUiCallbacks) {
  val menuController = remember { DropdownMenus.MenuController() }
  IconButton(
    onClick = { menuController.show() },
    modifier = Modifier.padding(horizontal = 8.dp)
  ) {
    Icon(
      imageVector = ImageVector.vectorResource(R.drawable.symbol_more_vertical),
      contentDescription = stringResource(R.string.NewConversationActivity__accessibility_open_top_bar_menu)
    )
  }

  DropdownMenus.Menu(
    controller = menuController,
    offsetX = 24.dp,
    offsetY = 0.dp,
    modifier = Modifier
  ) {
    DropdownMenus.Item(
      text = { Text(text = stringResource(R.string.new_conversation_activity__refresh)) },
      onClick = {
        callbacks.onRefresh()
        menuController.hide()
      }
    )

    DropdownMenus.Item(
      text = { Text(text = stringResource(R.string.text_secure_normal__menu_new_group)) },
      onClick = {
        callbacks.onCreateNewGroup()
        menuController.hide()
      }
    )

    DropdownMenus.Item(
      text = { Text(text = stringResource(R.string.text_secure_normal__invite_friends)) },
      onClick = {
        callbacks.onInviteToSignal()
        menuController.hide()
      }
    )
  }
}

private interface NewConversationUiCallbacks :
  RecipientPickerCallbacks.ListActions,
  RecipientPickerCallbacks.Refresh,
  RecipientPickerCallbacks.ContextMenu,
  RecipientPickerCallbacks.NewConversation,
  RecipientPickerCallbacks.FindByUsername,
  RecipientPickerCallbacks.FindByPhoneNumber {

  fun onRemoveConfirmed(recipient: Recipient)
  fun onBlockConfirmed(recipient: Recipient)
  fun onUserMessageDismissed(userMessage: UserMessage)
  fun onSetUpUsername()
  fun onSetUpUsernameBannerDismissed()
  fun onBackPressed()

  object Empty : NewConversationUiCallbacks {
    override fun onSearchQueryChanged(query: String) = Unit
    override fun onCreateNewGroup() = Unit
    override fun onFindByUsername() = Unit
    override fun onFindByPhoneNumber() = Unit
    override suspend fun shouldAllowSelection(selection: RecipientSelection): Boolean = true
    override fun onRecipientSelected(selection: RecipientSelection) = Unit
    override fun onMessage(id: RecipientId) = Unit
    override fun onVoiceCall(recipient: Recipient) = Unit
    override fun onVideoCall(recipient: Recipient) = Unit
    override fun onRemove(recipient: Recipient) = Unit
    override fun onRemoveConfirmed(recipient: Recipient) = Unit
    override fun onDelete(recipient: Recipient) = Unit
    override fun onBlock(recipient: Recipient) = Unit
    override fun onBlockConfirmed(recipient: Recipient) = Unit
    override fun onInviteToSignal() = Unit
    override fun onRefresh() = Unit
    override fun onContactsListReset() = Unit
    override fun onUserMessageDismissed(userMessage: UserMessage) = Unit
    override fun onSetUpUsername() = Unit
    override fun onSetUpUsernameBannerDismissed() = Unit
    override fun onBackPressed() = Unit
  }
}

@Composable
private fun NewConversationRecipientPicker(
  uiState: NewConversationUiState,
  callbacks: NewConversationUiCallbacks,
  modifier: Modifier = Modifier
) {
  RecipientPicker(
    searchQuery = uiState.searchQuery,
    isRefreshing = uiState.isRefreshingContacts,
    shouldResetContactsList = uiState.shouldResetContactsList,
    displayModes = setOf(DisplayMode.PUSH, DisplayMode.ACTIVE_GROUPS, DisplayMode.INACTIVE_GROUPS, DisplayMode.SELF),
    callbacks = remember(callbacks) {
      RecipientPickerCallbacks(
        listActions = callbacks,
        refresh = callbacks,
        contextMenu = callbacks,
        newConversation = callbacks,
        findByUsername = callbacks,
        findByPhoneNumber = callbacks
      )
    },
    modifier = modifier.fillMaxSize(),
    belowSearchBar = {
      AnimatedVisibility(
        visible = uiState.showSetUpUsernameBanner,
        enter = fadeIn(tween(150)) + expandVertically(tween(200)),
        exit = fadeOut(tween(100)) + shrinkVertically(tween(200))
      ) {
        SetUpUsernameBanner(
          onSetUpClick = callbacks::onSetUpUsername,
          onDismissClick = callbacks::onSetUpUsernameBannerDismissed,
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
      }
    }
  )
}

@Composable
private fun UserMessagesHost(
  userMessage: UserMessage?,
  onDismiss: (UserMessage) -> Unit,
  onBlockConfirmed: (Recipient) -> Unit,
  onRemoveConfirmed: (Recipient) -> Unit,
  snackbarHostState: SnackbarHostState
) {
  val context = LocalContext.current
  val resources = LocalResources.current

  when (userMessage) {
    null -> {}

    is UserMessage.Info.RecipientRemoved -> LaunchedEffect(userMessage) {
      snackbarHostState.showSnackbar(
        message = resources.getString(
          if (RemoteConfig.contactDelete) R.string.NewConversationActivity__s_has_been_hidden else R.string.NewConversationActivity__s_has_been_removed,
          userMessage.recipient.getDisplayName(context)
        )
      )
      onDismiss(userMessage)
    }

    is UserMessage.Info.RecipientBlocked -> LaunchedEffect(userMessage) {
      snackbarHostState.showSnackbar(
        message = resources.getString(R.string.NewConversationActivity__s_has_been_blocked, userMessage.recipient.getDisplayName(context))
      )
      onDismiss(userMessage)
    }

    is UserMessage.Info.RecipientDeleted -> LaunchedEffect(userMessage) {
      snackbarHostState.showSnackbar(
        message = resources.getString(R.string.NewConversationActivity__s_was_deleted, userMessage.contactName)
      )
      onDismiss(userMessage)
    }

    is UserMessage.Info.RecipientLookupFailed -> {
      RecipientLookupFailureMessage(
        failure = userMessage.failure,
        onDismissed = { onDismiss(userMessage) }
      )
    }

    is UserMessage.Info.UserAlreadyInAnotherCall -> {
      val youAreAlreadyInACall = stringResource(R.string.CommunicationActions__you_are_already_in_a_call)
      LaunchedEffect(userMessage) {
        snackbarHostState.showSnackbar(
          message = youAreAlreadyInACall
        )
        onDismiss(userMessage)
      }
    }

    is UserMessage.Info.ContactsRefreshFailed -> {
      val errorRetrievingContacts = stringResource(R.string.ContactSelectionListFragment_error_retrieving_contacts_check_your_network_connection)
      LaunchedEffect(userMessage) {
        snackbarHostState.showSnackbar(
          message = errorRetrievingContacts
        )
        onDismiss(userMessage)
      }
    }

    is UserMessage.Prompt.ConfirmRemoveRecipient -> Dialogs.SimpleAlertDialog(
      title = stringResource(
        if (RemoteConfig.contactDelete) R.string.NewConversationActivity__hide_s else R.string.NewConversationActivity__remove_s,
        userMessage.recipient.getShortDisplayName(context)
      ),
      body = stringResource(if (RemoteConfig.contactDelete) R.string.NewConversationActivity__this_person_wont_appear else R.string.NewConversationActivity__you_wont_see_this_person),
      confirm = stringResource(if (RemoteConfig.contactDelete) R.string.NewConversationActivity__hide else R.string.NewConversationActivity__remove),
      dismiss = stringResource(android.R.string.cancel),
      onConfirm = { onRemoveConfirmed(userMessage.recipient) },
      onDismiss = { onDismiss(userMessage) }
    )

    is UserMessage.Prompt.CannotDeleteSystemContact -> Dialogs.SimpleMessageDialog(
      title = stringResource(R.string.NewConversationActivity__cant_delete_s, userMessage.recipient.getShortDisplayName(context)),
      message = stringResource(R.string.NewConversationActivity__remove_from_system_contacts_first),
      dismiss = stringResource(android.R.string.ok),
      onDismiss = { onDismiss(userMessage) }
    )

    is UserMessage.Prompt.ConfirmBlockRecipient -> {
      val lifecycle = LocalLifecycleOwner.current.lifecycle
      LaunchedEffect(userMessage.recipient) {
        BlockUnblockDialog.showBlockFor(context, userMessage.recipient) {
          onBlockConfirmed(userMessage.recipient)
        }
      }
    }
  }
}

@AllDevicePreviews
@Composable
private fun NewConversationScreenPreview() {
  Previews.Preview {
    NewConversationScreenUi(
      uiState = NewConversationUiState(),
      callbacks = NewConversationUiCallbacks.Empty
    )
  }
}
