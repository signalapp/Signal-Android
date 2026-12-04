package org.thoughtcrime.benchmark

import android.content.Intent
import androidx.annotation.RequiresApi
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.TraceSectionMetric.Mode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Compares the node-based AvatarImage against the view-backed one it replaced.
 */
@RunWith(AndroidJUnit4::class)
@RequiresApi(31)
class AvatarListBenchmarks {
  @get:Rule
  val benchmarkRule = MacrobenchmarkRule()

  @Test
  fun avatarListScrollNode() = scroll("node")

  @Test
  fun avatarListScrollLegacy() = scroll("legacy")

  @Test
  fun avatarListFirstFrameNode() = firstFrame("node")

  @Test
  fun avatarListFirstFrameLegacy() = firstFrame("legacy")

  @OptIn(ExperimentalMetricApi::class)
  private fun firstFrame(impl: String) {
    var setup = false
    benchmarkRule.measureRepeated(
      packageName = PACKAGE,
      metrics = listOf(TraceSectionMetric(FIRST_ROWS_FRAME_SECTION, Mode.Sum)),
      iterations = 15,
      compilationMode = CompilationMode.Partial(),
      setupBlock = {
        if (!setup) {
          BenchmarkSetup.setup("cold-start", device)
          killProcess()
          launchAvatarList(impl)
          setup = true
        }
        killProcess()
      }
    ) {
      launchAvatarList(impl)
    }
  }

  private fun MacrobenchmarkScope.launchAvatarList(impl: String) {
    startActivityAndWait(
      Intent()
        .setClassName(PACKAGE, "org.signal.benchmark.BenchmarkAvatarListActivity")
        .putExtra("impl", impl)
    )
    check(device.wait(Until.hasObject(By.textStartsWith("Recipient ")), READY_TIMEOUT_MS)) { "The avatar list never appeared." }
    device.waitForIdle()
  }

  private fun scroll(impl: String) {
    var setup = false
    benchmarkRule.measureRepeated(
      packageName = PACKAGE,
      metrics = listOf(FrameTimingMetric()),
      iterations = 5,
      compilationMode = CompilationMode.Partial(),
      setupBlock = {
        if (!setup) {
          BenchmarkSetup.setup("cold-start", device)
          setup = true
        }
        killProcess()
        launchAvatarList(impl)
      }
    ) {
      val list = device.findObject(By.scrollable(true))
      list.setGestureMargin(device.displayWidth / 5)

      repeat(4) {
        list.fling(Direction.DOWN)
        device.waitForIdle()
      }
      repeat(2) {
        list.fling(Direction.UP)
        device.waitForIdle()
      }
    }
  }

  companion object {
    private const val PACKAGE = "org.thoughtcrime.securesms.benchmark"
    private const val READY_TIMEOUT_MS = 60_000L
    private const val FIRST_ROWS_FRAME_SECTION = "BenchmarkAvatarList#firstRowsFrame"
  }
}
