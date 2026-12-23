/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.camera

import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.OrientationEventListener
import android.view.Surface
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import org.signal.core.ui.WindowBreakpoint
import org.signal.core.ui.rememberWindowBreakpoint
import kotlin.math.abs

/** How long a new rotation must hold before we commit it, so a sweep past a diagonal doesn't flicker. */
private const val SETTLE_MS = 200L

/** True for the [Surface] rotations that correspond to a landscape device posture. */
fun isLandscapeRotation(rotation: Int): Boolean {
  return rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
}

/** Rotation the card/preview are laid out for: small screens stay portrait, larger ones follow the window. */
internal fun layoutRotation(windowRotation: Int, isSmallScreen: Boolean): Int {
  return if (isSmallScreen) Surface.ROTATION_0 else windowRotation
}

/** Rotation the screen is really drawn at: a multi-window window is drawn at [windowRotation] however small it is. */
internal fun previewRotation(windowRotation: Int, isSmallScreen: Boolean, isInMultiWindow: Boolean): Int {
  return if (isInMultiWindow) windowRotation else layoutRotation(windowRotation, isSmallScreen)
}

internal fun screenRotationDegrees(windowRotation: Int, isSmallScreen: Boolean, isInMultiWindow: Boolean): Int {
  return if (isSmallScreen && isInMultiWindow) (-windowRotation * 90).mod(360) else 0
}

/**
 * Clockwise degrees that undo what an embedded viewfinder gets wrong: it corrects for [viewRotation] as though the
 * buffers were still the camera's own, laid out for [boundRotation]. Ones CameraX has already rotated for the bound
 * rotation need none of that correction.
 */
internal fun viewfinderTurnDegrees(viewRotation: Int, boundRotation: Int, hasCameraTransform: Boolean): Int {
  val expectedRotation = if (hasCameraTransform) boundRotation else Surface.ROTATION_0
  return ((viewRotation - expectedRotation) * 90).mod(360)
}

/**
 * [device] is the committed physical rotation; [window] only changes in the frame the window itself reorients.
 * [isInMultiWindow] windows turn with the display whatever orientation the activity asks for.
 */
data class CameraRotation(val device: Int, val window: Int, val isInMultiWindow: Boolean = false)

/**
 * Physical device rotation via [OrientationEventListener] — used because a foldable inner display's window rotation
 * can't be relied on. First reading commits immediately; later ones debounce past [SETTLE_MS].
 */
@Composable
fun rememberCameraRotation(): CameraRotation {
  // window, so answering ROTATION_0 for a landscape spec renders a portrait camera in a landscape window.
  if (LocalInspectionMode.current) {
    val isLandscapeSpec = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val rotation = if (isLandscapeSpec) Surface.ROTATION_90 else Surface.ROTATION_0
    return CameraRotation(device = rotation, window = rotation)
  }

  val context = LocalContext.current
  var rawRotation by remember { mutableStateOf<Int?>(null) }
  var committedRotation by remember { mutableStateOf(Surface.ROTATION_0) }
  var hasCommitted by remember { mutableStateOf(false) }
  val rawDegrees = remember { mutableIntStateOf(OrientationEventListener.ORIENTATION_UNKNOWN) }

  DisposableEffect(context) {
    val listener = object : OrientationEventListener(context) {
      override fun onOrientationChanged(orientation: Int) {
        rawDegrees.intValue = orientation
        if (orientation == ORIENTATION_UNKNOWN) return
        rawRotation = when (orientation) {
          in 330..360, in 0..30 -> Surface.ROTATION_0
          in 60..120 -> Surface.ROTATION_270
          in 150..210 -> Surface.ROTATION_180
          in 240..300 -> Surface.ROTATION_90
          else -> return
        }
      }
    }
    listener.enable()
    onDispose { listener.disable() }
  }

  LaunchedEffect(rawRotation) {
    val raw = rawRotation ?: return@LaunchedEffect
    if (hasCommitted) {
      delay(SETTLE_MS)
    }
    committedRotation = raw
    hasCommitted = true
  }

  val view = LocalView.current
  val configuration = LocalConfiguration.current
  val isNaturallyLandscape = remember(view, configuration) {
    view.display?.mode?.let { it.physicalWidth > it.physicalHeight } ?: false
  }

  val multiWindowDisplayRotation = rememberMultiWindowDisplayRotation()

  var windowRotation by remember { mutableStateOf(Surface.ROTATION_0) }
  val resolvedWindowRotation = resolveWindowRotation(
    committedRotation = committedRotation,
    heldRotation = windowRotation,
    rawDegrees = Snapshot.withoutReadObservation { rawDegrees.intValue },
    isWindowLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE,
    isNaturallyLandscape = isNaturallyLandscape,
    multiWindowDisplayRotation = multiWindowDisplayRotation
  )
  if (windowRotation != resolvedWindowRotation) {
    windowRotation = resolvedWindowRotation
  }

  return CameraRotation(device = committedRotation, window = resolvedWindowRotation, isInMultiWindow = multiWindowDisplayRotation != null)
}

