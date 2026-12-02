/*
 * Copyright 2023 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.util

import android.annotation.SuppressLint
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.annotation.RequiresApi
import androidx.core.app.ServiceCompat
import org.signal.core.util.logging.Log
import java.util.concurrent.locks.ReentrantLock
import javax.annotation.CheckReturnValue
import kotlin.concurrent.withLock

/**
 * A simple parent class meant to encourage the safe usage of foreground services.
 * Specifically, it ensures that both starting and "stopping" are done through
 * service starts and that we _always_ post a foreground notification.
 */
abstract class SafeForegroundService : Service() {

  companion object {
    private val TAG = Log.tag(SafeForegroundService::class.java)

    private const val ACTION_START = "start"
    private const val ACTION_UPDATE = "update"
    private const val ACTION_STOP = "stop"
    private const val ACTION_TIMEOUT = "timeout"

    private var states: MutableMap<Class<out SafeForegroundService>, State> = mutableMapOf()
    private val restartExtras: MutableMap<Class<out SafeForegroundService>, Bundle> = mutableMapOf()
    private val restartWaitUntilCapable: MutableMap<Class<out SafeForegroundService>, Boolean> = mutableMapOf()
    private val foregrounded: MutableSet<Class<out SafeForegroundService>> = mutableSetOf()
    private val stateLock = ReentrantLock()

    /**
     * Safely starts the target foreground service.
     * @param waitUntilCapable If false, gives up immediately when the system won't let us start instead of blocking until it might.
     * @return False if we tried to start the service but failed, otherwise true.
     */
    @CheckReturnValue
    fun start(context: Context, serviceClass: Class<out SafeForegroundService>, extras: Bundle = Bundle.EMPTY, waitUntilCapable: Boolean = true): Boolean {
      stateLock.withLock {
        val state = currentState(serviceClass)

        Log.d(TAG, "[start] Current state: $state")

        return when (state) {
          State.STARTING,
          State.NEEDS_RESTART -> {
            Log.d(TAG, "[start] No need to start the service again. Current state: $state")
            true
          }
          State.STOPPED -> {
            Log.d(TAG, "[start] Starting service.")
            states[serviceClass] = State.STARTING
            try {
              startService(
                context = context,
                intent = Intent(context, serviceClass).apply {
                  action = ACTION_START
                  putExtras(extras)
                },
                waitUntilCapable = waitUntilCapable
              )
              true
            } catch (e: UnableToStartException) {
              Log.w(TAG, "[start] Failed to start the service!")
              states[serviceClass] = State.STOPPED
              false
            }
          }
          State.STOPPING -> {
            Log.d(TAG, "[start] Attempted to start while the service is stopping. Enqueueing a restart.")
            states[serviceClass] = State.NEEDS_RESTART
            restartExtras[serviceClass] = Bundle(extras)
            restartWaitUntilCapable[serviceClass] = waitUntilCapable
            true
          }
        }
      }
    }

    /**
     * Safely stops the service by starting it with an action to stop itself.
     * This is done to prevent scenarios where you stop the service while
     * a start is pending, preventing the posting of a foreground notification.
     *
     * @param fromTimeout - Whether we are stopping due to system timeout (limit is 6hr in 24hr)
     * @return true if service was running previously
     */
    fun stop(context: Context, serviceClass: Class<out SafeForegroundService>, fromTimeout: Boolean = false): Boolean {
      stateLock.withLock {
        val state = currentState(serviceClass)

        Log.d(TAG, "[stop] Current state: $state")

        return when (state) {
          State.STARTING -> {
            Log.d(TAG, "[stop] Stopping service.")
            states[serviceClass] = State.STOPPING
            val stopAction = if (fromTimeout) ACTION_TIMEOUT else ACTION_STOP
            try {
              ForegroundServiceUtil.startWhenCapable(
                context = context,
                intent = Intent(context, serviceClass).apply { action = stopAction }
              )
            } catch (e: UnableToStartException) {
              states[serviceClass] = State.STOPPED
              if (serviceClass in foregrounded) {
                val stopped = context.stopService(Intent(context, serviceClass))
                Log.w(TAG, "Failed to start service class $serviceClass to stop it, stopped directly: $stopped", e)
              } else {
                Log.w(TAG, "Failed to start service class $serviceClass", e)
              }
            }
            true
          }

          State.STOPPED,
          State.STOPPING -> {
            Log.d(TAG, "[stop] No need to stop the service. Current state: $state")
            false
          }

          State.NEEDS_RESTART -> {
            Log.i(TAG, "[stop] Clearing pending restart.")
            states[serviceClass] = State.STOPPING
            restartExtras.remove(serviceClass)
            restartWaitUntilCapable.remove(serviceClass)
            false
          }
        }
      }
    }

    /**
     * Safely updates the target foreground service if it is already starting.
     *
     * @return True if we updated a started service, otherwise false.
     */
    @CheckReturnValue
    fun update(context: Context, serviceClass: Class<out SafeForegroundService>, extras: Bundle = Bundle.EMPTY, waitUntilCapable: Boolean = true): Boolean {
      stateLock.withLock {
        val state = currentState(serviceClass)

        Log.d(TAG, "[update] Current state: $state")

        return when (state) {
          State.STARTING -> {
            Log.d(TAG, "[update] Updating service.")
            try {
              startService(
                context = context,
                intent = Intent(context, serviceClass).apply {
                  action = ACTION_UPDATE
                  putExtras(extras)
                },
                waitUntilCapable = waitUntilCapable
              )
              true
            } catch (e: UnableToStartException) {
              Log.w(TAG, "Failed to update service class $serviceClass", e)
              false
            }
          }

          else -> {
            Log.d(TAG, "[update] Service cannot be updated. Current state: $state")
            false
          }
        }
      }
    }

    fun isStopping(intent: Intent): Boolean {
      return intent.action == ACTION_STOP
    }

    @Throws(UnableToStartException::class)
    private fun startService(context: Context, intent: Intent, waitUntilCapable: Boolean) {
      if (waitUntilCapable) {
        ForegroundServiceUtil.startWhenCapable(context, intent)
      } else {
        ForegroundServiceUtil.start(context, intent)
      }
    }

    private fun currentState(clazz: Class<out SafeForegroundService>): State {
      return states.getOrPut(clazz) { State.STOPPED }
    }
  }

