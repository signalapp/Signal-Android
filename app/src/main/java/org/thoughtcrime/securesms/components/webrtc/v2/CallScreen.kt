/*
 * Copyright 2024 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.webrtc.v2

import android.content.res.Configuration
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.AllNightPreviews
import org.signal.core.ui.compose.BottomSheets
import org.signal.core.ui.compose.Previews
import org.signal.core.ui.compose.SignalIcons
import org.signal.core.ui.compose.TriggerAlignedPopupState
import org.signal.core.ui.compose.theme.SignalTheme
import org.signal.core.util.DimensionUnit
import org.signal.emoji.EmojiStrings
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.components.webrtc.WebRtcLocalRenderState
import org.thoughtcrime.securesms.components.webrtc.controls.RaiseHandSnackbar
import org.thoughtcrime.securesms.conversation.colors.ChatColorsPalette
import org.thoughtcrime.securesms.events.CallParticipant
import org.thoughtcrime.securesms.events.CallParticipantId
import org.thoughtcrime.securesms.events.GroupCallRaiseHandEvent
import org.thoughtcrime.securesms.events.GroupCallReactionEvent
import org.thoughtcrime.securesms.events.WebRtcViewModel
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.ringrtc.CameraState
import org.thoughtcrime.securesms.service.webrtc.PendingParticipantCollection
import kotlin.math.max
import kotlin.math.round
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import org.signal.core.ui.R as CoreUiR

private const val DRAG_HANDLE_HEIGHT = 22
private const val SHEET_TOP_PADDING = 9
private const val SHEET_BOTTOM_PADDING = 16

/**
 * In-App calling screen displaying controls, info, and participant camera feeds.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CallScreen(
  callRecipient: Recipient,
  webRtcCallState: WebRtcViewModel.State,
  isRemoteVideoOffer: Boolean,
  isInPipMode: Boolean,
  savedLocalParticipantLandscape: Boolean = false,
  callScreenState: CallScreenState,
  callControlsState: CallControlsState,
  callParticipantsPagerState: CallParticipantsPagerState,
  callScreenController: CallScreenController = CallScreenController.rememberCallScreenController(
    skipHiddenState = callControlsState.skipHiddenState,
    hasMultipleRemoteParticipants = callParticipantsPagerState.callParticipants.size > 1,
    onControlsToggled = {},
    callControlsState = callControlsState,
    callControlsListener = CallScreenControlsListener.Empty
  ),
  callScreenControlsListener: CallScreenControlsListener = CallScreenControlsListener.Empty,
  callScreenSheetDisplayListener: CallScreenSheetDisplayListener = CallScreenSheetDisplayListener.Empty,
  additionalActionsListener: AdditionalActionsListener = AdditionalActionsListener.Empty,
  pendingParticipantsListener: PendingParticipantsListener = PendingParticipantsListener.Empty,
  callParticipantUpdatePopupController: CallParticipantUpdatePopupController,
  overflowParticipants: List<CallParticipant>,
  localParticipant: CallParticipant,
  localRenderState: WebRtcLocalRenderState,
  callScreenDialogType: CallScreenDialogType,
  reactions: List<GroupCallReactionEvent>,
  callInfoView: @Composable (Float) -> Unit,
  raiseHandSnackbar: @Composable (Modifier) -> Unit,
  onNavigationClick: () -> Unit,
  onLocalPictureInPictureClicked: () -> Unit,
  onLocalPictureInPictureFocusClicked: () -> Unit,
  onControlsToggled: (Boolean) -> Unit,
  onCallScreenDialogDismissed: () -> Unit = {},
  onWifiToCellularPopupDismissed: () -> Unit = {},
  onSwipeToSpeakerHintDismissed: () -> Unit = {},
  onRemoteMuteToastDismissed: () -> Unit = {},
  isSelfAdmin: Boolean = false,
  isCallLink: Boolean = false,
  canRemoteMute: Boolean = false,
  onMuteAudio: (CallParticipant) -> Unit = {},
  onRemoveFromCall: (CallParticipant) -> Unit = {},
  onContactDetails: (CallParticipant) -> Unit = {},
  onViewSafetyNumber: (CallParticipant) -> Unit = {},
  onGoToChat: (CallParticipant) -> Unit = {}
) {
  if (webRtcCallState == WebRtcViewModel.State.CALL_INCOMING) {
    IncomingCallScreen(
      callRecipient = callRecipient,
      isVideoCall = isRemoteVideoOffer,
      callStatus = callScreenState.callStatus,
      callScreenControlsListener = callScreenControlsListener,
      localParticipant = localParticipant
    )

    return
  }

  if (isInPipMode) {
    PictureInPictureCallScreen(
      localParticipant = localParticipant,
      pendingParticipantsCount = callScreenState.pendingParticipantsState?.pendingParticipantCollection?.getUnresolvedPendingParticipants()?.size ?: 0,
      callParticipantsPagerState = callParticipantsPagerState,
      savedLocalParticipantLandscape = savedLocalParticipantLandscape
    )

    return
  }

  var peekPercentage by remember {
    mutableFloatStateOf(0f)
  }

  val scaffoldState = remember(callScreenController) { callScreenController.scaffoldState }
  val scope = rememberCoroutineScope()

  val additionalActionsPopupState = TriggerAlignedPopupState.rememberTriggerAlignedPopupState()
  val additionalActionsState = remember(
    callScreenState.reactions,
    localParticipant.isHandRaised,
    callScreenState.isLocalScreenSharing,
    callControlsState.displayEndCallButton
  ) {
    AdditionalActionsState(
      reactions = callScreenState.reactions,
      isSelfHandRaised = localParticipant.isHandRaised,
      isScreenSharing = callScreenState.isLocalScreenSharing,
      displayScreenShareToggle = callControlsState.displayEndCallButton && RemoteConfig.screenSharing,
      isGroupCall = callControlsState.isGroupCall,
      displayLogBookmark = RemoteConfig.internalUser,
      listener = additionalActionsListener,
      triggerAlignedPopupState = additionalActionsPopupState
    )
  }

  additionalActionsPopupState.display = callScreenState.displayAdditionalActionsDialog

  val hideSheet by rememberUpdatedState(newValue = scaffoldState.bottomSheetState.currentValue == SheetValue.PartiallyExpanded && !callControlsState.skipHiddenState && !callScreenState.isDisplayingControlMenu())
  LaunchedEffect(callScreenController.restartTimerRequests, hideSheet) {
    if (hideSheet) {
      delay(5.seconds)
      scaffoldState.bottomSheetState.hide()
      onControlsToggled(false)
    }
  }

  BoxWithConstraints {
    val maxHeight = constraints.maxHeight
    val maxSheetHeight = round(constraints.maxHeight * 0.66f)
    val maxOffset = maxHeight - maxSheetHeight

    var peekHeight by remember { mutableFloatStateOf(88f) }
    val effectivePeekHeight = if (callControlsState.hasAnyControls) peekHeight else 0f

    BottomSheetScaffold(
      scaffoldState = callScreenController.scaffoldState,
      sheetDragHandle = null,
      sheetPeekHeight = effectivePeekHeight.dp,
      sheetContainerColor = SignalTheme.colors.colorSurface1,
      containerColor = Color.Black,
      sheetMaxWidth = CallScreenMetrics.SheetMaxWidth,
      sheetContent = {
        BottomSheets.Handle(modifier = Modifier.align(Alignment.CenterHorizontally))

        AdditionalActionsPopup(
          onDismissRequest = callScreenControlsListener::onDismissOverflow,
          state = additionalActionsState
        )

        Box(
          modifier = Modifier
            .fillMaxWidth()
            .padding(top = SHEET_TOP_PADDING.dp, bottom = SHEET_BOTTOM_PADDING.dp)
            .heightIn(
              min = with(LocalDensity.current) { maxSheetHeight.toDp() },
              max = with(LocalDensity.current) { maxHeight.toDp() }
            )
            .onGloballyPositioned {
              val offset = it.positionInRoot().y
              val current = maxHeight - offset - DimensionUnit.DP.toPixels(peekHeight)
              val maximum = maxHeight - maxOffset - DimensionUnit.DP.toPixels(peekHeight)

              peekPercentage = current / maximum
            }
        ) {
          val callControlsAlpha = max(0f, 1 - peekPercentage)
          val callInfoAlpha = max(0f, peekPercentage)

          if (callInfoAlpha > 0f) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
              callInfoView(callInfoAlpha)
            }
          }

          if (callControlsAlpha > 0f) {
            CallControls(
              callControlsState = callControlsState,
              callScreenControlsListener = callScreenControlsListener,
              callScreenSheetDisplayListener = callScreenSheetDisplayListener,
              displayVideoTooltip = callScreenState.displayVideoTooltip,
              additionalActionsState = additionalActionsState,
              audioOutputPickerController = callScreenController.audioOutputPickerController,
              modifier = Modifier
                .fillMaxWidth()
                .alpha(callControlsAlpha)
                .onSizeChanged {
                  peekHeight = DimensionUnit.PIXELS.toDp(it.height.toFloat()) + DRAG_HANDLE_HEIGHT + SHEET_TOP_PADDING + SHEET_BOTTOM_PADDING
                }
            )
          }
        }
      }
    ) {
      val padding by animateDpAsState(
        targetValue = if (scaffoldState.bottomSheetState.targetValue != SheetValue.Hidden) it.calculateBottomPadding() else 0.dp,
        label = "animate-as-state"
      )

      // With the bars left up, content still has to clear the nav bar once the sheet is gone.
      val isFullBleed = rememberIsFullBleedCall(callParticipantsPagerState.callParticipants.size)
      val navigationBarInset = WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding()
      val bottomInset = if (isFullBleed) padding else maxOf(padding, navigationBarInset)

      // The pip clears the system bars itself, so exclude what the nav bar already covers.
      val pipBottomInset = (padding - navigationBarInset).coerceAtLeast(0.dp)
      val isLocalVideoLandscape = rememberIsLocalVideoLandscape(localParticipant)
      val callScreenMetrics = rememberCallScreenMetrics()

      // The pip lines up with the overflow strip when there is one. CallElementsLayout needs the same value.
      val pipMargin = if (overflowParticipants.isEmpty()) PipMargin else callScreenMetrics.overflowStripEdgeInset

      val onCallInfoClick: () -> Unit = {
        scope.launch {
          if (scaffoldState.bottomSheetState.currentValue == SheetValue.Expanded) {
            scaffoldState.bottomSheetState.partialExpand()
          } else {
            scaffoldState.bottomSheetState.expand()
          }
        }
      }

      @Composable
      fun PendingParticipantsInternal(modifier: Modifier = Modifier) {
        val state = remember(callScreenState.pendingParticipantsState) {
          callScreenState.pendingParticipantsState
        }

        if (state != null) {
          PendingParticipants(
            pendingParticipantsState = state,
            pendingParticipantsListener = pendingParticipantsListener,
            modifier = Modifier
              .fillMaxWidth()
              .then(modifier)
          )
        }
      }

      if (webRtcCallState.isPreJoinOrNetworkUnavailable ||
        webRtcCallState == WebRtcViewModel.State.CALL_OUTGOING ||
        webRtcCallState == WebRtcViewModel.State.CALL_RINGING ||
        (webRtcCallState.inOngoingCall && callParticipantsPagerState.callParticipants.isEmpty())
      ) {
        if (localParticipant.isVideoEnabled) {
          LargeLocalVideoRenderer(
            localParticipant = localParticipant
          )
        }

        if (webRtcCallState.isPreJoinOrNetworkUnavailable) {
          CallScreenPreJoinOverlay(
            callRecipient = callRecipient,
            callStatus = callScreenState.callStatus,
            localParticipant = localParticipant,
            onNavigationClick = onNavigationClick,
            onCallInfoClick = onCallInfoClick,
            onCameraToggleClick = callScreenControlsListener::onCameraDirectionChanged,
            isLocalVideoEnabled = localParticipant.isVideoEnabled,
            isMoreThanOneCameraAvailable = localParticipant.isMoreThanOneCameraAvailable,
            bottomSheetPadding = padding
          )
        } else {
          CallScreenJoiningOverlay(
            callRecipient = callRecipient,
            callStatus = callScreenState.callStatus,
            localParticipant = localParticipant,
            isLocalVideoEnabled = localParticipant.isVideoEnabled,
            isMoreThanOneCameraAvailable = localParticipant.isMoreThanOneCameraAvailable,
            isWaitingToBeLetIn = callScreenState.isWaitingToBeLetIn,
            bottomSheetPadding = padding,
            onNavigationClick = onNavigationClick,
            onCallInfoClick = onCallInfoClick,
            onCameraToggleClick = callScreenControlsListener::onCameraDirectionChanged,
            pendingParticipantsSlot = ::PendingParticipantsInternal
          )
        }
      } else if (webRtcCallState.isPassedPreJoin) {
        var longPressedParticipantId by remember { mutableStateOf<CallParticipantId?>(null) }
        var longPressWindowOffset by remember { mutableStateOf(Offset.Zero) }
        var anchorWindowOrigin by remember { mutableStateOf(Offset.Zero) }
        val longPressedParticipant = longPressedParticipantId?.let { id ->
          callParticipantsPagerState.callParticipants.find { it.callParticipantId == id }
        }
        val density = LocalDensity.current
        val contextMenuAnchorOffset = remember(longPressWindowOffset, anchorWindowOrigin, density) {
          val local = longPressWindowOffset - anchorWindowOrigin
          with(density) { IntOffset(local.x.toInt(), local.y.toInt()) }
        }

        CallElementsLayout(
          callGridSlot = {
            Box(modifier = Modifier.onGloballyPositioned { anchorWindowOrigin = it.positionInRoot() }) {
              CallParticipantsPager(
                callParticipantsPagerState = callParticipantsPagerState,
                pagerState = callScreenController.callParticipantsVerticalPagerState,
                modifier = Modifier
                  .fillMaxSize()
                  .clickable(
                    onClick = {
                      scope.launch {
                        callScreenController.handleEvent(CallScreenController.Event.TOGGLE_CONTROLS)
                      }
                    },
                    enabled = !callControlsState.skipHiddenState
                  ),
                onTap = {
                  if (!callControlsState.skipHiddenState) {
                    scope.launch {
                      callScreenController.handleEvent(CallScreenController.Event.TOGGLE_CONTROLS)
                    }
                  }
                },
                onParticipantLongPress = { participant, windowOffset ->
                  longPressedParticipantId = participant.callParticipantId
                  longPressWindowOffset = windowOffset
                }
              )

              Box(modifier = Modifier.offset { contextMenuAnchorOffset }) {
                ParticipantContextMenu(
                  participant = longPressedParticipant,
                  isSelfAdmin = isSelfAdmin,
                  isCallLink = isCallLink,
                  canRemoteMute = canRemoteMute,
                  onDismiss = { longPressedParticipantId = null },
                  onMuteAudio = onMuteAudio,
                  onRemoveFromCall = onRemoveFromCall,
                  onContactDetails = onContactDetails,
                  onViewSafetyNumber = onViewSafetyNumber,
                  onGoToChat = onGoToChat
                )
              }
            }
          },
          pictureInPictureSlot = {
            MoveableLocalVideoRenderer(
              localParticipant = localParticipant,
              localRenderState = localRenderState,
              savedLocalParticipantLandscape = savedLocalParticipantLandscape,
              onClick = onLocalPictureInPictureClicked,
              onToggleCameraDirectionClick = callScreenControlsListener::onCameraDirectionChanged,
              onFocusLocalParticipantClick = onLocalPictureInPictureFocusClicked,
              isVideoLandscape = isLocalVideoLandscape,
              margin = pipMargin,
              modifier = Modifier.fillMaxSize()
            )
          },
          reactionsSlot = {
            CallScreenReactionsContainer(
              reactions = reactions,
              modifier = Modifier.fillMaxSize()
            )
          },
          raiseHandSlot = {
            Box(
              modifier = Modifier.fillMaxWidth(),
              contentAlignment = Alignment.CenterEnd
            ) {
              raiseHandSnackbar(
                Modifier.padding(bottom = 16.dp)
              )
            }
          },
          callLinkBarSlot = {
            PendingParticipantsInternal(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp))
          },
          callOverflowSlot = {
            val metrics = callScreenMetrics
            if (overflowParticipants.isNotEmpty()) {
              val lineType = if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                LayoutStrategyLineType.COLUMN
              } else {
                LayoutStrategyLineType.ROW
              }

              CallParticipantsOverflow(
                lineType = lineType,
                overflowParticipants = overflowParticipants,
                modifier = when (lineType) {
                  LayoutStrategyLineType.COLUMN ->
                    Modifier
                      .padding(end = metrics.overflowStripEdgeInset)
                      .width(metrics.overflowParticipantRendererSize)

                  LayoutStrategyLineType.ROW ->
                    Modifier
                      .padding(top = metrics.overflowStripGridGap, bottom = metrics.overflowStripEdgeInset)
                      .height(metrics.overflowParticipantRendererSize)
                }
              )
            }
          },
          audioIndicatorSlot = {
            if (callParticipantsPagerState.callParticipants.size == 1) {
              val participant = callParticipantsPagerState.callParticipants.first()
              ParticipantAudioIndicator(
                participant = participant,
                selfPipMode = SelfPipMode.NOT_SELF_PIP
              )
            }
          },
          bottomInset = bottomInset,
          pipBottomInset = pipBottomInset,
          bottomSheetWidth = CallScreenMetrics.SheetMaxWidth,
          isLocalVideoLandscape = isLocalVideoLandscape,
          pipMargin = pipMargin,
          localRenderState = localRenderState,
          modifier = Modifier.fillMaxSize()
        )

        AnimatedVisibility(
          visible = scaffoldState.bottomSheetState.targetValue != SheetValue.Hidden,
          enter = fadeIn(),
          exit = fadeOut()
        ) {
          CallScreenTopBar(
            callRecipient = callRecipient,
            callStatus = callScreenState.callStatus,
            onNavigationClick = onNavigationClick,
            onCallInfoClick = onCallInfoClick,
            modifier = Modifier.padding(bottom = padding)
          )
        }
      }

      Box(
        modifier = Modifier
          .fillMaxSize()
          .padding(bottom = bottomInset)
      ) {
        AnimatedCallStateUpdate(
          callControlsChange = callScreenState.callControlsChange,
          modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(bottom = 20.dp)
        )
      }
    }
  }

  if (callScreenState.isParticipantUpdatePopupEnabled) {
    CallParticipantUpdatePopup(
      controller = callParticipantUpdatePopupController,
      modifier = Modifier
        .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)
        .fillMaxWidth()
    )
  }

  WifiToCellularPopup(
    visible = callScreenState.displayWifiToCellularPopup,
    onDismiss = onWifiToCellularPopupDismissed,
    modifier = Modifier
      .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)
      .fillMaxWidth()
  )

  SwipeToSpeakerHintPopup(
    hintType = callScreenState.swipeHint,
    onDismiss = onSwipeToSpeakerHintDismissed,
    modifier = Modifier
      .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)
      .fillMaxWidth()
  )

  RemoteMuteToastPopup(
    message = callScreenState.remoteMuteToastMessage,
    onDismiss = onRemoteMuteToastDismissed,
    modifier = Modifier
      .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)
      .fillMaxWidth()
  )

  CallScreenDialog(callScreenDialogType, onCallScreenDialogDismissed)
}

/**
 * Full-screen local video renderer displayed when the user is in pre-call state.
 * Audio indicator is handled by the overlay composables.
 */
