package org.signal.camera

import android.content.Context
import androidx.annotation.FloatRange
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.LifecycleOwner

sealed interface CameraScreenEvents {

  /** Binds a camera to a surface provider. */
  data class BindCamera(
    val lifecycleOwner: LifecycleOwner,
    val cameraProvider: ProcessCameraProvider,
    val surfaceProvider: Preview.SurfaceProvider,
    val context: Context,
    val captureMode: CameraCaptureMode = CameraCaptureMode.ImageAndVideoSimultaneous,
    val enableQrScanning: Boolean = false,
    /** Turn the viewfinder on rotation instead of rebinding the preview. Needs a viewfinder drawn through the view hierarchy. */
    val counterRotatePreview: Boolean = false
  ) : CameraScreenEvents

  /**
   * [rotation] drives capture + Small-screen icon rotation; the card/preview follow [windowRotation] when not small.
   * [viewRotation] is what the viewfinder's view reports, which a counter rotated preview has to be bound for.
   */
  data class SetDeviceRotation(
    val rotation: Int,
    val isSmallScreen: Boolean,
    val windowRotation: Int = rotation,
    val isInMultiWindow: Boolean = false,
    val viewRotation: Int? = null
  ) : CameraScreenEvents

  /** Focuses the camera on a point. */
  data class TapToFocus(
    val viewX: Float,
    val viewY: Float,
    val surfaceX: Float,
    val surfaceY: Float,
    val surfaceWidth: Float,
    val surfaceHeight: Float
  ) : CameraScreenEvents

  /** Zoom that happens when you pinch your fingers. */
  data class PinchZoom(val zoomFactor: Float) : CameraScreenEvents

  /** Zoom straight to a ratio, as picking a level off the zoom bar does. */
  data class SetZoomRatio(val zoomRatio: Float) : CameraScreenEvents

  /** Zoom that happens when you move your finger up and down during recording. Positive values zoom in, negative values zoom out. */
  data class LinearZoom(@param:FloatRange(from = -1.0, to = 1.0) val linearZoom: Float) : CameraScreenEvents

  /** Leaves the running recording going without the capture button being held. */
  data object LockRecording : CameraScreenEvents

  /**
   * Pauses the running recording, or resumes a paused one. One event rather than two because only the recorder knows
   * which of the two applies, and a caller reading that off the screen may be a moment behind.
   */
  data object ToggleRecordingPaused : CameraScreenEvents

  /** Switches between available cameras (i.e. front and rear cameras). */
  data class SwitchCamera(val context: Context) : CameraScreenEvents

  /** Sets the flash to a specific mode. */
  data class SetFlashMode(val flashMode: FlashMode) : CameraScreenEvents

  /** Moves the flash to the next available mode. */
  data object NextFlashMode : CameraScreenEvents

  /** Indicates the capture error has been handled and can be cleared. */
  data object ClearCaptureError : CameraScreenEvents
}
