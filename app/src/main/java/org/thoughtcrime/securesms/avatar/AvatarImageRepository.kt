/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.avatar

import android.content.Context
import kotlinx.coroutines.withContext
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.concurrent.SignalDispatchers
import org.thoughtcrime.securesms.jobs.RetrieveProfileAvatarJob
import org.thoughtcrime.securesms.profiles.AvatarHelper
import org.thoughtcrime.securesms.recipients.LiveRecipient
import org.thoughtcrime.securesms.recipients.Recipient

internal object AvatarImageRepository {

  fun getLive(recipientId: RecipientId): LiveRecipient = Recipient.live(recipientId)

  suspend fun hasAvatarFile(context: Context, recipientId: RecipientId): Boolean = withContext(SignalDispatchers.Default) {
    AvatarHelper.hasAvatar(context, recipientId)
  }

  fun refetchAvatar(recipient: Recipient) = RetrieveProfileAvatarJob.enqueueForceUpdate(recipient)
}
