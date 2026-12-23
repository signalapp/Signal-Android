/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.gcm

import android.app.Application
import android.app.job.JobScheduler
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FcmJobServiceTest {

  private val context: Application = ApplicationProvider.getApplicationContext()
  private val jobScheduler = context.getSystemService(JobScheduler::class.java)

  @Test
  fun `schedule without a delay runs as soon as there is network`() {
    FcmJobService.schedule(context)

    val job = jobScheduler.allPendingJobs.single()
    assertThat(job.minLatencyMillis).isEqualTo(0L)
    assertThat(job.isPersisted).isTrue()
  }

  @Test
  fun `connection cooldown schedule waits at least the delay`() {
    FcmJobService.scheduleAfterConnectionCooldown(context, 45_000)

    val job = jobScheduler.allPendingJobs.single()
    assertThat(job.minLatencyMillis).isEqualTo(45_000L)
    assertThat(job.maxExecutionDelayMillis).isEqualTo(945_000L)
    assertThat(job.isPersisted).isTrue()
  }

  @Test
  fun `connection cooldown job and immediate job do not replace each other`() {
    FcmJobService.scheduleAfterConnectionCooldown(context, 45_000)
    FcmJobService.schedule(context)

    assertThat(jobScheduler.allPendingJobs.map { it.minLatencyMillis }.sorted()).isEqualTo(listOf(0L, 45_000L))

    FcmJobService.scheduleAfterConnectionCooldown(context, 30_000)

    assertThat(jobScheduler.allPendingJobs.map { it.minLatencyMillis }.sorted()).isEqualTo(listOf(0L, 30_000L))
  }
}
