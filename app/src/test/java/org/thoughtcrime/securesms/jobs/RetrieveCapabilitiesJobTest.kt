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
import assertk.assertions.isTrue
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.recipients.RecipientId
import org.signal.libsignal.net.DeviceCapability
import org.signal.libsignal.net.RequestResult
import org.signal.libsignal.net.RequestUnauthorizedException
import org.signal.libsignal.net.UserBasedAuthorization
import org.signal.libsignal.zkgroup.ServerSecretParams
import org.signal.libsignal.zkgroup.groups.ClientZkGroupCipher
import org.signal.libsignal.zkgroup.groups.GroupSecretParams
import org.signal.libsignal.zkgroup.groupsend.GroupSendDerivedKeyPair
import org.signal.libsignal.zkgroup.groupsend.GroupSendEndorsementsResponse
import org.signal.network.api.ProfileApiV2
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.RecipientRecord
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobs.protos.RetrieveCapabilitiesJobData
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.whispersystems.signalservice.api.groupsv2.ReceivedGroupSendEndorsements
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.time.Duration.Companion.minutes

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class RetrieveCapabilitiesJobTest {

  @get:Rule
  val recipients = RecipientTestRule()

  private lateinit var profileApi: ProfileApiV2

  @Before
  fun setUp() {
    every { RemoteConfig.defaultMaxBackoff } returns 1.minutes.inWholeMilliseconds

    profileApi = AppDependencies.profileApiV2
  }

  @Test
  fun `fetched capabilities are stored`() {
    val alice = recipients.createRecipient("Alice")
    coEvery { profileApi.getCapabilities(any(), any()) } returns RequestResult.Success(setOf(DeviceCapability.REPLY_PRIVATELY, DeviceCapability.STORAGE))

    val result = run(RetrieveCapabilitiesJob(setOf(alice)))

    assertThat(result.isSuccess).isTrue()
    assertThat(storedCapabilities(alice).replyPrivately).isEqualTo(Recipient.Capability.SUPPORTED)
    assertThat(storedCapabilities(alice).adminRemoveAndDelete).isEqualTo(Recipient.Capability.NOT_SUPPORTED)
  }

  @Test
  fun `a recipient without a profile key is skipped without a request`() {
    val alice = recipients.createRecipient("Alice")
    SignalDatabase.recipients.clearProfileKeyData(alice)

    val result = run(RetrieveCapabilitiesJob(setOf(alice)))

    assertThat(result.isSuccess).isTrue()
    coVerify(exactly = 0) { profileApi.getCapabilities(any(), any()) }
  }

  @Test
  fun `an unauthorized request leaves capabilities alone without retrying`() {
    val alice = recipients.createRecipient("Alice")
    coEvery { profileApi.getCapabilities(any(), any()) } returns RequestResult.NonSuccess(RequestUnauthorizedException("simulated"))

    val job = RetrieveCapabilitiesJob(setOf(alice))
    val result = run(job)

    assertThat(result.isSuccess).isTrue()
    assertThat(remainingIds(job)).isEmpty()
    assertThat(storedCapabilities(alice).adminRemoveAndDelete).isEqualTo(Recipient.Capability.SUPPORTED)
  }

  @Test
  fun `a rejected access key falls back to a group send token`() {
    val alice = recipients.createRecipient("Alice")
    givenGroupSendEndorsements(alice)
    coEvery { profileApi.getCapabilities(any(), ofType<UserBasedAuthorization.AccessKey>()) } returns RequestResult.NonSuccess(RequestUnauthorizedException("simulated"))
    coEvery { profileApi.getCapabilities(any(), ofType<UserBasedAuthorization.GroupSend>()) } returns RequestResult.Success(setOf(DeviceCapability.REPLY_PRIVATELY))

    val result = run(RetrieveCapabilitiesJob(setOf(alice)))

    assertThat(result.isSuccess).isTrue()
    assertThat(storedCapabilities(alice).replyPrivately).isEqualTo(Recipient.Capability.SUPPORTED)
  }

  @Test
  fun `a recipient without a profile key is fetched with a group send token`() {
    val alice = recipients.createRecipient("Alice")
    SignalDatabase.recipients.clearProfileKeyData(alice)
    givenGroupSendEndorsements(alice)
    coEvery { profileApi.getCapabilities(any(), ofType<UserBasedAuthorization.GroupSend>()) } returns RequestResult.Success(setOf(DeviceCapability.REPLY_PRIVATELY))

    val result = run(RetrieveCapabilitiesJob(setOf(alice)))

    assertThat(result.isSuccess).isTrue()
    assertThat(storedCapabilities(alice).replyPrivately).isEqualTo(Recipient.Capability.SUPPORTED)
    coVerify(exactly = 0) { profileApi.getCapabilities(any(), ofType<UserBasedAuthorization.AccessKey>()) }
  }

  @Test
  fun `expired group send endorsements are not used`() {
    val alice = recipients.createRecipient("Alice")
    givenGroupSendEndorsements(alice, expiration = Instant.now().truncatedTo(ChronoUnit.DAYS).minus(1, ChronoUnit.DAYS))
    coEvery { profileApi.getCapabilities(any(), ofType<UserBasedAuthorization.AccessKey>()) } returns RequestResult.NonSuccess(RequestUnauthorizedException("simulated"))

    val result = run(RetrieveCapabilitiesJob(setOf(alice)))

    assertThat(result.isSuccess).isTrue()
    coVerify(exactly = 0) { profileApi.getCapabilities(any(), ofType<UserBasedAuthorization.GroupSend>()) }
  }

  @Test
  fun `only the recipients that hit a network error are retried`() {
    val alice = recipients.createRecipient("Alice")
    val bob = recipients.createRecipient("Bob")
    val bobAci = Recipient.resolved(bob).requireAci()
    coEvery { profileApi.getCapabilities(any(), any()) } returns RequestResult.Success(setOf(DeviceCapability.REPLY_PRIVATELY))
    coEvery { profileApi.getCapabilities(bobAci, any()) } returns RequestResult.RetryableNetworkError(IOException("simulated"))

    val job = RetrieveCapabilitiesJob(setOf(alice, bob))
    val result = run(job)

    assertThat(result.isRetry).isTrue()
    assertThat(storedCapabilities(alice).replyPrivately).isEqualTo(Recipient.Capability.SUPPORTED)
    assertThat(storedCapabilities(bob).replyPrivately).isEqualTo(Recipient.Capability.NOT_SUPPORTED)
    assertThat(remainingIds(job)).containsExactlyInAnyOrder(bob)
  }

  private fun run(job: RetrieveCapabilitiesJob): Job.Result {
    job.setContext(ApplicationProvider.getApplicationContext())
    return job.run()
  }

  private fun givenGroupSendEndorsements(member: RecipientId, expiration: Instant = Instant.now().truncatedTo(ChronoUnit.DAYS).plus(2, ChronoUnit.DAYS)) {
    val group = recipients.createGroup(member)
    val members: List<ACI> = listOf(recipients.selfAci, Recipient.resolved(member).requireAci())
    val serverParams = ServerSecretParams.generate()
    val groupParams = GroupSecretParams.deriveFromMasterKey(group.masterKey)
    val cipher = ClientZkGroupCipher(groupParams)

    val response = GroupSendEndorsementsResponse.issue(members.map { cipher.encrypt(it.libSignalAci) }, GroupSendDerivedKeyPair.forExpiration(expiration, serverParams))
    val received = response.receive(members.map { it.libSignalAci }, recipients.selfAci.libSignalAci, expiration.minus(1, ChronoUnit.DAYS), groupParams, serverParams.publicParams)

    SignalDatabase.groups.updateGroupSendEndorsements(group.groupId, ReceivedGroupSendEndorsements(expiration, members, received))
  }

  private fun storedCapabilities(id: RecipientId): RecipientRecord.Capabilities {
    return SignalDatabase.recipients.getCapabilities(id)!!
  }

  private fun remainingIds(job: Job): List<RecipientId> {
    return RetrieveCapabilitiesJobData.ADAPTER.decode(job.serialize()!!).recipientIds.map { RecipientId.from(it) }
  }
}
