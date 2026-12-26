/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.util

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [31])
class TelephonyUtilTest {
  private val telecom = mockk<TelecomManager>()
  private val telephony = mockk<TelephonyManager>()
  private val context = mockk<Context> {
    every { checkPermission(Manifest.permission.READ_PHONE_STATE, any(), any()) } returns PackageManager.PERMISSION_GRANTED
    every { getSystemService(TelecomManager::class.java) } returns telecom
    every { getSystemService(Context.TELEPHONY_SERVICE) } returns telephony
  }

  @Test
  fun selfManagedCallDoesNotMakePstnBusy() {
    every { telephony.callState } returns TelephonyManager.CALL_STATE_OFFHOOK
    every { telecom.isInManagedCall } returns false

    assertFalse(TelephonyUtil.isAnyPstnLineBusy(context))
  }

  @Test
  fun managedCallMakesPstnBusy() {
    every { telecom.isInManagedCall } returns true

    assertTrue(TelephonyUtil.isAnyPstnLineBusy(context))
  }

  @Test
  fun missingPhonePermissionDoesNotBlockCalls() {
    every { context.checkPermission(Manifest.permission.READ_PHONE_STATE, any(), any()) } returns PackageManager.PERMISSION_DENIED

    assertFalse(TelephonyUtil.isAnyPstnLineBusy(context))
  }

  @Test
  @Config(sdk = [30])
  fun beforeAndroid12WithoutPermissionUsesLegacyCallState() {
    every { context.checkPermission(Manifest.permission.READ_PHONE_STATE, any(), any()) } returns PackageManager.PERMISSION_DENIED
    every { telephony.callState } returns TelephonyManager.CALL_STATE_RINGING

    assertTrue(TelephonyUtil.isAnyPstnLineBusy(context))
  }
}
