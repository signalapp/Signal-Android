/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.jobs

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import assertk.assertions.isTrue
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.verify
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.ServiceId
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.Base64
import org.signal.libsignal.net.RequestResult
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.state.IdentityKeyStore
import org.signal.network.api.ProfileApiV2
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.crypto.storage.SignalIdentityKeyStore
import org.thoughtcrime.securesms.database.IdentityTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.IdentityRecord
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobs.protos.IdentityCheckJobData
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import java.io.IOException
import java.util.Optional
import kotlin.time.Duration.Companion.minutes

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class IdentityCheckJobTest {

  @get:Rule
  val recipients = RecipientTestRule()

  private lateinit var profileApi: ProfileApiV2
  private lateinit var identities: SignalIdentityKeyStore

  @Before
  fun setUp() {
    every { RemoteConfig.defaultMaxBackoff } returns 1.minutes.inWholeMilliseconds

    profileApi = AppDependencies.profileApiV2
    identities = AppDependencies.protocolStore.aci().identities()

    every { identities.getIdentityRecord(any<RecipientId>()) } returns Optional.empty()
    every { identities.saveIdentity(any(), any()) } returns IdentityKeyStore.IdentityChange.REPLACED_EXISTING
  }

  @Test
  fun `our identity keys are sent and a changed key is saved`() {
    val alice = recipients.createRecipient("Alice")
    val bob = recipients.createRecipient("Bob")
    val aliceKey = givenIdentityKey(alice)
    val bobKey = givenIdentityKey(bob)
    val newBobKey = IdentityKeyPair.generate().publicKey
    val aliceServiceId = serviceId(alice)
    val bobServiceId = serviceId(bob)
    coEvery { profileApi.checkIdentityKeys(any()) } returns RequestResult.Success(mapOf(bobServiceId to newBobKey))

    val result = run(IdentityCheckJob(setOf(alice, bob)))

    assertThat(result.isSuccess).isTrue()
    coVerify(exactly = 1) { profileApi.checkIdentityKeys(mapOf(aliceServiceId to aliceKey, bobServiceId to bobKey)) }
    verify(exactly = 1) { identities.saveIdentity(any(), any()) }
    verify(exactly = 1) { identities.saveIdentity(match { it.name == bobServiceId.toString() }, newBobKey) }
  }

  @Test
  fun `a recipient we have no identity key for is skipped without a request`() {
    val alice = recipients.createRecipient("Alice")

    val result = run(IdentityCheckJob(setOf(alice)))

    assertThat(result.isSuccess).isTrue()
    coVerify(exactly = 0) { profileApi.checkIdentityKeys(any()) }
  }

  @Test
  fun `a confirmed key is only synced when requested`() {
    val alice = recipients.createRecipient("Alice")
    givenIdentityKey(alice)
    coEvery { profileApi.checkIdentityKeys(any()) } returns RequestResult.Success(emptyMap())
    val initialStorageId = storageId(alice)

    run(IdentityCheckJob(setOf(alice)))
    assertThat(storageId(alice)).isEqualTo(initialStorageId)

    run(IdentityCheckJob(setOf(alice), syncConfirmedIdentityKey = true))
    assertThat(storageId(alice)).isNotEqualTo(initialStorageId)
    verify(exactly = 0) { identities.saveIdentity(any(), any()) }
  }

  @Test
  fun `a network error retries the recipients`() {
    val alice = recipients.createRecipient("Alice")
    givenIdentityKey(alice)
    coEvery { profileApi.checkIdentityKeys(any()) } returns RequestResult.RetryableNetworkError(IOException("simulated"))

    val job = IdentityCheckJob(setOf(alice))
    val result = run(job)

    assertThat(result.isRetry).isTrue()
    assertThat(remainingIds(job)).containsExactlyInAnyOrder(alice)
  }

  @Test
  fun `an unexpected error skips the recipients without retrying`() {
    val alice = recipients.createRecipient("Alice")
    givenIdentityKey(alice)
    coEvery { profileApi.checkIdentityKeys(any()) } returns RequestResult.ApplicationError(IllegalStateException("simulated"))

    val job = IdentityCheckJob(setOf(alice))
    val result = run(job)

    assertThat(result.isSuccess).isTrue()
    assertThat(remainingIds(job)).isEmpty()
  }

  private fun run(job: IdentityCheckJob): Job.Result {
    job.setContext(ApplicationProvider.getApplicationContext())
    return job.run()
  }

  private fun givenIdentityKey(id: RecipientId): IdentityKey {
    val identityKey = IdentityKeyPair.generate().publicKey
    every { identities.getIdentityRecord(id) } returns Optional.of(IdentityRecord(id, identityKey, IdentityTable.VerifiedStatus.DEFAULT, false, 0, true))
    return identityKey
  }

  private fun serviceId(id: RecipientId): ServiceId {
    return Recipient.resolved(id).requireServiceId()
  }

  private fun storageId(id: RecipientId): String? {
    return SignalDatabase.recipients.getRecord(id).storageId?.let { Base64.encodeWithPadding(it) }
  }

  private fun remainingIds(job: Job): List<RecipientId> {
    return IdentityCheckJobData.ADAPTER.decode(job.serialize()!!).recipientIds.map { RecipientId.from(it) }
  }
}
