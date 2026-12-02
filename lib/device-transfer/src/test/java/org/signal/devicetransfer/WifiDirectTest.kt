package org.signal.devicetransfer

import android.app.Application
import android.net.wifi.p2p.WifiP2pDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.util.logging.Scrubber

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class WifiDirectTest {
  companion object {
    @JvmStatic
    @BeforeClass
    fun setup() {
      Scrubber.identifierHmacKeyProvider = { ByteArray(32) }
    }
  }

  @Test
  fun instanceName_withExtraInfo() {
    val instanceName = WifiDirect.buildServiceInstanceName("knownothing")

    assertEquals("_devicetransfer._knownothing._signal.org", instanceName)

    val extractedExtraInfo = WifiDirect.isInstanceNameMatching(instanceName)
    assertEquals(extractedExtraInfo, "knownothing")
  }

  @Test
  fun instanceName_matchingWithoutExtraInfo() {
    val instanceName = WifiDirect.buildServiceInstanceName("")

    assertEquals("_devicetransfer._signal.org", instanceName)

    val extractedExtraInfo = WifiDirect.isInstanceNameMatching(instanceName)
    assertEquals(extractedExtraInfo, "")
  }

  @Test
  fun instanceName_notMatching() {
    val extractedExtraInfo = WifiDirect.isInstanceNameMatching("_whoknows._what.org")
    assertNull(extractedExtraInfo)
  }

  @Test
  fun `describePeers omits device names and addresses`() {
    val device = WifiP2pDevice().apply {
      deviceName = "Alice's Phone"
      deviceAddress = "aa:bb:cc:dd:ee:ff"
      primaryDeviceType = "10-0050F204-5"
      status = WifiP2pDevice.AVAILABLE
    }

    val description = WifiDirect.describePeers(listOf(device))

    assertFalse(description.contains("Alice"))
    assertFalse(description.contains("aa:bb:cc:dd:ee:ff"))
    assertEquals("count: 1 [{name: ${Scrubber.hashForLog("Alice's Phone")}, status: AVAILABLE, service_discovery: false, group_owner: false, type: 10-0050F204-5}]", description)
  }

  @Test
  fun `describePeers reports zero peers`() {
    assertEquals("count: 0 []", WifiDirect.describePeers(emptyList()))
  }
}
