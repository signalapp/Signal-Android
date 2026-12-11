/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.testing

import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.crypto.ProfileKeyUtil
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.profiles.ProfileName
import org.whispersystems.signalservice.api.profiles.SignalServiceProfile
import java.util.UUID

/**
 * Inserts recipients into the database in common states. Shared by unit and instrumentation tests.
 */
object TestRecipients {

  fun insertRegistered(
    profileName: ProfileName = ProfileName.EMPTY,
    aci: ACI = ACI.from(UUID.randomUUID()),
    e164: String? = null,
    profileSharing: Boolean = true
  ): RecipientId {
    val id = if (e164 != null) {
      SignalDatabase.recipients.getAndPossiblyMerge(aci, e164)
    } else {
      SignalDatabase.recipients.getOrInsertFromServiceId(aci)
    }
    SignalDatabase.recipients.setProfileName(id, profileName)
    SignalDatabase.recipients.setProfileKeyIfAbsent(id, ProfileKeyUtil.createNew())
    SignalDatabase.recipients.setCapabilities(id, SignalServiceProfile.Capabilities(storage = true, storageServiceEncryptionV2 = true, usernameSyncMessages = true, optionalPhoneNumber = false, adminRemoveAndDelete = true))
    SignalDatabase.recipients.setProfileSharing(id, profileSharing)
    SignalDatabase.recipients.markRegistered(id, aci)
    return id
  }
}
