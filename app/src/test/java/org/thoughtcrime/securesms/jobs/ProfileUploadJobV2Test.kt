/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.jobs

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import arrow.core.left
import arrow.core.right
import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isTrue
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.network.service.ProfileError
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.profiles.ProfileUploadRepository
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import java.io.IOException
import kotlin.time.Duration.Companion.minutes

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class ProfileUploadJobV2Test {

  @get:Rule
  val recipients = RecipientTestRule()

  private val enqueuedJobs = mutableListOf<Job>()

  @Before
  fun setUp() {
    every { RemoteConfig.profilesV2 } returns true
    every { RemoteConfig.defaultMaxBackoff } returns 1.minutes.inWholeMilliseconds
    every { recipients.signalStore.registration.hasDownloadedProfile } returns true

    val jobManager = AppDependencies.jobManager
    every { jobManager.add(capture(enqueuedJobs)) } returns Unit

    mockkObject(ProfileUploadRepository)
    coEvery { ProfileUploadRepository.uploadFromDisk(any()) } returns Unit.right()
  }

  @After
  fun tearDown() {
    unmockkObject(ProfileUploadRepository)
  }

  @Test
  fun `a successful upload succeeds`() {
    assertThat(run().isSuccess).isTrue()
    coVerify(exactly = 1) { ProfileUploadRepository.uploadFromDisk(any()) }
  }

  @Test
  fun `nothing is uploaded when unregistered`() {
    every { recipients.signalStore.account.isRegistered } returns false

    assertThat(run().isSuccess).isTrue()
    coVerify(exactly = 0) { ProfileUploadRepository.uploadFromDisk(any()) }
  }

  @Test
  fun `the upload still uses v2 when profiles v2 is disabled after enqueue`() {
    every { RemoteConfig.profilesV2 } returns false

    assertThat(run().isSuccess).isTrue()
    assertThat(enqueuedJobs).isEmpty()
    coVerify(exactly = 1) { ProfileUploadRepository.uploadFromDisk(any()) }
  }

  @Test
  fun `a network error is retried`() {
    coEvery { ProfileUploadRepository.uploadFromDisk(any()) } returns ProfileError.NetworkError(IOException("simulated")).left()

    assertThat(run().isRetry).isTrue()
  }

  @Test
  fun `a data conflict is retried`() {
    coEvery { ProfileUploadRepository.uploadFromDisk(any()) } returns ProfileError.DataConflict.left()

    assertThat(run().isRetry).isTrue()
  }

  @Test
  fun `a version conflict is retried`() {
    coEvery { ProfileUploadRepository.uploadFromDisk(any()) } returns ProfileError.VersionConflict.left()

    assertThat(run().isRetry).isTrue()
  }

  @Test
  fun `an unreadable profile fails`() {
    coEvery { ProfileUploadRepository.uploadFromDisk(any()) } returns ProfileError.UnreadableProfile.left()

    assertThat(run().isFailure).isTrue()
  }

  @Test
  fun `an invalid profile fails`() {
    coEvery { ProfileUploadRepository.uploadFromDisk(any()) } returns ProfileError.InvalidProfile(mockk()).left()

    assertThat(run().isFailure).isTrue()
    assertThat(enqueuedJobs).isEmpty()
  }

  @Test
  fun `payments being forbidden fails`() {
    coEvery { ProfileUploadRepository.uploadFromDisk(any()) } returns ProfileError.PaymentsForbiddenInRegion.left()

    assertThat(run().isFailure).isTrue()
  }

  @Test
  fun `an unexpected error fails`() {
    coEvery { ProfileUploadRepository.uploadFromDisk(any()) } returns ProfileError.ApplicationError(IllegalStateException("simulated")).left()

    assertThat(run().isFailure).isTrue()
  }

  private fun run(): Job.Result {
    val job = ProfileUploadJobV2()
    job.setContext(ApplicationProvider.getApplicationContext())
    return job.run()
  }
}
