package org.thoughtcrime.securesms.notifications

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [34])
class NotificationChannelsCallsMigrationTest {

  private lateinit var notificationManager: NotificationManager

  @Before
  fun setUp() {
    notificationManager = ApplicationProvider.getApplicationContext<Context>().getSystemService(NotificationManager::class.java)
  }

  @Test
  fun `replaces the legacy calls channel with one that has no sound or vibration`() {
    val legacy = NotificationChannel("calls_v3", "Calls", NotificationManager.IMPORTANCE_HIGH).apply {
      setShowBadge(false)
      enableVibration(true)
    }
    notificationManager.createNotificationChannel(legacy)
    assertEquals(Settings.System.DEFAULT_NOTIFICATION_URI, notificationManager.getNotificationChannel("calls_v3").sound)

    NotificationChannels.migrateCallsChannelToSilent(notificationManager)

    assertNull(notificationManager.getNotificationChannel("calls_v3"))

    val migrated = notificationManager.getNotificationChannel("calls_v4")
    assertNotNull(migrated)
    assertNull(migrated.sound)
    assertFalse(migrated.shouldVibrate())
    assertFalse(migrated.canShowBadge())
    assertEquals("Calls", migrated.name)
    assertEquals(NotificationManager.IMPORTANCE_HIGH, migrated.importance)
  }

  @Test
  fun `keeps an importance the user lowered`() {
    notificationManager.createNotificationChannel(NotificationChannel("calls_v3", "Calls", NotificationManager.IMPORTANCE_DEFAULT))

    NotificationChannels.migrateCallsChannelToSilent(notificationManager)

    assertEquals(NotificationManager.IMPORTANCE_DEFAULT, notificationManager.getNotificationChannel("calls_v4").importance)
  }

  @Test
  fun `does nothing when there is no legacy calls channel`() {
    NotificationChannels.migrateCallsChannelToSilent(notificationManager)

    assertNull(notificationManager.getNotificationChannel("calls_v4"))
  }
}
