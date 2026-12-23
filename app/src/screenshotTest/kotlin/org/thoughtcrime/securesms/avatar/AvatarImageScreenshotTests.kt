/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.avatar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.RtlPreview
import org.signal.core.ui.compose.SignalPreviewWrapper
import org.thoughtcrime.securesms.conversation.colors.AvatarColor
import org.thoughtcrime.securesms.database.RecipientTable
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.profiles.ProfileName
import org.thoughtcrime.securesms.recipients.Recipient

private val SIZES = listOf(24.dp, 40.dp, 96.dp)

@PreviewTest
@DayNightPreviews
@RtlPreview
@PreviewWrapper(SignalPreviewWrapper::class)
@Composable
fun AvatarImageInitials() {
  AvatarSizes(person(given = "Peter", family = "Parker", color = AvatarColor.A120))
}

@PreviewTest
@DayNightPreviews
@PreviewWrapper(SignalPreviewWrapper::class)
@Composable
fun AvatarImageSingleInitial() {
  AvatarSizes(person(given = "Wanda", family = "", color = AvatarColor.A200))
}

@PreviewTest
@DayNightPreviews
@PreviewWrapper(SignalPreviewWrapper::class)
@Composable
fun AvatarImageNameless() {
  AvatarSizes(person(given = "", family = "", color = AvatarColor.UNKNOWN))
}

@PreviewTest
@DayNightPreviews
@PreviewWrapper(SignalPreviewWrapper::class)
@Composable
fun AvatarImageGroup() {
  AvatarSizes(
    Recipient(
      id = RecipientId.from(2),
      isResolving = false,
      groupIdValue = GroupId.v2(org.signal.libsignal.zkgroup.groups.GroupMasterKey(ByteArray(32))),
      isProfileSharing = true,
      avatarColor = AvatarColor.A150
    )
  )
}

@PreviewTest
@DayNightPreviews
@PreviewWrapper(SignalPreviewWrapper::class)
@Composable
fun AvatarImageNoteToSelf() {
  AvatarSizes(person(given = "Peter", family = "Parker", color = AvatarColor.A120, isSelf = true), useProfile = false)
}

@PreviewTest
@DayNightPreviews
@PreviewWrapper(SignalPreviewWrapper::class)
@Composable
fun AvatarImageBlurred() {
  AvatarSizes(person(given = "Peter", family = "Parker", color = AvatarColor.A120, profileSharing = false, profileAvatar = "avatar"))
}

@PreviewTest
@DayNightPreviews
@PreviewWrapper(SignalPreviewWrapper::class)
@Composable
fun AvatarImageByIdOnly() {
  AvatarImage(recipientId = RecipientId.from(1), modifier = Modifier.padding(8.dp).size(40.dp))
}

@Composable
private fun AvatarSizes(recipient: Recipient, useProfile: Boolean = true) {
  Row(
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier.padding(8.dp)
  ) {
    SIZES.forEach { size: Dp ->
      AvatarImage(recipient = recipient, useProfile = useProfile, modifier = Modifier.size(size))
    }
  }
}

private fun person(
  given: String,
  family: String,
  color: AvatarColor,
  isSelf: Boolean = false,
  profileSharing: Boolean = true,
  profileAvatar: String? = null
): Recipient {
  return Recipient(
    id = RecipientId.from(1),
    isResolving = false,
    isSelf = isSelf,
    registeredValue = RecipientTable.RegisteredState.REGISTERED,
    profileName = ProfileName.fromParts(given, family),
    profileAvatar = profileAvatar,
    isProfileSharing = profileSharing,
    avatarColor = color
  )
}