@Composable
private fun LargeLocalVideoRenderer(
  localParticipant: CallParticipant,
  modifier: Modifier = Modifier
) {
  RemoteParticipantContent(
    participant = localParticipant,
    renderInPip = false,
    raiseHandAllowed = false,
    mirrorVideo = !localParticipant.isScreenSharing && localParticipant.cameraDirection == CameraState.Direction.FRONT,
    showAudioIndicator = false,
    onInfoMoreInfoClick = null,
    modifier = modifier
      .fillMaxSize()
  )
}

/**
 * Wrapper for a CallStateUpdate popup that animates its display on the screen, sliding up from either
 * above the controls or from the bottom of the screen if the controls are hidden.
 */
@Composable
private fun AnimatedCallStateUpdate(
  callControlsChange: CallControlsChange?,
  modifier: Modifier = Modifier
) {
  AnimatedContent(
    label = "call-state-update",
    targetState = callControlsChange,
    contentAlignment = Alignment.BottomCenter,
    transitionSpec = {
      (
        fadeIn(animationSpec = tween(220, delayMillis = 90)) +
          scaleIn(initialScale = 0.92f, animationSpec = tween(220, delayMillis = 90))
        )
        .togetherWith(fadeOut(animationSpec = tween(90)))
        .using(sizeTransform = null)
    },
    modifier = modifier
  ) {
    if (it != null) {
      CallStateUpdatePopup(
        callControlsChange = it
      )
    }
  }
}

