/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.compose

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import org.signal.core.ui.BottomSheetUtil
import org.signal.core.ui.compose.BottomSheets
import org.signal.core.ui.compose.Buttons
import org.signal.core.ui.compose.ComposeBottomSheetDialogFragment
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.Previews
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.util.LocalMetrics

/**
 * Explains that Data Saver is delaying notifications and links to the system screen where Signal can be given unrestricted data.
 */
class DataSaverNotificationBottomSheet : ComposeBottomSheetDialogFragment() {

  companion object {
    private val TAG = Log.tag(DataSaverNotificationBottomSheet::class)

    @JvmStatic
    fun show(fragmentManager: FragmentManager) {
      if (fragmentManager.findFragmentByTag(BottomSheetUtil.STANDARD_BOTTOM_SHEET_FRAGMENT_TAG) == null) {
        BottomSheetUtil.show(fragmentManager, BottomSheetUtil.STANDARD_BOTTOM_SHEET_FRAGMENT_TAG, DataSaverNotificationBottomSheet())
        SignalStore.uiHints.lastDataSaverPrompt = System.currentTimeMillis()
      }
    }

    fun openUnrestrictedDataSettings(context: Context) {
      val packageUri = Uri.parse("package:${context.packageName}")
      if (Build.VERSION.SDK_INT >= 24) {
        try {
          context.startActivity(Intent(Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS, packageUri))
          return
        } catch (e: ActivityNotFoundException) {
          Log.w(TAG, "No activity for unrestricted data settings, falling back to app details.", e)
        }
      }

      try {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))
      } catch (e: ActivityNotFoundException) {
        Log.w(TAG, "No activity for app details settings.", e)
      }
    }
  }

  override val peekHeightPercentage: Float = 0.66f

  @Composable
  override fun SheetContent() {
    DataSaverSheet(
      onOpenSettings = this::onOpenSettings,
      onDismiss = this::onNoThanks
    )
  }

  private fun onOpenSettings() {
    Log.i(TAG, "Opening unrestricted data settings, clearing local metrics.")
    openUnrestrictedDataSettings(requireContext())
    LocalMetrics.clear()
    SignalStore.uiHints.hasDismissedDataSaverPrompt = true
    dismissAllowingStateLoss()
  }

  private fun onNoThanks() {
    Log.i(TAG, "User declined to change Data Saver settings.")
    SignalStore.uiHints.hasDismissedDataSaverPrompt = true
    dismissAllowingStateLoss()
  }
}

@Composable
private fun DataSaverSheet(onOpenSettings: () -> Unit = {}, onDismiss: () -> Unit = {}) {
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    modifier = Modifier
      .verticalScroll(rememberScrollState())
      .fillMaxWidth()
      .wrapContentSize(Alignment.Center)
  ) {
    BottomSheets.Handle()
    Icon(
      painterResource(id = R.drawable.ic_troubleshoot_notification),
      contentDescription = null,
      tint = Color.Unspecified,
      modifier = Modifier.padding(top = 32.dp, bottom = 8.dp)
    )
    Text(
      text = stringResource(id = R.string.DataSaverNotificationBottomSheet__notifications_may_be_delayed),
      style = MaterialTheme.typography.headlineSmall,
      textAlign = TextAlign.Center,
      color = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
    )
    Text(
      text = stringResource(id = R.string.DataSaverNotificationBottomSheet__allow_unrestricted_data),
      style = MaterialTheme.typography.bodyLarge,
      textAlign = TextAlign.Center,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(horizontal = 24.dp)
    )
    Row(
      modifier = Modifier.padding(top = 60.dp, bottom = 24.dp, start = 24.dp, end = 24.dp)
    ) {
      Buttons.MediumTonal(
        onClick = onDismiss,
        modifier = Modifier
          .padding(end = 12.dp)
          .weight(1f)
      ) {
        Text(stringResource(id = R.string.DataSaverNotificationBottomSheet__no_thanks))
      }
      Buttons.MediumTonal(
        onClick = onOpenSettings,
        modifier = Modifier
          .padding(start = 12.dp)
          .weight(1f)
      ) {
        Text(stringResource(id = R.string.DataSaverNotificationBottomSheet__open_settings))
      }
    }
  }
}

@DayNightPreviews
@Composable
private fun DataSaverSheetPreview() {
  Previews.BottomSheetContentPreview {
    DataSaverSheet()
  }
}