  override fun onCreate() {
    Log.d(tag, "[onCreate]")
    super.onCreate()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    checkNotNull(intent) { "Must have an intent!" }

    Log.d(tag, "[onStartCommand] action: ${intent.action}")

    if (intent.action == ACTION_TIMEOUT) {
      Log.i(TAG, "Time limit for foreground services has been met. Skipping starting a foreground.")
    } else if (!postForegroundNotification(intent)) {
      Log.w(tag, "[onStartCommand] Unable to enter the foreground. Stopping service. action: ${intent.action}")
      stateLock.withLock { states[javaClass] = State.STOPPED }
      stopSelf()
      return START_NOT_STICKY
    }

    if (intent.action != ACTION_TIMEOUT) {
      stateLock.withLock { foregrounded += javaClass }
    }

    when (val action = intent.action) {
      ACTION_START -> {
        onServiceStartCommandReceived(intent)
      }
      ACTION_TIMEOUT,
      ACTION_STOP -> {
        onServiceStopCommandReceived(intent)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
      }
      ACTION_UPDATE -> {
        onServiceUpdateCommandReceived(intent)
      }
      else -> Log.w(tag, "Unknown action: $action")
    }

    return START_NOT_STICKY
  }

  /**
   * Moves the service into the foreground. Returns false if the system prevented us from doing so, in which case the caller should abandon the start and stop
   * the service.
   */
  @SuppressLint("WrongConstant")
  private fun postForegroundNotification(intent: Intent): Boolean {
    val type = if (Build.VERSION.SDK_INT >= 30) serviceType(intent) else 0
    val notificationId = notificationId(intent)
    return try {
      if (Build.VERSION.SDK_INT >= 30 && type != 0) {
        startForeground(notificationId, getForegroundNotification(intent), type)
      } else {
        startForeground(notificationId, getForegroundNotification(intent))
      }
      true
    } catch (e: Exception) {
      if (Build.VERSION.SDK_INT >= 31 && e is ForegroundServiceStartNotAllowedException) {
        Log.w(tag, "[postForegroundNotification] Not allowed to start foreground service.", e)
        false
      } else if (Build.VERSION.SDK_INT >= 30 && e is SecurityException) {
        val fallbackType = fallbackServiceType(intent) ?: throw e
        if (fallbackType == type) {
          Log.w(tag, "[postForegroundNotification] Service type $type denied and fallback is the same type, giving up. action: ${intent.action}", e)
          false
        } else {
          Log.w(tag, "[postForegroundNotification] Service type $type denied, retrying with fallback type $fallbackType. action: ${intent.action}", e)
          try {
            startForeground(notificationId, getForegroundNotification(intent), fallbackType)
            true
          } catch (retryError: Exception) {
            Log.w(tag, "[postForegroundNotification] Fallback type $fallbackType also denied. action: ${intent.action}", retryError)
            false
          }
        }
      } else {
        throw e
      }
    }
  }

