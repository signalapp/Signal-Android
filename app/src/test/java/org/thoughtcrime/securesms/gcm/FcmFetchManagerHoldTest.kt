/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.gcm

import android.app.Application
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobmanager.JobManager
import org.thoughtcrime.securesms.testing.CoroutineDispatcherRule

class FcmFetchManagerHoldTest {

  private val application: Application = mockk(relaxed = true) {
    every { stopService(any()) } returns true
  }

  private val testDispatcher = StandardTestDispatcher()
  private val jobManager = mockk<JobManager>(relaxed = true)

  @get:Rule
  val coroutineDispatcherRule = CoroutineDispatcherRule(testDispatcher)

  @Before
  fun setUp() {
    mockkObject(AppDependencies)
    mockkStatic(AppDependencies::class)
    every { AppDependencies.application } returns application
    every { AppDependencies.jobManager } returns jobManager
    every { AppDependencies.signalServiceNetworkAccess } returns mockk(relaxed = true)
    FcmFetchManager.activeCount = 1
  }

  @After
  fun tearDown() {
    FcmFetchManager.release("a")
    FcmFetchManager.release("b")
    FcmFetchManager.release(FcmFetchManager.DELIVERY_RECEIPTS_KEY)
    FcmFetchManager.activeCount = 0
    unmockkStatic(AppDependencies::class)
    unmockkObject(AppDependencies)
  }

  @Test
  fun `releasing one hold does not stop the services while another hold remains`() {
    FcmFetchManager.hold("a", 1000)
    FcmFetchManager.hold("b", 1000)
    FcmFetchManager.activeCount = 0

    FcmFetchManager.release("a")
    verify(exactly = 0) { application.stopService(any()) }

    FcmFetchManager.release("b")
    verify(exactly = 1) { application.stopService(any()) }
  }

  @Test
  fun `releasing an unknown hold does nothing`() {
    FcmFetchManager.release("unknown")

    verify(exactly = 0) { application.stopService(any()) }
  }

  @Test
  fun `holding the same key twice only reports the first as new`() {
    assertThat(FcmFetchManager.hold("a", 1000)).isTrue()
    assertThat(FcmFetchManager.hold("a", 1000)).isFalse()
  }

  @Test
  fun `does not hold when no fetch is running and nothing else is held`() {
    FcmFetchManager.activeCount = 0

    assertThat(FcmFetchManager.hold("a", 1000)).isFalse()
  }

  @Test
  fun `holds after the fetch ends while another hold keeps the service up`() {
    FcmFetchManager.hold("a", 1000)
    FcmFetchManager.activeCount = 0

    assertThat(FcmFetchManager.hold("b", 1000)).isTrue()
  }

  @Test
  fun `does not stop the services on release while a fetch is still running`() {
    FcmFetchManager.hold("a", 1000)

    FcmFetchManager.release("a")

    verify(exactly = 0) { application.stopService(any()) }
  }

  @Test
  fun `an expired hold stops the services once idle`() {
    FcmFetchManager.hold("a", 1000)
    FcmFetchManager.activeCount = 0

    testDispatcher.scheduler.advanceTimeBy(999)
    testDispatcher.scheduler.runCurrent()
    verify(exactly = 0) { application.stopService(any()) }

    testDispatcher.scheduler.advanceTimeBy(1)
    testDispatcher.scheduler.runCurrent()
    verify(exactly = 1) { application.stopService(any()) }
  }

  @Test
  fun `an extended hold does not expire at the original timeout`() {
    FcmFetchManager.hold("a", 1000)
    FcmFetchManager.hold("a", 60_000)
    FcmFetchManager.activeCount = 0

    testDispatcher.scheduler.advanceTimeBy(1000)
    testDispatcher.scheduler.runCurrent()
    verify(exactly = 0) { application.stopService(any()) }

    testDispatcher.scheduler.advanceUntilIdle()
    verify(exactly = 1) { application.stopService(any()) }
  }

