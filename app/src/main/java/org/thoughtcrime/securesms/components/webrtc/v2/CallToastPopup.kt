/*
 * Copyright 2025 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.webrtc.v2

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import org.signal.core.ui.compose.NightPreview
import org.signal.core.ui.compose.Previews
import org.thoughtcrime.securesms.R
import kotlin.time.Duration.Companion.seconds
import org.signal.core.ui.R as CoreUiR

/**
 * A short message with an icon shown at the top of the call screen.
 */
data class CallToast(
  val message: String,
  @param:DrawableRes val icon: Int
)

/**
 * Popup that displays a [CallToast] during a call.
 */
@Composable
fun CallToastPopup(
  toast: CallToast?,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier
) {
  var lastToast by remember { mutableStateOf(toast) }
  if (toast != null) {
    lastToast = toast
  }

  CallScreenPopup(
    visible = toast != null,
    onDismiss = onDismiss,
    displayDuration = 3.seconds,
    modifier = modifier
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)
    ) {
      Icon(
        imageVector = ImageVector.vectorResource(id = lastToast?.icon ?: R.drawable.ic_mic_off_solid_18),
        contentDescription = null,
        tint = colorResource(CoreUiR.color.signal_light_colorOnSecondaryContainer),
        modifier = Modifier.size(18.dp)
      )

      Text(
        text = lastToast?.message ?: "",
        color = colorResource(CoreUiR.color.signal_light_colorOnSecondaryContainer),
        modifier = Modifier.padding(start = 8.dp)
      )
    }
  }
}

@NightPreview
@Composable
private fun CallToastPopupPreview() {
  Previews.Preview {
    CallToastPopup(
      toast = CallToast(message = "Alex muted you", icon = R.drawable.ic_mic_off_solid_18),
      onDismiss = {}
    )
  }
}
