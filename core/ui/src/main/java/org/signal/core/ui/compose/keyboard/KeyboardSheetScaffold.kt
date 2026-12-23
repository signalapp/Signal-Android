/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.ui.compose.keyboard

import android.os.Build
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.AnchoredDraggableDefaults
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.onConsumedWindowInsetsChanged
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import org.signal.core.ui.compose.BottomSheets
import org.signal.core.ui.compose.LEGACY_INSET_SDK
import org.signal.core.ui.compose.safeDrawingCompat
import org.signal.core.ui.compose.systemBarsCompat
import org.signal.core.ui.getWindowSizeClass
import org.signal.core.ui.isHeightCompact
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

/** Shapes back gesture progress into travel. Matches the platform's IME hide curve. */
private val BACK_TRACKING_EASING = FastOutLinearInEasing

/** Settles the keyboard once a back gesture lets go. */
private val BACK_SETTLE_MOTION = spring<Float>(
  dampingRatio = Spring.DampingRatioNoBouncy,
  stiffness = Spring.StiffnessMediumLow
)

/** How long to hold space for a system keyboard that was asked for but never appeared. */
private val SYSTEM_KEYBOARD_ARRIVAL_TIMEOUT = 1.seconds

private val SHEET_POSITIONAL_THRESHOLD = 56.dp

/** Moves the sheet between heights. Never bouncy, since an overshoot would lift the sheet off the bottom of the window. */
private val SHEET_MOTION = spring<Float>(
  dampingRatio = Spring.DampingRatioNoBouncy,
  stiffness = 700f
)

/** Puts the sheet away, quicker than it comes up. */
private val SHEET_HIDE_MOTION = spring<Float>(
  dampingRatio = Spring.DampingRatioNoBouncy,
  stiffness = 3800f
)

private enum class SheetAnchor {
  Hidden,
  PartiallyExpanded,
  Expanded
}

/** How much taller than a keyboard an expandable sheet grows, short of what it is allowed to cover. */
private const val EXPANDED_HEIGHT_MULTIPLIER = 2f

