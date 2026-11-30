/*
 * Copyright 2025 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.webrtc.v2

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import org.signal.core.ui.compose.NightPreview
import org.signal.core.ui.compose.Previews
import org.signal.core.ui.compose.TriggerAlignedPopup
import org.signal.core.ui.compose.TriggerAlignedPopupState
import org.signal.core.ui.compose.theme.SignalTheme
import org.signal.emoji.EmojiImage
import org.thoughtcrime.securesms.R
import org.signal.core.ui.R as CoreUiR

data class AdditionalActionsState(
  val triggerAlignedPopupState: TriggerAlignedPopupState,
  val isShown: Boolean = false,
  val reactions: PersistentList<String> = persistentListOf(),
  val isSelfHandRaised: Boolean = false,
  val isScreenSharing: Boolean = false,
  val displayScreenShareToggle: Boolean = false,
  val isGroupCall: Boolean = true,
  val displayLogBookmark: Boolean = false,
  @Stable val listener: AdditionalActionsListener = AdditionalActionsListener.Empty
)

interface AdditionalActionsListener {
  fun onReactClick(reaction: String)
  fun onReactWithAnyClick()
  fun onRaiseHandClick(raised: Boolean)
  fun onScreenShareClick(sharing: Boolean)
  fun onLogBookmarkClick()

  object Empty : AdditionalActionsListener {
    override fun onReactClick(reaction: String) = Unit
    override fun onReactWithAnyClick() = Unit
    override fun onRaiseHandClick(raised: Boolean) = Unit
    override fun onScreenShareClick(sharing: Boolean) = Unit
    override fun onLogBookmarkClick() = Unit
  }
}

@Composable
fun AdditionalActionsPopup(
  onDismissRequest: () -> Unit,
  state: AdditionalActionsState
) {
  TriggerAlignedPopup(
    onDismissRequest = onDismissRequest,
    state = state.triggerAlignedPopupState
  ) {
    AdditionalActionsPopupContent(state = state)
  }
}

@Composable
private fun AdditionalActionsPopupContent(
  state: AdditionalActionsState
) {
  Column(
    verticalArrangement = spacedBy(12.dp),
    modifier = Modifier
      .width(IntrinsicSize.Max)
      .padding(12.dp)
  ) {
    if (state.isGroupCall) {
      CallReactionScrubber(
        reactions = state.reactions,
        listener = state.listener
      )
    }

    CallScreenMenu(
      isGroupCall = state.isGroupCall,
      onRaiseHandClick = state.listener::onRaiseHandClick,
      isSelfHandRaised = state.isSelfHandRaised,
      isScreenSharing = state.isScreenSharing,
      displayScreenShareToggle = state.displayScreenShareToggle,
      onScreenShareClick = state.listener::onScreenShareClick,
      displayLogBookmark = state.displayLogBookmark,
      onLogBookmarkClick = state.listener::onLogBookmarkClick
    )
  }
}

@Composable
private fun CallReactionScrubber(
  reactions: PersistentList<String>,
  listener: AdditionalActionsListener
) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = spacedBy(12.dp),
    modifier = Modifier
      .fillMaxWidth()
      .background(SignalTheme.colors.colorSurface2, RoundedCornerShape(percent = 50))
      .padding(12.dp)
  ) {
    reactions.forEach {
      EmojiImage(
        emoji = it,
        modifier = Modifier
          .size(32.dp)
          .clickable(onClick = {
            listener.onReactClick(it)
          })
      )
    }

    IconButton(
      onClick = listener::onReactWithAnyClick,
      modifier = Modifier.size(32.dp)
    ) {
      Image(
        imageVector = ImageVector.vectorResource(R.drawable.ic_any_emoji_32),
        contentDescription = null
      )
    }
  }
}

@Composable
private fun CallScreenMenu(
  isGroupCall: Boolean,
  isSelfHandRaised: Boolean,
  onRaiseHandClick: (Boolean) -> Unit,
  isScreenSharing: Boolean = false,
  displayScreenShareToggle: Boolean = false,
  onScreenShareClick: (Boolean) -> Unit = {},
  displayLogBookmark: Boolean = false,
  onLogBookmarkClick: () -> Unit = {}
) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .background(SignalTheme.colors.colorSurface2, RoundedCornerShape(18.dp))
  ) {
    if (isGroupCall) {
      CallScreenMenuOption(
        imageVector = ImageVector.vectorResource(R.drawable.symbol_raise_hand_24),
        title = if (isSelfHandRaised) stringResource(R.string.CallOverflowPopupWindow__lower_hand) else stringResource(R.string.CallOverflowPopupWindow__raise_hand),
        onClick = { onRaiseHandClick(!isSelfHandRaised) }
      )
    }

    if (displayScreenShareToggle) {
      CallScreenMenuOption(
        imageVector = ImageVector.vectorResource(R.drawable.symbol_screen_share_24),
        title = if (isScreenSharing) stringResource(R.string.CallOverflowPopupWindow__stop_screen_share) else stringResource(R.string.CallOverflowPopupWindow__share_screen),
        onClick = { onScreenShareClick(!isScreenSharing) }
      )
    }

    if (displayLogBookmark) {
      CallScreenMenuOption(
        imageVector = ImageVector.vectorResource(CoreUiR.drawable.symbol_error_circle_24),
        title = "Log error (internal)",
        onClick = onLogBookmarkClick
      )
    }
  }
}

@Composable
private fun CallScreenMenuOption(
  imageVector: ImageVector,
  title: String,
  onClick: () -> Unit
) {
  Row(
    horizontalArrangement = spacedBy(16.dp),
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(18.dp))
      .clickable(onClick = onClick)
      .padding(horizontal = 16.dp, vertical = 12.dp)
  ) {
    Icon(
      imageVector = imageVector,
      contentDescription = title,
      tint = MaterialTheme.colorScheme.onSurface
    )

    Text(
      text = title,
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurface
    )
  }
}

@NightPreview
@Composable
private fun ReactionsScrubberPreview() {
  Previews.Preview {
    Box(
      modifier = Modifier
        .width(IntrinsicSize.Min)
        .padding(12.dp)
    ) {
      CallReactionScrubber(
        reactions = persistentListOf(
          "\u2764\ufe0f",
          "\ud83d\udc4d",
          "\ud83d\udc4e",
          "\ud83d\ude02",
          "\ud83d\ude2e",
          "\ud83d\ude22"
        ),
        listener = AdditionalActionsListener.Empty
      )
    }
  }
}

@NightPreview
@Composable
private fun CallScreenAdditionalActionsPopupPreview() {
  Previews.Preview {
    AdditionalActionsPopupContent(
      state = AdditionalActionsState(
        isShown = false,
        reactions = persistentListOf(
          "\u2764\ufe0f",
          "\ud83d\udc4d",
          "\ud83d\udc4e",
          "\ud83d\ude02",
          "\ud83d\ude2e",
          "\ud83d\ude22"
        ),
        isSelfHandRaised = false,
        listener = AdditionalActionsListener.Empty,
        triggerAlignedPopupState = TriggerAlignedPopupState.rememberTriggerAlignedPopupState()
      )
    )
  }
}

@NightPreview
@Composable
private fun CallScreenAdditionalActionsScreenSharingPreview() {
  Previews.Preview {
    AdditionalActionsPopupContent(
      state = AdditionalActionsState(
        isGroupCall = false,
        displayScreenShareToggle = true,
        isShown = false,
        reactions = persistentListOf(
          "\u2764\ufe0f",
          "\ud83d\udc4d",
          "\ud83d\udc4e",
          "\ud83d\ude02",
          "\ud83d\ude2e",
          "\ud83d\ude22"
        ),
        isSelfHandRaised = false,
        listener = AdditionalActionsListener.Empty,
        triggerAlignedPopupState = TriggerAlignedPopupState.rememberTriggerAlignedPopupState()
      )
    )
  }
}
