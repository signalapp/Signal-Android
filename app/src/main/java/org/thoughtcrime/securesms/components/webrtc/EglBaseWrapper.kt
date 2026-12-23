package org.thoughtcrime.securesms.components.webrtc

import android.opengl.EGL14
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.components.webrtc.EglBaseWrapper.Companion.acquireEglBase
import org.thoughtcrime.securesms.components.webrtc.EglBaseWrapper.Companion.pinRootEglBase
import org.thoughtcrime.securesms.components.webrtc.EglBaseWrapper.Companion.releaseEglBase
import org.webrtc.EglBase
import org.webrtc.EglBase10
import org.webrtc.EglBase14
import java.util.concurrent.locks.Lock
import java.util.concurrent.locks.ReentrantLock
import java.util.function.Consumer
import javax.microedition.khronos.egl.EGL10
import kotlin.concurrent.withLock

private val TAG = Log.tag(EglBaseWrapper::class.java)

/**
 * Wrapper which allows caller to perform synchronized actions on an EglBase object.
 * Must use [acquireEglBase] to get a valid instance to an [EglBaseWrapper] for use in calling.
 * The instance returned may be shared across calls. Call [releaseEglBase] when it is no longer
 * required. When the wrapper has no others are using it, it will be properly released (a la reference counting).
 *
 * Once [pinRootEglBase] has been called, [acquireEglBase] hands out that pinned root instead, and the
 * release calls only drop holders. The root itself is never released.
*/
class EglBaseWrapper private constructor(val eglBase: EglBase?, private val pinned: Boolean) {

  private val lock: Lock = ReentrantLock()

  @Volatile
  private var isReleased: Boolean = false

  constructor() : this(null, false)

  fun require(): EglBase = requireNotNull(eglBase)

  fun performWithValidEglBase(consumer: Consumer<EglBase>) {
    if (isReleased) {
      Log.d(TAG, "Tried to use a released EglBase", Exception())
      return
    }

    if (eglBase == null) {
      return
    }

    lock.withLock {
      if (isReleased) {
        Log.d(TAG, "Tried to use a released EglBase", Exception())
        return
      }

      val hasSharedContext = when (val context: EglBase.Context = eglBase.eglBaseContext) {
        is EglBase14.Context -> context.rawContext != EGL14.EGL_NO_CONTEXT
        is EglBase10.Context -> context.rawContext != EGL10.EGL_NO_CONTEXT
        else -> throw IllegalStateException("Unknown context")
      }

      if (hasSharedContext) {
        consumer.accept(eglBase)
      }
    }
  }

  private fun releaseEglBase() {
    if (pinned || isReleased || eglBase == null) {
      return
    }

    lock.withLock {
      if (isReleased) {
        return
      }

      isReleased = true
      eglBase.release()
    }
  }

  companion object {
    const val OUTGOING_PLACEHOLDER: String = "OUTGOING_PLACEHOLDER"

    private var rootEglBaseWrapper: EglBaseWrapper? = null
    private var eglBaseWrapper: EglBaseWrapper? = null
    private val holders: MutableSet<Any> = mutableSetOf()

    /**
     * Creates (once) the process-lifetime root [EglBaseWrapper]. It is never released, and
     * [acquireEglBase] hands it out so every user shares its EGL context.
     */
    @JvmStatic
    @Synchronized
    fun pinRootEglBase(): EglBaseWrapper {
      val root: EglBaseWrapper = rootEglBaseWrapper ?: EglBaseWrapper(EglBase.create(), true)
      rootEglBaseWrapper = root
      Log.d(TAG, "Pinned root EGL $root")
      return root
    }

    @JvmStatic
    @Synchronized
    fun acquireEglBase(holder: Any): EglBaseWrapper {
      val eglBase: EglBaseWrapper = eglBaseWrapper ?: rootEglBaseWrapper ?: EglBaseWrapper(EglBase.create(), false)
      eglBaseWrapper = eglBase
      holders += holder
      Log.d(TAG, "Acquire EGL $eglBaseWrapper with holder: $holder")
      return eglBase
    }

    @JvmStatic
    @Synchronized
    fun releaseEglBase(holder: Any) {
      Log.d(TAG, "Release EGL with holder: $holder")
      holders.remove(holder)
      if (holders.isEmpty()) {
        Log.d(TAG, "Holders empty, release EGL Base")
        eglBaseWrapper?.releaseEglBase()
        eglBaseWrapper = null
      }
    }

    @JvmStatic
    @Synchronized
    fun replaceHolder(currentHolder: Any, newHolder: Any) {
      if (currentHolder == newHolder) {
        return
      }
      Log.d(TAG, "Replace holder $currentHolder with $newHolder")
      holders += newHolder
      holders.remove(currentHolder)
    }

    @JvmStatic
    @Synchronized
    fun forceRelease() {
      eglBaseWrapper?.releaseEglBase()
      eglBaseWrapper = null
      holders.clear()
    }
  }
}
