package org.thoughtcrime.benchmark

import android.annotation.SuppressLint
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.TraceSectionMetric.Mode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Macrobenchmark benchmarks for app startup performance.
 */
@RunWith(AndroidJUnit4::class)
@RequiresApi(31)
@SuppressLint("LogNotSignal")
class StartupBenchmarks {
  companion object {
    private const val CONVERSATION_LIST_LOAD_SECTION = "ConversationListDataSource#load"
    private const val CHAT_LIST_TIMEOUT_MS = 60_000L
    private const val EVICTION_ATTEMPTS = 20
    private const val EVICTION_POLL_MS = 500L
    private const val TAG = "StartupBenchmarks"
    private const val PROCESS_START_TIMEOUT_MS = 30_000L
    private const val PROCESS_POLL_MS = 250L
    private const val BACKGROUND_SETTLE_MS = 15_000L
  }

  @get:Rule
  val benchmarkRule = MacrobenchmarkRule()

  @Test
  fun coldStartNone() {
    measureStartup(3, CompilationMode.None(), StartupMode.COLD)
  }

  @Test
  fun coldStartBaselineProfile() {
    measureStartup(3, CompilationMode.Partial(BaselineProfileMode.Require), StartupMode.COLD)
  }

  @Test
  fun warmStartNone() {
    measureStartup(10, CompilationMode.None(), StartupMode.WARM)
  }

  @Test
  fun warmStartBaselineProfile() {
    measureStartup(10, CompilationMode.Partial(BaselineProfileMode.Require), StartupMode.WARM)
  }

  @Test
  fun hotStartNone() {
    measureStartup(10, CompilationMode.None(), StartupMode.HOT)
  }

  @Test
  fun hotStartBaselineProfile() {
    measureStartup(10, CompilationMode.Partial(BaselineProfileMode.Require), StartupMode.HOT)
  }

  @Test
  fun processRestartNone() {
    measureProcessRestart(10, CompilationMode.None())
  }

  @Test
  fun processRestartBaselineProfile() {
    measureProcessRestart(10, CompilationMode.Partial(BaselineProfileMode.Require))
  }

  @Test
  fun backgroundProcessStartBaselineProfile() {
    measureBackgroundProcessStart(10, CompilationMode.Partial(BaselineProfileMode.Require), memoryPressure = false)
  }

  @Test
  fun backgroundProcessStartUnderPressureBaselineProfile() {
    measureBackgroundProcessStart(10, CompilationMode.Partial(BaselineProfileMode.Require), memoryPressure = true)
  }

  /**
   * Measures the first launch into a process that is already running but has never shown UI, which is what a push or
   * a job leaves behind. With [memoryPressure] the idle process is also trimmed and has its file pages dropped, so the
   * launch has to read its code and resources back in the way it would on a device that is short on RAM.
   */
  @OptIn(ExperimentalMetricApi::class)
  private fun measureBackgroundProcessStart(iterations: Int, compilationMode: CompilationMode, memoryPressure: Boolean) {
    var setup = false
    var backgroundPid = ""
    benchmarkRule.measureRepeated(
      packageName = "org.thoughtcrime.securesms.benchmark",
      metrics = listOf(StartupTimingMetric(), TraceSectionMetric(CONVERSATION_LIST_LOAD_SECTION, Mode.Sum)) + startupPhaseMetrics,
      iterations = iterations,
      startupMode = null,
      compilationMode = compilationMode,
      setupBlock = {
        if (!setup) {
          BenchmarkSetup.setup("cold-start", device)
          killProcess()
          wakeProcessInBackground()
          SystemClock.sleep(BACKGROUND_SETTLE_MS)
          checkLaunchIsWarm()
          setup = true
        }

        killProcess()
        backgroundPid = wakeProcessInBackground()
        SystemClock.sleep(BACKGROUND_SETTLE_MS)

        if (memoryPressure) {
          applyMemoryPressure()
        }

        check(currentPid() == backgroundPid) { "The background process did not survive until the launch." }
      }
    ) {
      startActivityAndWait()
      waitForChatList()
      check(currentPid() == backgroundPid) { "The launch did not reuse the background process." }
    }
  }

  private fun MacrobenchmarkScope.currentPid(): String {
    return device.executeShellCommand("pidof $packageName").trim()
  }

  private fun MacrobenchmarkScope.wakeProcessInBackground(): String {
    BenchmarkSetup.wakeProcess(device)

    val deadline = SystemClock.uptimeMillis() + PROCESS_START_TIMEOUT_MS
    while (SystemClock.uptimeMillis() < deadline) {
      val pid = currentPid()
      if (pid.isNotEmpty()) {
        return pid
      }
      SystemClock.sleep(PROCESS_POLL_MS)
    }

    error("$packageName did not start in the background.")
  }