/**
 * The display's rotation while this window is in multi-window, and null otherwise.
 *
 * It is read from the application rather than the window, which can go on reporting the rotation it was created at,
 * and listened for, because the window is not always told that anything changed.
 */
@Composable
private fun rememberMultiWindowDisplayRotation(): Int? {
  val activity = LocalActivity.current
  val view = LocalView.current
  val context = LocalContext.current
  val configuration = LocalConfiguration.current
  val displayChanges = rememberDisplayChanges()

  return remember(activity, view, configuration, displayChanges) {
    if (Build.VERSION.SDK_INT >= 24 && activity?.isInMultiWindowMode == true) {
      val displayId = view.display?.displayId ?: Display.DEFAULT_DISPLAY
      ContextCompat.getSystemService(context.applicationContext, DisplayManager::class.java)?.getDisplay(displayId)?.rotation
    } else {
      null
    }
  }
}

/** Counts display changes, so that a read of the display's rotation can be repeated when the window is not told of one. */
@Composable
internal fun rememberDisplayChanges(): Int {
  val context = LocalContext.current
  var displayChanges by remember { mutableIntStateOf(0) }

  DisposableEffect(context) {
    val displayManager = ContextCompat.getSystemService(context, DisplayManager::class.java)
    val listener = object : DisplayManager.DisplayListener {
      override fun onDisplayAdded(displayId: Int) = Unit
      override fun onDisplayRemoved(displayId: Int) = Unit
      override fun onDisplayChanged(displayId: Int) {
        displayChanges++
      }
    }

    displayManager?.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
    onDispose { displayManager?.unregisterDisplayListener(listener) }
  }

  return displayChanges
}

/**
 * Clockwise degrees to turn a whole screen by so that it keeps the display's natural orientation
 * in a small multi-window window, which turns with the display where a small full screen one is held in portrait.
 */
@Composable
fun rememberScreenRotationDegrees(): Int {
  if (LocalInspectionMode.current) {
    return 0
  }

  val isSmallScreen = rememberWindowBreakpoint() is WindowBreakpoint.Small
  val multiWindowDisplayRotation = rememberMultiWindowDisplayRotation()

  return screenRotationDegrees(
    windowRotation = multiWindowDisplayRotation ?: Surface.ROTATION_0,
    isSmallScreen = isSmallScreen,
    isInMultiWindow = multiWindowDisplayRotation != null
  )
}

/**
 * Follows [committedRotation] while it agrees with the window's orientation. Otherwise keeps [heldRotation] if that
 * still agrees (the reading settled first, or the window is locked), else takes the quarter turn nearest
 * [rawDegrees] (the window turned first). A multi-window window's shape says nothing about the display's rotation, but
 * there the display reports it reliably as [multiWindowDisplayRotation].
 */
internal fun resolveWindowRotation(
  committedRotation: Int,
  heldRotation: Int,
  rawDegrees: Int,
  isWindowLandscape: Boolean,
  isNaturallyLandscape: Boolean,
  multiWindowDisplayRotation: Int? = null
): Int {
  fun fitsWindow(rotation: Int): Boolean = (isLandscapeRotation(rotation) != isNaturallyLandscape) == isWindowLandscape

  return when {
    multiWindowDisplayRotation != null -> multiWindowDisplayRotation
    fitsWindow(committedRotation) -> committedRotation
    fitsWindow(heldRotation) -> heldRotation
    else -> QUARTER_TURNS.filter { fitsWindow(it.rotation) }.nearestTo(rawDegrees) ?: committedRotation
  }
}

private class QuarterTurn(val degrees: Int, val rotation: Int)

/** [OrientationEventListener] counts degrees the opposite way round to [Surface] rotations. */
private val QUARTER_TURNS = listOf(
  QuarterTurn(degrees = 0, rotation = Surface.ROTATION_0),
  QuarterTurn(degrees = 90, rotation = Surface.ROTATION_270),
  QuarterTurn(degrees = 180, rotation = Surface.ROTATION_180),
  QuarterTurn(degrees = 270, rotation = Surface.ROTATION_90)
)

private fun List<QuarterTurn>.nearestTo(degrees: Int): Int? {
  if (degrees == OrientationEventListener.ORIENTATION_UNKNOWN) {
    return null
  }

  return minByOrNull { turn ->
    val distance = abs(turn.degrees - degrees) % 360
    minOf(distance, 360 - distance)
  }?.rotation
}

/**
 * Rotation of the display this window is drawn on, re-read on every configuration change.
 *
 * Windows that rotate with the device (e.g. the QR scanners) must build their preview for this rotation rather
 * than the physical one from [rememberCameraRotation]: the two only differ while a window is locked to portrait,
 * and a preview built for the wrong rotation is laid out for the wrong orientation and stretched by the viewfinder.
 */
@Composable
fun rememberWindowRotation(): Int {
  val view = LocalView.current
  val context = LocalContext.current
  val configuration = LocalConfiguration.current

  return remember(configuration) {
    (view.display ?: ContextCompat.getDisplayOrDefault(context)).rotation
  }
}
