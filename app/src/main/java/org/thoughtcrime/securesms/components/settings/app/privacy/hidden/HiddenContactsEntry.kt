/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.privacy.hidden

import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.signal.appsettings.hiddencontacts.HiddenContactsScreen
import org.signal.appsettings.routes.AppSettingsNavigationEvent
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.horizontalGutters
import org.signal.remoteconfig.SelectionLimits
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.avatar.AvatarImage
import org.thoughtcrime.securesms.contacts.paged.ContactSearch
import org.thoughtcrime.securesms.contacts.paged.ContactSearchAdapter
import org.thoughtcrime.securesms.contacts.paged.ContactSearchConfiguration
import org.thoughtcrime.securesms.contacts.paged.ContactSearchData
import org.thoughtcrime.securesms.contacts.paged.ContactSearchPagedDataSourceRepository
import org.thoughtcrime.securesms.contacts.paged.ContactSearchRepository
import org.thoughtcrime.securesms.contacts.paged.ContactSearchState
import org.thoughtcrime.securesms.contacts.paged.ContactSearchViewModel
import org.thoughtcrime.securesms.conversation.RecipientSearchBar
import org.thoughtcrime.securesms.database.RecipientTable
import org.thoughtcrime.securesms.search.SearchRepository
import org.signal.appsettings.R as AppSettingsR

/**
 * Hosts [HiddenContactsScreen]. The view model navigates by sending events to [parentEventEmitter], so this works from
 * whichever host owns the app settings back stack.
 */
@Composable
fun HiddenContactsEntry(parentEventEmitter: (AppSettingsNavigationEvent) -> Unit) {
  val context = LocalContext.current
  val noteToSelf = stringResource(R.string.note_to_self)
  val viewModel: HiddenContactsViewModel = viewModel { HiddenContactsViewModel(parentEventEmitter) }
  val state by viewModel.state.collectAsStateWithLifecycle()

  val contactSearchViewModel: ContactSearchViewModel = viewModel(
    key = "hideable-contact-search:$noteToSelf",
    factory = remember(noteToSelf) {
      ContactSearchViewModel.Factory(
        selectionLimits = SelectionLimits.NO_LIMITS,
        isMultiSelect = false,
        repository = ContactSearchRepository(),
        performSafetyNumberChecks = false,
        arbitraryRepository = null,
        searchRepository = SearchRepository(noteToSelf),
        contactSearchPagedDataSourceRepository = ContactSearchPagedDataSourceRepository(context, noteToSelf)
      )
    }
  )

  HiddenContactsScreen(
    state = state,
    onEvent = viewModel::onEvent,
    avatar = { recipientId -> AvatarImage(recipientId = recipientId, modifier = Modifier.fillMaxSize()) },
    contactPicker = { onContactPicked, modifier ->
      HideableContactPicker(
        contactSearchViewModel = contactSearchViewModel,
        onContactPicked = onContactPicked,
        modifier = modifier
      )
    }
  )
}

/**
 * A searchable list of the user's Signal contacts, which already leaves out anyone who is hidden or blocked.
 */
@Composable
private fun HideableContactPicker(
  contactSearchViewModel: ContactSearchViewModel,
  onContactPicked: (RecipientId) -> Unit,
  modifier: Modifier = Modifier
) {
  val currentOnContactPicked by rememberUpdatedState(onContactPicked)

  val query by contactSearchViewModel.query.collectAsStateWithLifecycle()

  DisposableEffect(contactSearchViewModel) {
    onDispose { contactSearchViewModel.setQuery(null) }
  }

  val clickCallbacks = remember(contactSearchViewModel) {
    object : ContactSearchAdapter.ClickCallbacks {
      override fun onStoryClicked(view: View, story: ContactSearchData.Story, isSelected: Boolean) = Unit

      override fun onKnownRecipientClicked(view: View, knownRecipient: ContactSearchData.KnownRecipient, isSelected: Boolean) {
        currentOnContactPicked(knownRecipient.recipient.id)
      }

      override fun onExpandClicked(expand: ContactSearchData.Expand) {
        contactSearchViewModel.expandSection(expand.sectionKey)
      }

      override fun onChatTypeClicked(view: View, chatTypeRow: ContactSearchData.ChatTypeRow, isSelected: Boolean) = Unit
    }
  }

  Column(modifier = modifier) {
    RecipientSearchBar(
      hint = stringResource(AppSettingsR.string.HiddenContactsScreen__search),
      query = query.orEmpty(),
      onQueryChange = contactSearchViewModel::setQuery,
      onSearch = contactSearchViewModel::setQuery,
      modifier = Modifier
        .fillMaxWidth()
        .horizontalGutters()
        .padding(vertical = 12.dp)
    )

    ContactSearch(
      viewModel = contactSearchViewModel,
      mapStateToConfiguration = ::mapStateToConfiguration,
      clickCallbacks = clickCallbacks,
      modifier = Modifier.weight(1f)
    )
  }
}

private fun mapStateToConfiguration(state: ContactSearchState): ContactSearchConfiguration {
  return ContactSearchConfiguration.build {
    query = state.query

    addSection(
      ContactSearchConfiguration.Section.Individuals(
        includeSelfMode = RecipientTable.IncludeSelfMode.Exclude,
        transportType = ContactSearchConfiguration.TransportType.PUSH,
        includeHeader = false,
        includeLetterHeaders = true
      )
    )
  }
}
