/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.privacy.hidden

import kotlinx.coroutines.rx3.await
import kotlinx.coroutines.withContext
import org.signal.appsettings.hiddencontacts.HiddenContactsState
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.concurrent.SignalDispatchers
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.util.DateUtils
import java.util.Locale

/**
 * All of the storage access behind [HiddenContactsViewModel].
 */
class HiddenContactsRepository {

  suspend fun getHiddenContacts(): List<HiddenContactsState.Contact> {
    return withContext(SignalDispatchers.Default) {
      val context = AppDependencies.application
      val locale = Locale.getDefault()

      SignalDatabase.recipients.getHiddenIdsWithTimestamps()
        .map { (id, hiddenAt) ->
          HiddenContactsState.Contact(
            id = id,
            name = Recipient.resolved(id).getDisplayName(context),
            hiddenDate = if (hiddenAt > 0) DateUtils.formatNumericDateWithYear(locale, hiddenAt) else null
          )
        }
        .sortedBy { it.name.lowercase() }
    }
  }

  suspend fun getContact(id: RecipientId): HiddenContactsState.Contact {
    return withContext(SignalDispatchers.Default) {
      HiddenContactsState.Contact(id = id, name = Recipient.resolved(id).getDisplayName(AppDependencies.application))
    }
  }

  suspend fun hide(id: RecipientId) {
    withContext(SignalDispatchers.Default) {
      ContactsManagementRepository(AppDependencies.application).hideContact(Recipient.resolved(id)).await()
    }
  }

  /** Unhiding puts the person back in the contact list, which means sharing our profile with them again. */
  suspend fun unhide(id: RecipientId) {
    withContext(SignalDispatchers.Default) {
      SignalDatabase.recipients.setProfileSharing(id, true)
    }
  }
}
