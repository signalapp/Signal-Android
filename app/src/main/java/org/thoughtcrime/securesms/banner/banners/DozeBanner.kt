/*
 * Copyright 2024 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.banner.banners

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.Previews
import org.signal.core.util.ServiceUtil
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.banner.Banner
import org.thoughtcrime.securesms.banner.ui.compose.Action
import org.thoughtcrime.securesms.banner.ui.compose.DefaultBanner
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.util.PowerManagerCompat
import org.signal.core.ui.R as CoreUiR

class DozeBanner(private val context: Context) : Banner<Unit>() {

  override val enabled: Boolean
    get() = !SignalStore.account.fcmEnabled && !SignalStore.uiHints.hasPromptedOptimizeDoze() && !ServiceUtil.getPowerManager(context).isIgnoringBatteryOptimizations(context.packageName)

  override val dataFlow: Flow<Unit>
    get() = flowOf(Unit)

  private val enabledState = MutableStateFlow(enabled)

  override val stateUpdates: Flow<Unit>
    get() = enabledState.map { }

  @Composable
  override fun DisplayBanner(model: Unit, contentPadding: PaddingValues) {
    val batteryOptLauncher = rememberLauncherForActivityResult(
      contract = ActivityResultContracts.StartActivityForResult()
    ) { _ ->
      markAsPrompted()
    }

    Banner(
      contentPadding = contentPadding,
      onDismissListener = {
        markAsPrompted()
      },
      onOkListener = {
        batteryOptLauncher.launch(
          PowerManagerCompat.buildRequestIgnoreBatteryOptimizationsIntent(context)
        )
      }
    )
  }

  private fun markAsPrompted() {
    SignalStore.uiHints.setHasPromptedOptimizeDoze(true)
    enabledState.value = false
  }
}

@Composable
private fun Banner(contentPadding: PaddingValues, onDismissListener: () -> Unit = {}, onOkListener: () -> Unit = {}) {
  DefaultBanner(
    title = stringResource(id = R.string.DozeReminder_optimize_for_missing_play_services),
    body = stringResource(id = R.string.DozeReminder_this_device_does_not_support_play_services_tap_to_disable_system_battery),
    actions = listOf(
      Action(android.R.string.ok) {
        onOkListener()
      },
      Action(CoreUiR.string.Banners__not_now) {
        onDismissListener()
      }
    ),
    paddingValues = contentPadding
  )
}

@DayNightPreviews
@Composable
private fun BannerPreview() {
  Previews.Preview {
    Banner(contentPadding = PaddingValues(0.dp))
  }
}