@Composable
private fun ParticipantContextMenu(
  participant: CallParticipant?,
  isSelfAdmin: Boolean,
  isCallLink: Boolean,
  canRemoteMute: Boolean,
  onDismiss: () -> Unit,
  onMuteAudio: (CallParticipant) -> Unit,
  onRemoveFromCall: (CallParticipant) -> Unit,
  onContactDetails: (CallParticipant) -> Unit,
  onViewSafetyNumber: (CallParticipant) -> Unit,
  onGoToChat: (CallParticipant) -> Unit
) {
  DropdownMenu(
    expanded = participant != null,
    onDismissRequest = onDismiss
  ) {
    val resolved = participant ?: return@DropdownMenu

    DropdownMenuItem(
      text = {
        Text(
          text = resolved.recipient.getShortDisplayName(androidx.compose.ui.platform.LocalContext.current),
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.onSurface
        )
      },
      onClick = {},
      enabled = false
    )

    // Divider (default divider has too much padding)
    Box(
      Modifier
        .fillMaxWidth()
        .height(1.5.dp)
        .background(color = MaterialTheme.colorScheme.surfaceVariant)
    )

    if (canRemoteMute && resolved.isMicrophoneEnabled) {
      DropdownMenuItem(
        text = { Text(stringResource(R.string.CallParticipantSheet__mute_audio)) },
        leadingIcon = { Icon(painter = painterResource(R.drawable.symbol_mic_slash_24), contentDescription = null) },
        onClick = {
          onMuteAudio(resolved)
          onDismiss()
        }
      )
    }

    if (isSelfAdmin && isCallLink) {
      DropdownMenuItem(
        text = { Text(stringResource(R.string.CallParticipantSheet__remove_from_call)) },
        leadingIcon = { Icon(painter = SignalIcons.MinusCircle.painter, contentDescription = null) },
        onClick = {
          onRemoveFromCall(resolved)
          onDismiss()
        }
      )
    }

    DropdownMenuItem(
      text = { Text(stringResource(R.string.CallParticipantSheet__contact_details)) },
      leadingIcon = { Icon(painter = painterResource(CoreUiR.drawable.symbol_person_24), contentDescription = null) },
      onClick = {
        onContactDetails(resolved)
        onDismiss()
      }
    )

    DropdownMenuItem(
      text = { Text(stringResource(R.string.ConversationSettingsFragment__view_safety_number)) },
      leadingIcon = { Icon(painter = painterResource(R.drawable.symbol_safety_number_24), contentDescription = null) },
      onClick = {
        onViewSafetyNumber(resolved)
        onDismiss()
      }
    )

    DropdownMenuItem(
      text = { Text(stringResource(R.string.CallContextMenu__go_to_chat)) },
      leadingIcon = { Icon(painter = painterResource(R.drawable.symbol_open_24), contentDescription = null) },
      onClick = {
        onGoToChat(resolved)
        onDismiss()
      }
    )
  }
}

