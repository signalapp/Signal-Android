/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.material.snackbar.Snackbar
import org.signal.core.ui.BottomSheetUtil
import org.signal.core.ui.compose.BottomSheets
import org.signal.core.ui.compose.Buttons
import org.signal.core.ui.compose.CollectActions
import org.signal.core.ui.compose.ComposeBottomSheetDialogFragment
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.SignalIcons
import org.signal.core.ui.compose.SignalPreviewWrapper
import org.signal.core.ui.compose.theme.SignalTheme
import org.signal.core.ui.viewModel
import org.signal.core.util.ByteSize
import org.thoughtcrime.securesms.R

/**
 * Sheet shown when manually downloading a file exceeding the max attachment size that
 * prompts the user to turn on auto-download if they want.
 */
class AutoDownloadLargeFileBottomSheet : ComposeBottomSheetDialogFragment() {

  companion object {
    fun show(fragmentManager: FragmentManager) {
      BottomSheetUtil.show(fragmentManager, BottomSheetUtil.STANDARD_BOTTOM_SHEET_FRAGMENT_TAG, AutoDownloadLargeFileBottomSheet())
    }
  }

  override val peekHeightPercentage: Float = 1f

  private val viewModel: AutoDownloadLargeFileViewModel by viewModel {
    AutoDownloadLargeFileViewModel()
  }

  @Composable
  override fun SheetContent() {
    val state by viewModel.state.collectAsStateWithLifecycle()

    CollectActions(viewModel.actions, ::handleAction)

    LaunchedEffect(Unit) {
      viewModel.onEvent(AutoDownloadLargeFileEvent.SheetCreated)
    }

    AutoDownloadLargeFileSheet(
      state = state,
      onEvent = viewModel::onEvent
    )
  }

  private fun handleAction(action: AutoDownloadLargeFileViewModel.AutoDownloadLargeFileAction) {
    when (action) {
      AutoDownloadLargeFileViewModel.AutoDownloadLargeFileAction.AutoDownloadDisabled -> {
        dismissAllowingStateLoss()
      }

      AutoDownloadLargeFileViewModel.AutoDownloadLargeFileAction.AutoDownloadEnabled -> {
        parentFragment?.view?.let { Snackbar.make(it, R.string.AutoDownloadLargeFile__enabled, Snackbar.LENGTH_SHORT).show() }
        dismissAllowingStateLoss()
      }
    }
  }
}

@Composable
internal fun AutoDownloadLargeFileSheet(
  state: AutoDownloadLargeFileViewModel.AutoDownloadState,
  onEvent: (AutoDownloadLargeFileEvent) -> Unit,
  modifier: Modifier = Modifier
) {
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    modifier = modifier
      .fillMaxWidth()
      .verticalScroll(rememberScrollState())
      .padding(horizontal = dimensionResource(id = org.signal.core.ui.R.dimen.gutter))
  ) {
    BottomSheets.Handle()

    Spacer(modifier = Modifier.size(26.dp))

    Box {
      Icon(
        imageVector = SignalIcons.File.imageVector,
        contentDescription = null,
        modifier = Modifier.size(72.dp).clip(CircleShape).background(color = Color(0xFFADB4F1)).padding(12.dp),
        tint = Color.White
      )
      CircularProgressIndicator(
        strokeWidth = 4.dp,
        strokeCap = StrokeCap.Round,
        modifier = Modifier
          .size(72.dp),
        color = Color(0xFF6A73C0)
      )
    }

    Text(
      text = stringResource(id = R.string.AutoDownloadLargeFileBottomSheet__title),
      style = MaterialTheme.typography.titleLarge,
      textAlign = TextAlign.Center,
      modifier = Modifier.padding(vertical = 8.dp)
    )

    Text(
      text = stringResource(id = R.string.AutoDownloadLargeFileBottomSheet__body, state.autoDownloadMaxBytes.toUnitString(unitSystem = ByteSize.UnitSystem.IEC)),
      style = MaterialTheme.typography.bodyLarge,
      textAlign = TextAlign.Center,
      color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    Spacer(modifier = Modifier.size(48.dp))

    Buttons.LargeTonal(
      onClick = { onEvent(AutoDownloadLargeFileEvent.DontAutoDownloadClicked) },
      modifier = Modifier
        .fillMaxWidth()
        .testTag(AutoDownloadLargeFileTestTags.BUTTON_DONT_AUTO_DOWNLOAD)
    ) {
      Text(stringResource(R.string.AutoDownloadLargeFileBottomSheet__dont_autodownload))
    }

    Spacer(modifier = Modifier.size(16.dp))

    Buttons.LargeTonal(
      onClick = { onEvent(AutoDownloadLargeFileEvent.AutoDownloadClicked) },
      colors = ButtonDefaults.filledTonalButtonColors(
        containerColor = SignalTheme.colors.colorSurface2,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
      ),
      modifier = Modifier
        .fillMaxWidth()
        .testTag(AutoDownloadLargeFileTestTags.BUTTON_AUTO_DOWNLOAD)
    ) {
      Text(stringResource(R.string.AutoDownloadLargeFileBottomSheet__autodownload))
    }
  }
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun AutoDownloadLargeFileSheetPreview() {
  AutoDownloadLargeFileSheet(
    state = AutoDownloadLargeFileViewModel.AutoDownloadState(),
    onEvent = {}
  )
}
