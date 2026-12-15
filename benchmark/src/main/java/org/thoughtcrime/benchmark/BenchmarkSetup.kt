package org.thoughtcrime.benchmark

import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until

object BenchmarkSetup {
  private const val TARGET_PACKAGE = "org.thoughtcrime.securesms.benchmark"
  private const val RECEIVER = "org.signal.benchmark.BenchmarkCommandReceiver"

  fun setup(type: String, device: UiDevice, timeout: Long = 25_000L, clearData: Boolean = true) {
    if (clearData) {
      device.executeShellCommand("pm clear $TARGET_PACKAGE")
    }

    device.executeShellCommand("am start -W -n $TARGET_PACKAGE/org.signal.benchmark.BenchmarkSetupActivity --es setup-type $type")
    device.wait(Until.hasObject(By.textContains("done")), timeout)
  }

  fun setupIndividualSend(device: UiDevice) {
    device.benchmarkCommandBroadcast("individual-send")
  }

  fun setupGroupSend(device: UiDevice) {
    device.benchmarkCommandBroadcast("group-send")
  }

  fun setupGroupDeliveryReceipt(device: UiDevice) {
    device.benchmarkCommandBroadcast("group-delivery-receipt")
  }

  fun setupGroupReadReceipt(device: UiDevice) {
    device.benchmarkCommandBroadcast("group-read-receipt")
  }

  fun releaseMessages(device: UiDevice) {
    device.benchmarkCommandBroadcast("release-messages")
  }

  fun deleteThread(device: UiDevice) {
    device.benchmarkCommandBroadcast("delete-thread")
  }

  /**
   * Starts the app process without showing any UI, the way a push or a job would.
   */
  fun wakeProcess(device: UiDevice) {
    device.benchmarkCommandBroadcast("wake", "--include-stopped-packages")
  }

  private fun UiDevice.benchmarkCommandBroadcast(command: String, vararg flags: String) {
    val extraFlags = flags.joinToString(separator = "") { " $it" }
    executeShellCommand("am broadcast -a org.signal.benchmark.action.COMMAND -e command $command$extraFlags -n $TARGET_PACKAGE/$RECEIVER")
  }
}
