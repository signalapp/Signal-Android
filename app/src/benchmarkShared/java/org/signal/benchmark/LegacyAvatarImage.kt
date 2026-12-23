/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.benchmark

import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.components.AvatarImageView
import org.thoughtcrime.securesms.recipients.rememberRecipientField

/**
 * The previous [AvatarImageView]-backed AvatarImage, kept as a benchmark baseline.
 */
@Composable
fun LegacyAvatarImage(
  recipientId: RecipientId,
  modifier: Modifier = Modifier,
  useProfile: Boolean = true
) {
  val context = LocalContext.current
  val recipient by rememberRecipientField(recipientId) { this }

  AndroidView(
    factory = {
      AvatarImageView(context).apply {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        initialize(context, null)
      }
    },
    modifier = modifier
  ) {
    if (useProfile) {
      it.setAvatarUsingProfile(recipient)
    } else {
      it.setAvatar(recipient)
    }
  }
}
