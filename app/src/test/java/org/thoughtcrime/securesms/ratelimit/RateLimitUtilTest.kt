/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.ratelimit

import android.app.Application
import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.thoughtcrime.securesms.database.MessageRowTestHelper
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.MessageTypes
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobmanager.JobUpdater
import org.thoughtcrime.securesms.jobmanager.persistence.JobSpec
import org.thoughtcrime.securesms.jobs.IndividualSendJobV2
import org.thoughtcrime.securesms.jobs.MinimalJobSpec
import org.thoughtcrime.securesms.jobs.protos.IndividualSendJobV2Data
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule
import org.thoughtcrime.securesms.testutil.SignalDatabaseRule
import java.util.function.Predicate

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class RateLimitUtilTest {

  @get:Rule
  val appDependencies = MockAppDependenciesRule()

  @get:Rule
  val signalDatabaseRule = SignalDatabaseRule()

  private val updater = slot<JobUpdater>()
  private var enqueuedJobs: List<JobSpec> = emptyList()

  @Before
  fun setUp() {
    every { AppDependencies.jobManager.findMinimalJobs(any()) } answers { enqueuedJobs.map { it.toMinimal() }.filter { firstArg<Predicate<MinimalJobSpec>>().test(it) } }
    every { AppDependencies.jobManager.getJobSpecs(any()) } answers { enqueuedJobs.filter { it.id in firstArg<Collection<String>>() } }
    every { AppDependencies.jobManager.update(capture(updater)) } returns Unit
  }

  @Test
  fun `retry clears rate limit status and resets backoff for rate limited message jobs`() {
    val messageId = insertOutgoing(rateLimited = true)
    enqueuedJobs = listOf(sendJob(messageId))

    RateLimitUtil.retryAllRateLimitedMessages()

    assertThat(SignalDatabase.messages.getAllRateLimitedMessageIds()).isEmpty()
    assertThat(updater.captured.update(sendJob(messageId)).nextBackoffInterval).isEqualTo(0L)
  }

  @Test
  fun `retry resets backoff for jobs whose message was deleted even when nothing is rate limited`() {
    val messageId = insertOutgoing(rateLimited = true)
    deleteRow(messageId)
    enqueuedJobs = listOf(sendJob(messageId))

    RateLimitUtil.retryAllRateLimitedMessages()

    assertThat(updater.captured.update(sendJob(messageId)).nextBackoffInterval).isEqualTo(0L)
  }

  @Test
  fun `unblock resets backoff only for jobs whose message was deleted`() {
    val deletedId = insertOutgoing(rateLimited = true)
    val existingId = insertOutgoing(rateLimited = true)
    deleteRow(deletedId)
    enqueuedJobs = listOf(sendJob(deletedId), sendJob(existingId))

    RateLimitUtil.unblockSendJobsForDeletedMessages()

    assertThat(updater.captured.update(sendJob(deletedId)).nextBackoffInterval).isEqualTo(0L)
    assertThat(updater.captured.update(sendJob(existingId)).nextBackoffInterval).isEqualTo(BACKOFF)
    assertThat(SignalDatabase.messages.getAllRateLimitedMessageIds()).isEqualTo(setOf(existingId))
  }

  @Test
  fun `unblock ignores non send jobs`() {
    val messageId = insertOutgoing(rateLimited = false)
    deleteRow(messageId)
    enqueuedJobs = listOf(sendJob(messageId).copy(factoryKey = "SomethingElse"))

    RateLimitUtil.unblockSendJobsForDeletedMessages()

    assertThat(updater.isCaptured).isFalse()
  }

  @Test
  fun `unblock does nothing when no backed off job has a deleted message`() {
    val messageId = insertOutgoing(rateLimited = false)
    enqueuedJobs = listOf(sendJob(messageId))

    RateLimitUtil.unblockSendJobsForDeletedMessages()

    verify(exactly = 0) { AppDependencies.jobManager.update(any()) }
  }

  @Test
  fun `retry skips the full job scan when no send job is backed off`() {
    val messageId = insertOutgoing(rateLimited = true)
    enqueuedJobs = listOf(sendJob(messageId).copy(nextBackoffInterval = 0))

    RateLimitUtil.retryAllRateLimitedMessages()

    verify(exactly = 0) { AppDependencies.jobManager.getJobSpecs(any()) }
    verify(exactly = 0) { AppDependencies.jobManager.update(any()) }
  }

  private fun insertOutgoing(rateLimited: Boolean): Long {
    val type = MessageTypes.BASE_SENDING_TYPE or MessageTypes.SECURE_MESSAGE_BIT or MessageTypes.PUSH_MESSAGE_BIT
    return MessageRowTestHelper.insert(
      db = signalDatabaseRule.writeableDatabase,
      type = if (rateLimited) type or MessageTypes.MESSAGE_RATE_LIMITED_BIT else type
    )
  }

  private fun deleteRow(messageId: Long) {
    signalDatabaseRule.writeableDatabase.delete(MessageTable.TABLE_NAME, "${MessageTable.ID} = ?", arrayOf(messageId.toString()))
  }

  private fun sendJob(messageId: Long): JobSpec {
    return JobSpec(
      id = "job-$messageId",
      factoryKey = IndividualSendJobV2.KEY,
      queueKey = "RecipientId::1",
      createTime = 0,
      lastRunAttemptTime = 0,
      nextBackoffInterval = BACKOFF,
      runAttempt = 1,
      maxAttempts = -1,
      lifespan = BACKOFF,
      serializedData = IndividualSendJobV2Data(messageId = messageId).encode(),
      serializedInputData = null,
      isRunning = false,
      isMemoryOnly = false,
      globalPriority = 0,
      queuePriority = 0,
      initialDelay = 0
    )
  }

  private fun JobSpec.toMinimal(): MinimalJobSpec {
    return MinimalJobSpec(
      id = id,
      factoryKey = factoryKey,
      queueKey = queueKey,
      createTime = createTime,
      lastRunAttemptTime = lastRunAttemptTime,
      nextBackoffInterval = nextBackoffInterval,
      globalPriority = globalPriority,
      queuePriority = queuePriority,
      isRunning = isRunning,
      isMemoryOnly = isMemoryOnly,
      initialDelay = initialDelay
    )
  }

  companion object {
    private const val BACKOFF = 86_400_000L
  }
}
