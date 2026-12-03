/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.sms

import android.app.Application
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.database.AttachmentTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule
import org.thoughtcrime.securesms.testutil.MockSignalStoreRule
import org.thoughtcrime.securesms.testutil.SystemOutLogger

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class MessageSenderResendTest {

  @get:Rule
  val mockSignalStore = MockSignalStoreRule()

  @get:Rule
  val appDependencies = MockAppDependenciesRule()

  private lateinit var attachments: AttachmentTable

  @Before
  fun setUp() {
    Log.initialize(SystemOutLogger())

    attachments = mockk(relaxed = true)
    mockkObject(SignalDatabase.Companion)
    every { SignalDatabase.attachments } returns attachments
  }

  @After
  fun tearDown() {
    unmockkObject(SignalDatabase.Companion)
  }

  @Test
  fun `resend does nothing for an incoming message`() {
    val record: MessageRecord = mockk(relaxed = true)
    every { record.isOutgoing } returns false

    MessageSender.resend(RuntimeEnvironment.getApplication(), record)

    verify(exactly = 0) { attachments.getAttachmentsForMessage(any()) }
    verify(exactly = 0) { AppDependencies.jobManager.add(any()) }
  }
}