  @Test
  fun `a shorter hold does not shorten an existing hold`() {
    FcmFetchManager.hold("a", 60_000)
    FcmFetchManager.hold("a", 1000)
    FcmFetchManager.activeCount = 0

    testDispatcher.scheduler.advanceTimeBy(1000)
    testDispatcher.scheduler.runCurrent()
    verify(exactly = 0) { application.stopService(any()) }
  }

  @Test
  fun `delivery receipt hold is released once receipts stay empty through the settle delay`() {
    every { jobManager.areFactoriesEmpty(any()) } returns true
    FcmFetchManager.holdForDeliveryReceipts()
    FcmFetchManager.activeCount = 0

    FcmFetchManager.onDeliveryReceiptsEmpty()
    testDispatcher.scheduler.advanceTimeBy(999)
    testDispatcher.scheduler.runCurrent()
    verify(exactly = 0) { application.stopService(any()) }

    testDispatcher.scheduler.advanceTimeBy(1)
    testDispatcher.scheduler.runCurrent()
    verify(exactly = 1) { application.stopService(any()) }
    verifyOrder {
      jobManager.flush()
      jobManager.areFactoriesEmpty(any())
    }
  }

  @Test
  fun `a receipt batch submitted while flushing keeps the hold`() {
    every { jobManager.areFactoriesEmpty(any()) } returns true
    every { jobManager.flush() } answers { FcmFetchManager.holdForDeliveryReceipts() }
    FcmFetchManager.holdForDeliveryReceipts()
    FcmFetchManager.activeCount = 0

    FcmFetchManager.onDeliveryReceiptsEmpty()
    testDispatcher.scheduler.advanceTimeBy(5_000)
    testDispatcher.scheduler.runCurrent()
    verify(exactly = 0) { application.stopService(any()) }
  }

  @Test
  fun `a new receipt batch cancels a pending release from an earlier completion`() {
    every { jobManager.areFactoriesEmpty(any()) } returns true
    FcmFetchManager.holdForDeliveryReceipts()
    FcmFetchManager.activeCount = 0

    FcmFetchManager.onDeliveryReceiptsEmpty()
    FcmFetchManager.holdForDeliveryReceipts()
    testDispatcher.scheduler.advanceTimeBy(5_000)
    testDispatcher.scheduler.runCurrent()
    verify(exactly = 0) { application.stopService(any()) }
  }

  @Test
  fun `an empty event racing a new batch does not release once the batch is stored`() {
    every { jobManager.areFactoriesEmpty(any()) } returns false
    FcmFetchManager.holdForDeliveryReceipts()
    FcmFetchManager.activeCount = 0

    FcmFetchManager.onDeliveryReceiptsEmpty()
    testDispatcher.scheduler.advanceTimeBy(5_000)
    testDispatcher.scheduler.runCurrent()
    verify(exactly = 0) { application.stopService(any()) }
  }

  @Test
  fun `a later empty event restarts the settle delay`() {
    every { jobManager.areFactoriesEmpty(any()) } returns true
    FcmFetchManager.holdForDeliveryReceipts()
    FcmFetchManager.activeCount = 0

    FcmFetchManager.onDeliveryReceiptsEmpty()
    testDispatcher.scheduler.advanceTimeBy(800)
    testDispatcher.scheduler.runCurrent()
    FcmFetchManager.onDeliveryReceiptsEmpty()
    testDispatcher.scheduler.advanceTimeBy(800)
    testDispatcher.scheduler.runCurrent()
    verify(exactly = 0) { application.stopService(any()) }

    testDispatcher.scheduler.advanceTimeBy(200)
    testDispatcher.scheduler.runCurrent()
    verify(exactly = 1) { application.stopService(any()) }
  }

  @Test
  fun `an empty event without a receipt hold does nothing`() {
    every { jobManager.areFactoriesEmpty(any()) } returns true
    FcmFetchManager.activeCount = 0

    FcmFetchManager.onDeliveryReceiptsEmpty()
    testDispatcher.scheduler.advanceUntilIdle()
    verify(exactly = 0) { application.stopService(any()) }
  }
}