  /**
   * Asks the platform how it classifies a launch into the background process, since that is the bucket it reports.
   */
  private fun MacrobenchmarkScope.checkLaunchIsWarm() {
    val component = checkNotNull(InstrumentationRegistry.getInstrumentation().context.packageManager.getLaunchIntentForPackage(packageName)?.component) {
      "$packageName has no launcher activity."
    }
    val output = device.executeShellCommand("am start -W -n ${component.flattenToShortString()}")
    val launchState = Regex("LaunchState: (\\w+)").find(output)?.groupValues?.get(1)

    Log.i(TAG, "Launch into the background process reported LaunchState=$launchState")
    check(launchState == "WARM") { "Expected a warm launch but the platform reported $launchState:\n$output" }
    waitForChatList()
  }

  private fun MacrobenchmarkScope.applyMemoryPressure() {
    Log.i(TAG, "Memory before pressure: ${memorySummary()}")

    val trim = device.executeShellCommand("am send-trim-memory $packageName COMPLETE")
    dropKernelPageCache()

    Log.i(TAG, "send-trim-memory: ${trim.trim()}")
    Log.i(TAG, "Memory after pressure: ${memorySummary()}")
  }

  private fun MacrobenchmarkScope.memorySummary(): String {
    return device.executeShellCommand("dumpsys meminfo -s $packageName")
      .lineSequence()
      .filter { it.contains("TOTAL") }
      .joinToString(separator = " | ") { it.trim().replace(Regex("\\s+"), " ") }
  }

  /**
   * Measures relaunching into an existing task after the system has killed the backgrounded process: the process
   * starts from scratch and the activity restores its saved state. The platform reports this launch as cold.
   */
  @OptIn(ExperimentalMetricApi::class)
  private fun measureProcessRestart(iterations: Int, compilationMode: CompilationMode) {
    var setup = false
    benchmarkRule.measureRepeated(
      packageName = "org.thoughtcrime.securesms.benchmark",
      metrics = listOf(StartupTimingMetric(), TraceSectionMetric(CONVERSATION_LIST_LOAD_SECTION, Mode.Sum)) + startupPhaseMetrics,
      iterations = iterations,
      startupMode = null,
      compilationMode = compilationMode,
      setupBlock = {
        if (!setup) {
          BenchmarkSetup.setup("cold-start", device)
          killProcess()
          setup = true
        }

        startActivityAndWait { it.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK) }
        waitForChatList()
        evictBackgroundedProcess()
      }
    ) {
      startActivityAndWait()
      waitForChatList()
    }
  }

  private fun MacrobenchmarkScope.waitForChatList() {
    check(device.wait(Until.hasObject(By.textContains("Buddy")), CHAT_LIST_TIMEOUT_MS)) { "The chat list never appeared." }
  }

  private fun MacrobenchmarkScope.evictBackgroundedProcess() {
    pressHome()

    repeat(EVICTION_ATTEMPTS) {
      SystemClock.sleep(EVICTION_POLL_MS)
      device.executeShellCommand("am kill $packageName")

      if (device.executeShellCommand("pidof $packageName").isBlank()) {
        return
      }
    }

    error("$packageName could not be killed while backgrounded.")
  }

  @OptIn(ExperimentalMetricApi::class)
  private fun measureStartup(iterations: Int, compilationMode: CompilationMode, startupMode: StartupMode) {
    var setup = false
    benchmarkRule.measureRepeated(
      packageName = "org.thoughtcrime.securesms.benchmark",
      metrics = listOf(StartupTimingMetric(), conversationListLoadMetric(startupMode)) + startupPhaseMetrics,
      iterations = iterations,
      startupMode = startupMode,
      compilationMode = compilationMode,
      setupBlock = {
        if (!setup) {
          BenchmarkSetup.setup("cold-start", device)

          killProcess()
          if (startupMode == StartupMode.COLD) {
            dropKernelPageCache()
          } else {
            startActivityAndWait()
            waitForChatList()
          }
          setup = true
        }
      }
    ) {
      pressHome()
      startActivityAndWait()
    }
  }

  @OptIn(ExperimentalMetricApi::class)
  private fun conversationListLoadMetric(startupMode: StartupMode): TraceSectionMetric {
    return if (startupMode == StartupMode.HOT) {
      TraceSectionMetric(CONVERSATION_LIST_LOAD_SECTION, Mode.Sum)
    } else {
      TraceSectionMetric(CONVERSATION_LIST_LOAD_SECTION)
    }
  }

  @OptIn(ExperimentalMetricApi::class)
  private val startupPhaseMetrics: List<TraceSectionMetric>
    get() = listOf(
      TraceSectionMetric("MainActivity#onCreate", Mode.Sum),
      TraceSectionMetric("MainActivity#firstFrameHold", Mode.Sum),
      TraceSectionMetric("ConversationListViewModel#loadCurrentFolders", Mode.Sum),
      TraceSectionMetric("ConversationListDataSource#size", Mode.Sum)
    )
}