  override fun onDestroy() {
    super.onDestroy()

    stateLock.withLock {
      foregrounded -= javaClass
      val state = currentState(javaClass)

      Log.d(tag, "[onDestroy] Current state: $state")
      when (state) {
        State.STOPPED,
        State.STARTING,
        State.STOPPING -> {
          states[javaClass] = State.STOPPED
        }

        State.NEEDS_RESTART -> {
          Log.i(TAG, "[onDestroy] Restarting service!")
          states[javaClass] = State.STOPPED
          val extras = restartExtras.remove(javaClass) ?: Bundle.EMPTY
          val waitUntilCapable = restartWaitUntilCapable.remove(javaClass) ?: true
          if (!start(this, javaClass, extras, waitUntilCapable)) {
            Log.w(TAG, "[onDestroy] Failed to restart service.")
          }
        }
      }
    }
  }

  override fun onBind(intent: Intent?): IBinder? = null

  /** Log tag for improved logging */
  abstract val tag: String

  /** Notification ID to use when posting the foreground notification. Changing the id between commands makes the system cancel the previous foreground notification. */
  abstract fun notificationId(intent: Intent): Int

  /** Special service type to use when calling start service if needed */
  @RequiresApi(30)
  open fun serviceType(intent: Intent): Int = 0

  /** Service type to retry with if the system rejects [serviceType] with a [SecurityException], or null to rethrow. */
  @RequiresApi(30)
  open fun fallbackServiceType(intent: Intent): Int? = null

  /** Notification to post as our foreground notification. */
  abstract fun getForegroundNotification(intent: Intent): Notification

  /** Event listener for when the service is started via an intent. */
  open fun onServiceStartCommandReceived(intent: Intent) = Unit

  /** Event listener for when the service is stopped via an intent. */
  open fun onServiceStopCommandReceived(intent: Intent) = Unit

  /** Event listener for when the service is updated via an intent. */
  open fun onServiceUpdateCommandReceived(intent: Intent) = Unit

  private enum class State {
    /** The service is not running. */
    STOPPED,

    /** We told the service to start (via an intent). It may or may not be actually running yet. */
    STARTING,

    /** We told the service to stop (via an intent), but it's still technically running. */
    STOPPING,

    /** We requested that the service be started while it was in the process of stopping. */
    NEEDS_RESTART
  }
}
