/*
 * Copyright 2023 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.avatar

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.dp
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.SignalPreviewWrapper
import org.thoughtcrime.securesms.conversation.colors.AvatarColor
import org.thoughtcrime.securesms.profiles.ProfileName
import org.thoughtcrime.securesms.recipients.Recipient

/**
 * Compose counterpart of [org.thoughtcrime.securesms.components.AvatarImageView]. Changes to how an avatar is chosen
 * or drawn must be made to both. Deliberate differences from the view:
 *
 * - Drawn in the first frame rather than starting out transparent.
 * - A change of avatar color or fallback kind always redraws.
 * - The disk check for the avatar file runs off the main thread, and only when the recipient doesn't already report
 *   the file. A photo that fails to load falls back.
 * - Unblurring fades the photo in over the gradient, and only if the avatar was blurred.
 * - Emoji initials redraw if they finish loading after the first draw.
 * - A change of chat color alone doesn't reload.
 *
 * @param useProfile Whether self is drawn with their profile avatar rather than as Note to Self.
 */
@Composable
fun AvatarImage(
  recipient: Recipient,
  modifier: Modifier = Modifier,
  useProfile: Boolean = true,
  contentDescription: String? = null
) {
  AvatarImage(
    recipientId = recipient.id,
    recipient = recipient,
    modifier = modifier,
    useProfile = useProfile,
    contentDescription = contentDescription
  )
}

@Composable
fun AvatarImage(
  recipientId: RecipientId,
  modifier: Modifier = Modifier,
  useProfile: Boolean = true,
  contentDescription: String? = null
) {
  AvatarImage(
    recipientId = recipientId,
    recipient = null,
    modifier = modifier,
    useProfile = useProfile,
    contentDescription = contentDescription
  )
}

@Composable
internal fun AvatarImage(
  recipientId: RecipientId,
  recipient: Recipient?,
  modifier: Modifier = Modifier,
  useProfile: Boolean = true,
  contentDescription: String? = null
) {
  val element = AvatarImageElement(
    recipientId = recipientId,
    recipient = recipient,
    useProfile = useProfile,
    inspection = LocalInspectionMode.current
  )

  val semantics = if (contentDescription != null) {
    Modifier.semantics {
      this.contentDescription = contentDescription
      role = Role.Image
    }
  } else {
    Modifier
  }

  Layout(
    modifier = modifier.then(element).then(semantics),
    measurePolicy = FillMeasurePolicy
  )
}

private val FillMeasurePolicy = MeasurePolicy { _, constraints ->
  layout(
    width = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth,
    height = if (constraints.hasBoundedHeight) constraints.maxHeight else constraints.minHeight
  ) {}
}

@DayNightPreviews
@PreviewWrapper(SignalPreviewWrapper::class)
@Composable
private fun AvatarImagePreview() {
  AvatarImage(
    recipient = Recipient(
      id = RecipientId.from(1),
      isResolving = false,
      profileName = ProfileName.fromParts("Peter", "Parker"),
      avatarColor = AvatarColor.A120
    ),
    modifier = Modifier.size(48.dp)
  )
}

@DayNightPreviews
@PreviewWrapper(SignalPreviewWrapper::class)
@Composable
private fun AvatarImageByIdPreview() {
  AvatarImage(
    recipientId = RecipientId.from(1),
    modifier = Modifier.size(48.dp)
  )
}