@AllNightPreviews
@Composable
private fun ParticipantContextMenuAdminPreview() {
  Previews.Preview {
    Box {
      ParticipantContextMenu(
        participant = CallParticipant(
          recipient = Recipient(isResolving = false, systemContactName = "Peter Parker"),
          isMicrophoneEnabled = true
        ),
        isSelfAdmin = true,
        isCallLink = true,
        canRemoteMute = true,
        onDismiss = {},
        onMuteAudio = {},
        onRemoveFromCall = {},
        onContactDetails = {},
        onViewSafetyNumber = {},
        onGoToChat = {}
      )
    }
  }
}

@AllNightPreviews
@Composable
private fun ParticipantContextMenuNonAdminPreview() {
  Previews.Preview {
    Box {
      ParticipantContextMenu(
        participant = CallParticipant(
          recipient = Recipient(isResolving = false, systemContactName = "Gwen Stacy")
        ),
        isSelfAdmin = false,
        isCallLink = false,
        canRemoteMute = true,
        onDismiss = {},
        onMuteAudio = {},
        onRemoveFromCall = {},
        onContactDetails = {},
        onViewSafetyNumber = {},
        onGoToChat = {}
      )
    }
  }
}

@AllNightPreviews
@Composable
private fun CallScreenPreview() {
  val participants = remember {
    (1..10).map {
      CallParticipant(
        callParticipantId = CallParticipantId(0, RecipientId.from(it.toLong())),
        recipient = Recipient(
          isResolving = false,
          chatColorsValue = ChatColorsPalette.UNKNOWN_CONTACT
        )
      )
    }
  }

  Previews.Preview {
    CallScreen(
      callRecipient = Recipient(systemContactName = "Test User"),
      webRtcCallState = WebRtcViewModel.State.CALL_CONNECTED,
      isRemoteVideoOffer = false,
      isInPipMode = false,
      callScreenState = CallScreenState(
        callStatus = "Connecting...",
        pendingParticipantsState = PendingParticipantsState(
          pendingParticipantCollection = PendingParticipantCollection(
            participantMap = mapOf(
              RecipientId.from(2) to PendingParticipantCollection.Entry(
                recipient = Recipient(id = RecipientId.from(2L), isResolving = false, systemContactName = "Miles Morales"),
                state = PendingParticipantCollection.State.PENDING,
                stateChangeAt = System.currentTimeMillis().milliseconds,
                denialCount = 0
              )
            )
          ),
          isInPipMode = false
        )
      ),
      callControlsState = CallControlsState(
        displayMicToggle = true,
        isMicEnabled = true,
        displayVideoToggle = true,
        displayGroupRingingToggle = true,
        displayStartCallButton = false
      ),
      callParticipantsPagerState = CallParticipantsPagerState(
        callParticipants = participants,
        focusedParticipant = participants.first()
      ),
      localParticipant = CallParticipant(
        recipient = Recipient(
          isResolving = false,
          isSelf = true
        ),
        isVideoEnabled = true,
        cameraState = CameraState(
          CameraState.Direction.FRONT,
          2
        )
      ),
      localRenderState = WebRtcLocalRenderState.SMALLER_RECTANGLE,
      callScreenDialogType = CallScreenDialogType.NONE,
      callInfoView = {
        Text(text = "Call Info View Preview", modifier = Modifier.alpha(it))
      },
      raiseHandSnackbar = {
        RaiseHandSnackbar.View(
          raisedHandsState = listOf(
            GroupCallRaiseHandEvent(
              sender = CallParticipant(
                recipient = Recipient(
                  isResolving = false,
                  systemContactName = "Miles Morales"
                )
              ),
              timestampMillis = System.currentTimeMillis()
            )
          ),
          speechEvent = null,
          showCallInfoListener = {},
          modifier = it
        )
      },
      onNavigationClick = {},
      onLocalPictureInPictureClicked = {},
      onLocalPictureInPictureFocusClicked = {},
      overflowParticipants = participants,
      onControlsToggled = {},
      reactions = listOf(
        GroupCallReactionEvent(
          sender = participants[0].recipient,
          timestamp = System.currentTimeMillis(),
          reaction = EmojiStrings.GIFT
        )
      ),
      callParticipantUpdatePopupController = remember { CallParticipantUpdatePopupController() }
    )
  }
}