/**
 * Displays [content] alongside keyboards of our own that stand in for the system keyboard.
 *
 * Only one is ever up, and never alongside the system keyboard. The scaffold owns every window inset,
 * handing [content] an already-inset space to lay out in.
 *
 * A keyboard declared expandable can be dragged past keyboard height to fill the window; the
 * scaffold gives it a drag handle, and [content] behind it stays interactive. [content] keeps the
 * size it had at keyboard height throughout, so nothing reflows while the sheet moves. Once expanded, a
 * downward drag the keyboard's own scrolling content has no room for brings it back to keyboard height.
 *
 * @param controller Requests which keyboard is up. Stable, so view code may hold one.
 * @param onAction Receives everything the host may need to act on.
 * @param keyboardsProvider Declares the available keyboards.
 * @param keyboardHeight Bounds on how tall a keyboard may be.
 * @param adjustContentForInput False to let a keyboard cover [content] rather than resize it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeyboardSheetScaffold(
  controller: KeyboardSheetController,
  onAction: (KeyboardSheetAction) -> Unit,
  keyboardsProvider: KeyboardSheetScope.() -> Unit,
  modifier: Modifier = Modifier,
  keyboardHeight: KeyboardSheetHeight = KeyboardSheetHeight(),
  adjustContentForInput: Boolean = true,
  content: @Composable () -> Unit
) {
  val registry = remember(keyboardsProvider) { KeyboardSheetRegistry().apply(keyboardsProvider) }

  val currentOnAction by rememberUpdatedState(onAction)

  val density = LocalDensity.current
  val imeInsets = WindowInsets.ime
  val imeAnimationTarget = WindowInsets.imeAnimationTarget
  val windowHeightPx = LocalWindowInfo.current.containerSize.height

  val systemKeyboard = LocalSoftwareKeyboardController.current

  val resources = LocalResources.current
  val configuration = LocalConfiguration.current
  val isHeightCompact = remember(resources, configuration) { resources.getWindowSizeClass().isHeightCompact }

  val minimumHeightPx = with(density) { keyboardHeight.minimum.roundToPx() }
  val topMarginPx = with(density) { keyboardHeight.topMargin.roundToPx() }

  val activeKey = controller.current?.takeIf { registry.isEnabled(it) }

  // Legacy APIs only deliver the IME target here, measured from the window bottom rather than ours.
  val isLegacyInsets = Build.VERSION.SDK_INT <= LEGACY_INSET_SDK
  val view = LocalView.current
  var windowBottomGapPx by remember { mutableIntStateOf(0) }
  val imeInsetMissing = { isLegacyInsets && imeInsets.getBottom(density) == 0 }
  val imeTargetBottomPx = {
    val gapPx = if (isLegacyInsets) windowBottomGapPx else 0
    (imeAnimationTarget.getBottom(density) - gapPx).coerceAtLeast(0)
  }

  // The target, so a hide reads as gone the moment it is asked for rather than a whole animation later.
  val systemKeyboardVisible = imeTargetBottomPx() > 0

  // Whether the live inset has yet to catch up with the target. Deliberately not imeAnimationSource,
  // which the platform leaves behind whenever an animation ends without a duration to run down, and
  // which would then read as animating until the next keyboard came and went. Derived, so the frames
  // the live inset walks through are not each a recomposition.
  val systemKeyboardAnimating by remember(imeInsets, imeAnimationTarget, density) {
    derivedStateOf { !imeInsetMissing() && imeInsets.getBottom(density) != imeAnimationTarget.getBottom(density) }
  }

  SideEffect {
    controller.isSystemKeyboardVisible = systemKeyboardVisible
  }

  // The controller outlives us. current is left set so a rebuilt view restores its keyboard.
  DisposableEffect(controller) {
    onDispose {
      controller.isSystemKeyboardVisible = false
      controller.awaitingSystemKeyboard = false
    }
  }

  var hasReportedKeyboardVisibility by remember { mutableStateOf(false) }
  LaunchedEffect(systemKeyboardVisible) {
    if (hasReportedKeyboardVisibility) {
      currentOnAction(KeyboardSheetAction.SystemKeyboardVisibilityChanged(systemKeyboardVisible))
    }
    hasReportedKeyboardVisibility = true
  }

  LaunchedEffect(controller.awaitingSystemKeyboard) {
    if (controller.awaitingSystemKeyboard) {
      delay(SYSTEM_KEYBOARD_ARRIVAL_TIMEOUT)
      controller.awaitingSystemKeyboard = false
    }
  }

  // From the animation target, not the live inset, which walks down through every closing frame.
  LaunchedEffect(imeAnimationTarget, density, minimumHeightPx, isHeightCompact) {
    if (isHeightCompact) {
      return@LaunchedEffect
    }

    snapshotFlow { imeTargetBottomPx() }
      .filter { it > minimumHeightPx }
      .distinctUntilChanged()
      .collect {
        controller.keyboardHeightPx = it
        currentOnAction(KeyboardSheetAction.SystemKeyboardHeightMeasured(it))
      }
  }

  // Keeps ours and the system keyboard from disagreeing in both directions, since the system keyboard
  // can come and go without the scaffold being told. Read off the inset rather than
  // systemKeyboardVisible, which is computed in composition and would leave a snapshotFlow emitting
  // one captured value for good.
  LaunchedEffect(imeAnimationTarget, density) {
    snapshotFlow { imeAnimationTarget.getBottom(density) > 0 }
      .distinctUntilChanged()
      .dropWhile { visible -> !visible }
      .collect { visible ->
        if (visible) {
          if (controller.current != null && !controller.isEnteringText.value && !controller.isBehindHostWindow) {
            controller.hideForSystemKeyboard()
          }
        } else if (controller.isEnteringText.value) {
          controller.endTextEntry()
        }
      }
  }

  // Text entry and the system keyboard it needs go away together, from here, because this is also
  // where the sheet comes back down. Leaving it to the content's field would let the IME service take
  // its own time noticing nothing is focused, trailing the keyboard out a beat behind the height.
  LaunchedEffect(controller, systemKeyboard) {
    controller.isEnteringText
      .dropWhile { entering -> !entering }
      .filter { entering -> !entering }
      .collect {
        // Unless the host is taking the keyboard over for a field of its own, which is the one way
        // out of text entry that wants to keep it. [KeyboardSheetController.hideForSystemKeyboard]
        // sets both in the one call, so this reads the same state the emission was made from.
        if (!controller.awaitingSystemKeyboard) {
          systemKeyboard?.hide()
        }
      }
  }

  // dropWhile rather than drop, so a composition that starts mid-animation still reports that settle.
  LaunchedEffect(imeInsets, imeAnimationTarget, density) {
    snapshotFlow { imeInsets.getBottom(density) == imeAnimationTarget.getBottom(density) }
      .distinctUntilChanged()
      .dropWhile { settled -> settled }
      .filter { settled -> settled }
      .collect {
        controller.awaitingSystemKeyboard = false
        currentOnAction(KeyboardSheetAction.SystemKeyboardAnimationEnded)
      }
  }

  val heightPx = keyboardHeight.resolve(
    preferredPx = controller.keyboardHeightPx,
    windowHeightPx = windowHeightPx,
    minimumPx = minimumHeightPx,
    topMarginPx = topMarginPx
  )
  val height = with(density) { heightPx.toDp() }

  val backProgress = remember { Animatable(0f) }
  val scope = rememberCoroutineScope()

  // Read through rememberUpdatedState rather than captured: these lambdas outlive the composition
  // that built the sheet, and keying the remember on density instead would rebuild the sheet at its
  // initial value, putting a keyboard away because the font scale changed.
  val currentDensity by rememberUpdatedState(density)
  val sheetState = remember { AnchoredDraggableState(initialValue = SheetAnchor.Hidden) }
  val positionalThreshold: (Float) -> Float = remember { { with(currentDensity) { SHEET_POSITIONAL_THRESHOLD.toPx() } } }
  val sheetFlingBehavior = AnchoredDraggableDefaults.flingBehavior(
    state = sheetState,
    positionalThreshold = positionalThreshold,
    animationSpec = SHEET_MOTION
  )

  // This just makes sure the previously visible state doesn't go away too early while we're mid swap.
  var visibleKey by remember { mutableStateOf<KeyboardSheetKey?>(null) }

  // True from the moment a back gesture commits until the keyboard is actually put away, which the
  // settle animation makes a window wide enough to gesture in again.
  var dismissingByBack by remember { mutableStateOf(false) }

  LaunchedEffect(activeKey) {
    dismissingByBack = false
  }

  // Set while one of ours is coming up in place of the system keyboard. The sheet's rise is not that
  // keyboard's fall, so the space is held flat for the crossing rather than tracking either curve.
  var handingOverFromSystemKeyboard by remember { mutableStateOf(false) }

  val expandable = registry.isExpandable(visibleKey)

  // The sheet is always as tall as it could ever need to be and the part below the fold simply hangs
  // off the bottom of the window.
  var scaffoldHeightPx by remember { mutableIntStateOf(0) }
  val layoutHeightPx = if (scaffoldHeightPx > 0) scaffoldHeightPx else windowHeightPx
  val minimumContentPx = with(density) { keyboardHeight.minimumContentVisible.roundToPx() }
  val windowLimitPx = (layoutHeightPx - WindowInsets.statusBars.getTop(density) - minimumContentPx).coerceAtLeast(heightPx)
  val expandedHeightPx = (heightPx * EXPANDED_HEIGHT_MULTIPLIER).roundToInt().coerceIn(heightPx, windowLimitPx)
  val sheetHeightPx = if (expandable) expandedHeightPx else heightPx
  val sheetHeight = with(density) { sheetHeightPx.toDp() }

  // Where the top of the sheet sits in the scaffold for each height it can rest at.
  val sheetAnchors = remember(layoutHeightPx, heightPx, sheetHeightPx) {
    DraggableAnchors {
      SheetAnchor.Hidden at layoutHeightPx.toFloat()
      SheetAnchor.PartiallyExpanded at (layoutHeightPx - heightPx).toFloat()
      if (sheetHeightPx > heightPx) {
        SheetAnchor.Expanded at (layoutHeightPx - sheetHeightPx).toFloat()
      }
    }
  }

  SideEffect {
    val target = sheetState.targetValue.takeIf { sheetAnchors.hasPositionFor(it) } ?: SheetAnchor.PartiallyExpanded
    sheetState.updateAnchors(sheetAnchors, target)
  }

  /**
   * How much of the sheet the window actually shows. Reads the live sheet offset, so anything that
   * calls it from layout or draw follows a drag frame by frame.
   */
  val visibleSheetHeightPx = {
    val offset = try {
      // Throws until the sheet has been measured for the first time.
      sheetState.requireOffset()
    } catch (ignored: IllegalStateException) {
      null
    }

    if (offset == null) {
      if (visibleKey != null) heightPx else 0
    } else {
      (layoutHeightPx - offset).roundToInt().coerceIn(0, sheetHeightPx)
    }
  }

  /**
   * Where the sheet belongs, from what has been asked for rather than from where it happens to be.
   * Every request folds into this one value: a keyboard shown, swapped or put away, and an expansion
   * asked for or given up.
   */
  val sheetTarget = when {
    activeKey == null -> SheetAnchor.Hidden
    expandable && controller.expansionTarget -> SheetAnchor.Expanded
    else -> SheetAnchor.PartiallyExpanded
  }

  // The one place the sheet is driven from. Keyed on the target, so every change comes through here
  // in order and a new one cancels its own predecessor rather than queueing behind it. A drag can
  // also take the sheet over mid-settle; that is not this effect's cancellation, so the arrival is
  // still seen through to the end.
  LaunchedEffect(sheetTarget, activeKey) {
    val key = activeKey

    if (key == null) {
      if (visibleKey == null) {
        return@LaunchedEffect
      }

      // A gesture may already have carried it off screen; hold that until the hide completes.
      handingOverFromSystemKeyboard = false

      // An expanded sheet comes down to where the system keyboard is expected first, so the content
      // above it eases into place rather than dropping there.
      if (controller.awaitingSystemKeyboard && sheetState.offset < sheetState.anchors.positionOf(SheetAnchor.PartiallyExpanded)) {
        sheetState.animateTo(SheetAnchor.PartiallyExpanded, SHEET_MOTION)
      }

      sheetState.animateTo(SheetAnchor.Hidden, SHEET_HIDE_MOTION)
      backProgress.snapTo(0f)
      visibleKey = null
      currentOnAction(KeyboardSheetAction.KeyboardHidden)
      return@LaunchedEffect
    }

    val arriving = visibleKey != key
    if (arriving) {
      if (visibleKey != null) {
        currentOnAction(KeyboardSheetAction.KeyboardHidden)
      }

      handingOverFromSystemKeyboard = systemKeyboardVisible || systemKeyboardAnimating
      visibleKey = key
      backProgress.snapTo(0f)
    }

    if (sheetTarget == SheetAnchor.Expanded && sheetState.anchors.hasPositionFor(SheetAnchor.Expanded)) {
      sheetState.settleUnlessDragged(SheetAnchor.Expanded, SHEET_MOTION)
    } else {
      sheetState.settleUnlessDragged(SheetAnchor.PartiallyExpanded, SHEET_MOTION)
    }

    // Reached whether the settle ran its course or a drag cut it short. Skipping this on a drag
    // would hold the space flat at keyboard height for as long as the keyboard stayed up, so a sheet
    // dragged up from under a closing system keyboard would grow over the content instead of
    // pushing it up, and the host would never hear that its keyboard was shown.
    if (arriving) {
      handingOverFromSystemKeyboard = false
      currentOnAction(KeyboardSheetAction.KeyboardShown(key))
    }
  }

  // Picks up drags as well as requests, so the controller reports where the sheet is heading. The heights are read
  // through rememberUpdatedState because this effect outlives the composition that launched it, which ran before any
  // keyboard (and so any expandable height) was known.
  val currentSheetHeightPx by rememberUpdatedState(sheetHeightPx)
  val currentHeightPx by rememberUpdatedState(heightPx)
  LaunchedEffect(sheetState) {
    snapshotFlow { (sheetState.targetValue == SheetAnchor.Expanded) to (currentSheetHeightPx - currentHeightPx) }
      .distinctUntilChanged()
      .collect { (expanded, overlapPx) ->
        controller.isExpanded = expanded
        controller.expandedOverlapPx = if (expanded) overlapPx else 0
      }
  }

  // Requests follow a drag only once it lets go. Changing them mid-drag would change sheetTarget, and driving the
  // sheet there would take it out from under the finger. A drag can also carry the sheet away without anyone having
  // asked it to, which would otherwise leave the controller believing a keyboard is still up.
  LaunchedEffect(sheetState) {
    snapshotFlow { sheetState.settledValue }
      .collect { settled ->
        when (settled) {
          SheetAnchor.Expanded -> controller.expansionTarget = true
          SheetAnchor.PartiallyExpanded -> controller.collapse()
          SheetAnchor.Hidden -> if (controller.isShowing) controller.hide()
        }
      }
  }

  // Disabled the moment a gesture commits, so a second one during the settle goes to whoever is
  // behind us rather than starting this dismissal over.
  PredictiveBackHandler(enabled = activeKey != null && !dismissingByBack) { progress ->
    try {
      progress.collect { backEvent -> backProgress.snapTo(BACK_TRACKING_EASING.transform(backEvent.progress)) }
    } catch (cancelled: CancellationException) {
      // PredictiveBackHandler cancels this job, so the unwind must run somewhere that outlives it.
      scope.launch { backProgress.animateTo(0f, BACK_SETTLE_MOTION) }
      throw cancelled
    }

    dismissingByBack = true

    // Outside the gesture's job, which the next gesture cancels before this one has put the keyboard away.
    scope.launch {
      backProgress.animateTo(1f, BACK_SETTLE_MOTION)
      controller.hide()
      currentOnAction(KeyboardSheetAction.DismissedByBack)
    }
  }

  val systemKeyboardTakingOverSpace = activeKey == null && controller.awaitingSystemKeyboard

  val claimedBottomPx = {
    if (activeKey == null && systemKeyboardVisible && imeInsetMissing()) {
      imeTargetBottomPx()
    } else if (systemKeyboardTakingOverSpace) {
      maxOf(heightPx, visibleSheetHeightPx())
    } else if (handingOverFromSystemKeyboard) {
      heightPx
    } else if (activeKey != null || visibleKey != null) {
      // Tracks the sheet rather than its resting height, so content rides along with a drag.
      (visibleSheetHeightPx() * (1f - backProgress.value)).roundToInt().coerceAtLeast(0)
    } else {
      0
    }
  }

  var ancestorConsumedBottomPx by remember { mutableIntStateOf(0) }
  val safeDrawingInsets = WindowInsets.safeDrawingCompat

  val windowInsets = if (adjustContentForInput) {
    safeDrawingInsets
  } else {
    WindowInsets.systemBarsCompat.add(WindowInsets.displayCutout)
  }

  val containerColor = registry.containerColorFor(visibleKey).takeOrElse { MaterialTheme.colorScheme.surfaceContainerLow }
  val sheetShape = if (expandable) {
    MaterialTheme.shapes.extraLarge.copy(bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp))
  } else {
    RectangleShape
  }
  val dragRegion = if (expandable) {
    Modifier.anchoredDraggable(state = sheetState, orientation = Orientation.Vertical, flingBehavior = sheetFlingBehavior)
  } else {
    Modifier
  }

  // Never past keyboard height, and never while entering text, whose results scroll with the system keyboard up.
  val collapseThroughContent = remember(sheetState, controller, sheetFlingBehavior) {
    object : NestedScrollConnection {
      fun collapseRange(): ClosedFloatingPointRange<Float>? {
        val expandedOffset = sheetState.anchors.positionOf(SheetAnchor.Expanded)
        val partialOffset = sheetState.anchors.positionOf(SheetAnchor.PartiallyExpanded)
        return if (expandedOffset.isNaN() || partialOffset.isNaN()) null else expandedOffset..partialOffset
      }

      fun dragWithin(range: ClosedFloatingPointRange<Float>, delta: Float): Float {
        val offset = sheetState.offset
        return sheetState.dispatchRawDelta((offset + delta).coerceIn(range) - offset)
      }

      override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        val range = collapseRange() ?: return Offset.Zero
        if (available.y >= 0f || source != NestedScrollSource.UserInput || sheetState.offset <= range.start) {
          return Offset.Zero
        }

        return Offset(0f, dragWithin(range, available.y))
      }

      override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        val range = collapseRange() ?: return Offset.Zero
        val enteringText = controller.isEnteringText.value
        if (available.y <= 0f || source != NestedScrollSource.UserInput || enteringText || sheetState.offset >= range.endInclusive) {
          return Offset.Zero
        }

        return Offset(0f, dragWithin(range, available.y))
      }

      override suspend fun onPreFling(available: Velocity): Velocity {
        val range = collapseRange() ?: return Velocity.Zero
        if (sheetState.offset <= range.start || sheetState.offset >= range.endInclusive) {
          return Velocity.Zero
        }

        var leftoverVelocity = available.y
        sheetState.anchoredDrag {
          val scrollScope = object : ScrollScope {
            override fun scrollBy(pixels: Float): Float {
              val newOffset = (sheetState.offset + pixels).coerceIn(range)
              val consumed = newOffset - sheetState.offset
              dragTo(newOffset)
              return consumed
            }
          }
          with(sheetFlingBehavior) {
            leftoverVelocity = scrollScope.performFling(available.y)
          }
        }
        return Velocity(0f, available.y - leftoverVelocity)
      }
    }
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .onSizeChanged { scaffoldHeightPx = it.height }
      .then(
        if (isLegacyInsets) {
          Modifier.onGloballyPositioned { windowBottomGapPx = (view.rootView.height - it.boundsInWindow().bottom.roundToInt()).coerceAtLeast(0) }
        } else {
          Modifier
        }
      )
  ) {
    Box(
      modifier = Modifier
        .fillMaxSize()
        .onConsumedWindowInsetsChanged { ancestorConsumedBottomPx = it.getBottom(density) }
        .windowInsetsPadding(windowInsets)
        .layout { measurable, constraints ->
          // Window insets are already out of these constraints; take only the excess claim.
          val windowBottomPx = (safeDrawingInsets.getBottom(this) - ancestorConsumedBottomPx).coerceAtLeast(0)
          val extraPx = if (adjustContentForInput) (claimedBottomPx() - windowBottomPx).coerceAtLeast(0) else 0

          val available = (constraints.maxHeight - extraPx).coerceAtLeast(0)
          val placeable = measurable.measure(constraints.copy(minHeight = available, maxHeight = available))
          layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.place(0, 0)
          }
        }
    ) {
      content()
    }

    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(sheetHeight)
        .offset {
          val offset = sheetState.offset
          IntOffset(0, if (offset.isNaN()) layoutHeightPx else offset.roundToInt())
        }
        .clip(sheetShape)
        // Taken here so a touch on the sheet never falls through to [content] behind it.
        .pointerInput(Unit) {}
        // Off the bottom by whatever is actually on screen, which an expanded sheet outgrows.
        .graphicsLayer { translationY = backProgress.value * visibleSheetHeightPx() }
        .background(containerColor)
    ) {
      val overlay = registry.overlayFor(visibleKey)
      val blurRadius = registry.blurRadiusFor(visibleKey)

      Box(
        modifier = Modifier.layout { measurable, constraints ->
          // Only the part of the sheet the window shows is worth laying content out in, and
          // never less than a keyboard: below that the sheet is on its way out, not resizing. A
          // window shorter than a keyboard caps it, though, since the sheet cannot outgrow it.
          val visible = visibleSheetHeightPx().coerceAtLeast(heightPx).coerceAtMost(constraints.maxHeight)
          val placeable = measurable.measure(constraints.copy(minHeight = visible, maxHeight = visible))
          layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.place(0, 0)
          }
        }
      ) {
        Column(
          modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
              val radiusPx = blurRadius().toPx()
              if (radiusPx > 0f) {
                renderEffect = BlurEffect(radiusPx, radiusPx, TileMode.Clamp)
                clip = true
              } else {
                renderEffect = null
                clip = false
              }
            }
        ) {
          if (expandable) {
            Box(
              contentAlignment = Alignment.Center,
              modifier = Modifier
                .fillMaxWidth()
                .then(dragRegion)
            ) {
              BottomSheets.Handle()
            }
          }

          Box(
            modifier = Modifier
              .weight(1f)
              .fillMaxWidth()
              .then(if (expandable) Modifier.nestedScroll(collapseThroughContent) else Modifier)
          ) {
            CompositionLocalProvider(
              LocalKeyboardSheetController provides controller,
              LocalKeyboardSheetDragRegion provides dragRegion
            ) {
              registry.contentFor(visibleKey)?.invoke()
            }
          }
        }

        if (overlay != null) {
          CompositionLocalProvider(LocalKeyboardSheetController provides controller) {
            overlay()
          }
        }
      }
    }
  }
}

