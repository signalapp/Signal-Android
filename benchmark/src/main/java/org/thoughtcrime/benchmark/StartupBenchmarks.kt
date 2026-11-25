package org.thoughtcrime.benchmark

import android.content.Intent
import android.os.SystemClock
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
class StartupBenchmarks {
  companion object {
    private const val CONVERSATION_LIST_LOAD_SECTION = "ConversationListDataSource#load"
    private const val CHAT_LIST_TIMEOUT_MS = 60_000L
    private const val EVICTION_ATTEMPTS = 20
    private const val EVICTION_POLL_MS = 500L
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

  /**
   * Measures relaunching into an existing task after the system has killed the backgrounded process, which is the
   * warm start a low memory device produces: the process starts from scratch and the activity restores its saved state.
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
