/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.webrtc.audio

import android.app.Application
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.SoundPool
import assertk.assertThat
import assertk.assertions.isTrue
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule
import org.thoughtcrime.securesms.testutil.SystemOutLogger
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [31])
class FullSignalAudioManagerApi31Test {

  companion object {
    @JvmStatic
    @BeforeClass
    fun setUpClass() {
      Log.initialize(SystemOutLogger())
    }
  }

  @get:Rule
  val appDependencies = MockAppDependenciesRule()

  private lateinit var androidAudioManager: AudioManagerCompat
  private lateinit var eventListener: SignalAudioManager.EventListener

  @Before
  fun setUp() {
    androidAudioManager = AppDependencies.androidCallAudioManager
    eventListener = mockk(relaxed = true)

    val soundPool: SoundPool = mockk(relaxed = true)
    every { androidAudioManager.createSoundPool() } returns soundPool
    every { soundPool.load(any<Context>(), any(), any()) } returns 1
  }

  @Test
  fun `reasserts user selected device when Android reports a different communication device`() {
    val userSelectedDevice = createDevice(10, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Phone speaker")
    val systemChangedDevice = createDevice(11, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, "Phone earpiece")

    var currentCommunicationDevice: AudioDeviceInfo? = systemChangedDevice
    every { androidAudioManager.communicationDevice } answers { currentCommunicationDevice }
    every { androidAudioManager.availableCommunicationDevices } returns listOf(userSelectedDevice, systemChangedDevice)
    every { androidAudioManager.setCommunicationDevice(any()) } answers {
      currentCommunicationDevice = firstArg()
      true
    }

    val manager = FullSignalAudioManagerApi31(AppDependencies.application, eventListener)

    try {
      setState(manager, SignalAudioManager.State.RUNNING)
      setUserSelectedAudioDevice(manager, userSelectedDevice)

      clearMocks(androidAudioManager, answers = false, recordedCalls = true)
      clearMocks(eventListener, answers = false, recordedCalls = true)

      triggerCommunicationDeviceChanged(manager, systemChangedDevice)

      verify(timeout = 2_000) { androidAudioManager.setCommunicationDevice(userSelectedDevice) }
      verify(timeout = 2_000) {
        eventListener.onAudioDeviceChanged(
          SignalAudioManager.AudioDevice.SPEAKER_PHONE,
          setOf(SignalAudioManager.AudioDevice.SPEAKER_PHONE, SignalAudioManager.AudioDevice.EARPIECE)
        )
      }
      verify(exactly = 0) { eventListener.onAudioDeviceChangeFailed() }
    } finally {
      shutdownManager(manager)
    }
  }

  @Test
  fun `Given the recording becomes silenced and then unsilenced, when the recording config changes, then I expect one notification per change`() {
    val manager = FullSignalAudioManagerApi31(AppDependencies.application, eventListener)

    try {
      setState(manager, SignalAudioManager.State.RUNNING)

      triggerRecordingConfigChanged(manager, listOf(createRecordingConfiguration(silenced = true)))
      triggerRecordingConfigChanged(manager, listOf(createRecordingConfiguration(silenced = true)))
      triggerRecordingConfigChanged(manager, listOf(createRecordingConfiguration(silenced = false)))

      verify(exactly = 1) { eventListener.onMicrophoneSilencedChanged(true) }
      verify(exactly = 1) { eventListener.onMicrophoneSilencedChanged(false) }
    } finally {
      shutdownManager(manager)
    }
  }

  @Test
  fun `Given the recording was never silenced, when the recording config changes, then I expect no notification`() {
    val manager = FullSignalAudioManagerApi31(AppDependencies.application, eventListener)

    try {
      setState(manager, SignalAudioManager.State.RUNNING)

      triggerRecordingConfigChanged(manager, listOf(createRecordingConfiguration(silenced = false)))
      triggerRecordingConfigChanged(manager, emptyList())

      verify(exactly = 0) { eventListener.onMicrophoneSilencedChanged(any()) }
    } finally {
      shutdownManager(manager)
    }
  }

  @Test
  fun `does not reassert when Android reports the same user selected communication device`() {
    val selectedDevice = createDevice(20, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Phone speaker")

    every { androidAudioManager.communicationDevice } returns selectedDevice
    every { androidAudioManager.availableCommunicationDevices } returns listOf(selectedDevice)

    val manager = FullSignalAudioManagerApi31(AppDependencies.application, eventListener)

    try {
      setState(manager, SignalAudioManager.State.RUNNING)
      setUserSelectedAudioDevice(manager, selectedDevice)

      clearMocks(androidAudioManager, answers = false, recordedCalls = true)
      clearMocks(eventListener, answers = false, recordedCalls = true)

      triggerCommunicationDeviceChanged(manager, selectedDevice)

      verify(exactly = 0) { androidAudioManager.setCommunicationDevice(any()) }
      verify(exactly = 0) { eventListener.onAudioDeviceChanged(any(), any()) }
      verify(exactly = 0) { eventListener.onAudioDeviceChangeFailed() }
    } finally {
      shutdownManager(manager)
    }
  }

  @Test
  fun `Given the mode was never applied for the accept, when I start, then I expect the mode to be asserted`() {
    val manager = FullSignalAudioManagerApi31(AppDependencies.application, eventListener)

    try {
      setState(manager, SignalAudioManager.State.PREINITIALIZED)
      setPreparedForAccept(manager, true)
      setAppliedMode(manager, AudioManager.MODE_RINGTONE)

      clearMocks(androidAudioManager, answers = false, recordedCalls = true)

      manager.handleCommand(AudioManagerCommand.Start())

      verify(timeout = 2_000) { androidAudioManager.mode = AudioManager.MODE_IN_COMMUNICATION }
    } finally {
      shutdownManager(manager)
    }
  }

  @Test
  fun `Given the mode was applied for the accept, when I start, then I expect no redundant mode change`() {
    val manager = FullSignalAudioManagerApi31(AppDependencies.application, eventListener)

    try {
      setState(manager, SignalAudioManager.State.PREINITIALIZED)
      setPreparedForAccept(manager, true)
      setAppliedMode(manager, AudioManager.MODE_IN_COMMUNICATION)

      clearMocks(androidAudioManager, answers = false, recordedCalls = true)

      manager.handleCommand(AudioManagerCommand.Start())

      // Waits for the last call start() makes, so the mode decision has already been taken.
      verify(timeout = 2_000) { androidAudioManager.ringVolumeWithMinimum() }
      verify(exactly = 0) { androidAudioManager.mode = any() }
    } finally {
      shutdownManager(manager)
    }
  }

  @Test
  fun `Given the mode change is never reported, when the backstop expires, then I expect the accept to proceed`() {
    val earpiece = createDevice(30, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, "Phone earpiece")

    every { androidAudioManager.communicationDevice } returns earpiece
    every { androidAudioManager.availableCommunicationDevices } returns listOf(earpiece)
    every { androidAudioManager.requestCallAudioFocus() } returns true

    val manager = FullSignalAudioManagerApi31(AppDependencies.application, eventListener)

    try {
      setState(manager, SignalAudioManager.State.PREINITIALIZED)
      setAppliedMode(manager, AudioManager.MODE_RINGTONE)

      manager.handleCommand(AudioManagerCommand.PrepareForAccept())

      // The mode change is never reported, so only the backstop can release the accept.
      idleAudioHandler(manager, SignalAudioManager.ACCEPT_GATE_TIMEOUT_MS / 2)
      verify(exactly = 0) { eventListener.onAudioReadyForAccept() }

      idleAudioHandler(manager, SignalAudioManager.ACCEPT_GATE_TIMEOUT_MS)
      verify { eventListener.onAudioReadyForAccept() }
    } finally {
      shutdownManager(manager)
    }
  }

  @Test
  fun `Given a call holds the communication mode, when I stop, then I expect the mode to be released to normal`() {
    every { androidAudioManager.mode } returns AudioManager.MODE_IN_COMMUNICATION

    val manager = FullSignalAudioManagerApi31(AppDependencies.application, eventListener)

    try {
      setState(manager, SignalAudioManager.State.RUNNING)
      setAppliedMode(manager, AudioManager.MODE_IN_COMMUNICATION)

      clearMocks(androidAudioManager, answers = false, recordedCalls = true)

      manager.handleCommand(AudioManagerCommand.Stop(false))

      verify(timeout = 2_000) { androidAudioManager.abandonCallAudioFocus() }
      verify(exactly = 1) { androidAudioManager.mode = AudioManager.MODE_NORMAL }
      verify(exactly = 0) { androidAudioManager.mode = AudioManager.MODE_IN_COMMUNICATION }
    } finally {
      shutdownManager(manager)
    }
  }

  @Test
  fun `Given the manager was never initialized, when I stop, then I expect the mode to be released to normal`() {
    val manager = FullSignalAudioManagerApi31(AppDependencies.application, eventListener)

    try {
      clearMocks(androidAudioManager, answers = false, recordedCalls = true)

      manager.handleCommand(AudioManagerCommand.Stop(false))

      verify(timeout = 2_000) { androidAudioManager.abandonCallAudioFocus() }
      verify(exactly = 1) { androidAudioManager.mode = AudioManager.MODE_NORMAL }
    } finally {
      shutdownManager(manager)
    }
  }

  private fun idleAudioHandler(manager: FullSignalAudioManagerApi31, millis: Long) {
    val handlerField = SignalAudioManager::class.java.getDeclaredField("handler")
    handlerField.isAccessible = true
    val handler = handlerField.get(manager) as SignalAudioHandler

    shadowOf(handler.looper).idleFor(Duration.ofMillis(millis))
  }

  private fun createDevice(id: Int, type: Int, productName: String): AudioDeviceInfo {
    return mockk {
      every { this@mockk.id } returns id
      every { this@mockk.type } returns type
      every { this@mockk.productName } returns productName
    }
  }

  private fun triggerCommunicationDeviceChanged(manager: FullSignalAudioManagerApi31, device: AudioDeviceInfo) {
    val listenerField = FullSignalAudioManagerApi31::class.java.getDeclaredField("communicationDeviceChangedListener")
    listenerField.isAccessible = true
    val listener = listenerField.get(manager) as AudioManager.OnCommunicationDeviceChangedListener

    val handlerField = SignalAudioManager::class.java.getDeclaredField("handler")
    handlerField.isAccessible = true
    val handler = handlerField.get(manager) as SignalAudioHandler

    val latch = CountDownLatch(1)
    val posted = handler.post {
      listener.onCommunicationDeviceChanged(device)
      latch.countDown()
    }

    assertThat(posted).isTrue()
    assertThat(latch.await(2, TimeUnit.SECONDS)).isTrue()
  }

  private fun createRecordingConfiguration(silenced: Boolean): AudioRecordingConfiguration {
    return mockk(relaxed = true) {
      every { isClientSilenced } returns silenced
      every { audioDevice } returns null
      every { audioSource } returns MediaRecorder.AudioSource.VOICE_COMMUNICATION
    }
  }

  private fun triggerRecordingConfigChanged(manager: FullSignalAudioManagerApi31, configs: List<AudioRecordingConfiguration>) {
    val callbackField = FullSignalAudioManagerApi31::class.java.getDeclaredField("audioRecordingCallback")
    callbackField.isAccessible = true
    val callback = callbackField.get(manager) as AudioManager.AudioRecordingCallback

    callback.onRecordingConfigChanged(configs)
  }

  private fun setState(manager: FullSignalAudioManagerApi31, state: SignalAudioManager.State) {
    val stateField = SignalAudioManager::class.java.getDeclaredField("state")
    stateField.isAccessible = true
    stateField.set(manager, state)
  }

  private fun setPreparedForAccept(manager: FullSignalAudioManagerApi31, prepared: Boolean) {
    val field = SignalAudioManager::class.java.getDeclaredField("preparedForAccept")
    field.isAccessible = true
    field.set(manager, prepared)
  }

  private fun setAppliedMode(manager: FullSignalAudioManagerApi31, mode: Int) {
    val field = SignalAudioManager::class.java.getDeclaredField("appliedMode")
    field.isAccessible = true
    field.set(manager, mode)
  }

  private fun setUserSelectedAudioDevice(manager: FullSignalAudioManagerApi31, device: AudioDeviceInfo?) {
    val userSelectedField = FullSignalAudioManagerApi31::class.java.getDeclaredField("userSelectedAudioDevice")
    userSelectedField.isAccessible = true
    userSelectedField.set(manager, device)
  }

  private fun shutdownManager(manager: FullSignalAudioManagerApi31) {
    setState(manager, SignalAudioManager.State.UNINITIALIZED)
    setUserSelectedAudioDevice(manager, null)
    manager.shutdown()

    val threadField = SignalAudioManager::class.java.getDeclaredField("commandAndControlThread")
    threadField.isAccessible = true

    val start = System.nanoTime()
    while (threadField.get(manager) != null && TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) <= 2_000) {
      Thread.sleep(10)
    }
  }
}