/**
 * Animates to [anchor], returning normally if a drag takes the sheet over part way there.
 *
 * A drag and an animation share the sheet's drag mutex at the same priority, so the drag cancels the
 * animation with a [CancellationException] that would otherwise unwind the caller too, leaving
 * whatever bookkeeping follows the settle undone. Only that interruption is absorbed: if the calling
 * coroutine itself has been cancelled, the exception is rethrown.
 */
private suspend fun AnchoredDraggableState<SheetAnchor>.settleUnlessDragged(anchor: SheetAnchor, motion: AnimationSpec<Float>) {
  try {
    animateTo(anchor, motion)
  } catch (cancelled: CancellationException) {
    currentCoroutineContext().ensureActive()
  }
}

/**
 * Bounds on how tall a keyboard may be. The height it wants comes from
 * [KeyboardSheetController.keyboardHeightPx].
 *
 * Holds a lambda, so callers should [remember] it or the scaffold cannot skip recomposition.
 *
 * @param minimum Floor, used before any keyboard has been measured.
 * @param topMargin Kept clear of the top of the window, capping the height.
 * @param minimumContentVisible How much of the content an expanded keyboard must leave in view,
 *   capping how far it can grow. Only the host can know what this should be, since it covers
 *   whatever chrome the content puts between its edges and the part worth keeping visible.
 * @param overrideForWindow Derives a height from the window instead, for windows unlike the one a
 *   keyboard was measured in.
 */
@Immutable
data class KeyboardSheetHeight(
  val minimum: Dp = 260.dp,
  val topMargin: Dp = 170.dp,
  val minimumContentVisible: Dp = 0.dp,
  val overrideForWindow: ((windowHeightPx: Int) -> Int)? = null
) {
  internal fun resolve(preferredPx: Int, windowHeightPx: Int, minimumPx: Int, topMarginPx: Int): Int {
    if (windowHeightPx <= 0) {
      return maxOf(preferredPx, minimumPx)
    }

    val maximumPx = (windowHeightPx - topMarginPx).coerceAtLeast(minimumPx)

    overrideForWindow?.let { return it(windowHeightPx).coerceAtMost(maximumPx) }

    return preferredPx.coerceIn(minimumPx, maximumPx)
  }
}
