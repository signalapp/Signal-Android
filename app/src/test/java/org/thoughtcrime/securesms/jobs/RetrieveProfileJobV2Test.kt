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
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isTrue
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.slot
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.signal.libsignal.net.Badge
import org.signal.libsignal.net.FetchedProfile
import org.signal.libsignal.net.Profile
import org.signal.libsignal.net.RequestResult
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.network.api.ProfileApiV2
import org.signal.network.service.ProfileError
import org.signal.network.service.ProfileServiceV2
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.database.RecipientTable.SealedSenderAccessMode
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobmanager.JobManager
import org.thoughtcrime.securesms.jobs.RetrieveProfileJobV2.Mode
import org.thoughtcrime.securesms.jobs.protos.RetrieveProfileJobV2Data
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import java.io.IOException
import java.util.Optional
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class RetrieveProfileJobV2Test {

  companion object {
    private val ETAG = byteArrayOf(1, 2, 3)
  }

  @get:Rule
  val recipients = RecipientTestRule()

  private val enqueuedJobs = mutableListOf<Job>()

  private lateinit var profileApi: ProfileApiV2
  private lateinit var profileService: ProfileServiceV2
  private lateinit var jobManager: JobManager

  @Before
  fun setUp() {
    every { RemoteConfig.profilesV2 } returns true
    every { RemoteConfig.defaultMaxBackoff } returns 1.minutes.inWholeMilliseconds

    profileApi = AppDependencies.profileApiV2
    profileService = AppDependencies.profileServiceV2
    jobManager = AppDependencies.jobManager

    val identities = AppDependencies.protocolStore.aci().identities()
    every { identities.getIdentityRecord(any<Recipient>()) } returns Optional.empty()
    every { jobManager.add(capture(enqueuedJobs)) } returns Unit
    coEvery { profileService.getBadges(any()) } returns emptyMap<String, Badge>().right()
    coEvery { profileApi.getProfileKeyCredential(any(), any()) } returns RequestResult.RetryableNetworkError(IOException("simulated"))
  }

  @Test
  fun `a changed profile is written along with its etag`() {
    val alice = recipients.createRecipient("Alice")
    givenProfile(fetchedProfile(givenName = "Alicia", about = "Hello"))

    val result = run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    assertThat(result.isSuccess).isTrue()
    assertThat(Recipient.resolved(alice).profileName.givenName).isEqualTo("Alicia")
    assertThat(Recipient.resolved(alice).about).isEqualTo("Hello")
    assertThat(SignalDatabase.recipients.getProfileEtags(listOf(alice))[alice]).isNotNull().isEqualTo(ETAG)
  }

  @Test
  fun `unrestricted access without an access key fingerprint is treated as disabled`() {
    val alice = recipients.createRecipient("Alice")
    givenProfile(fetchedProfile(givenName = "Alicia"))

    run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    assertThat(Recipient.resolved(alice).sealedSenderAccessMode).isEqualTo(SealedSenderAccessMode.DISABLED)
  }

  @Test
  fun `the stored etag is sent with the next fetch`() {
    val alice = recipients.createRecipient("Alice")
    givenProfile(fetchedProfile(givenName = "Alice"))
    run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    val sentEtag = slot<ByteArray>()
    coEvery { profileService.getProfile(any(), any(), capture(sentEtag), any()) } returns null.right()

    run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    assertThat(sentEtag.captured).isEqualTo(ETAG)
  }

  @Test
  fun `no etag is sent when resolving an identity key conflict`() {
    val alice = recipients.createRecipient("Alice")
    givenProfile(fetchedProfile(givenName = "Alice"))
    run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    run(RetrieveProfileJobV2(setOf(alice), Mode.FORCE_FULL_REFRESH))

    coVerify(exactly = 2) { profileService.getProfile(any(), any(), isNull(), any()) }
  }

  @Test
  fun `an unchanged profile leaves local state alone and counts as fetched`() {
    val alice = recipients.createRecipient("Alice")
    coEvery { profileService.getProfile(any(), any(), any(), any()) } returns null.right()

    val result = run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    assertThat(result.isSuccess).isTrue()
    assertThat(Recipient.resolved(alice).profileName.givenName).isEqualTo("Alice")
    assertThat(SignalDatabase.recipients.getRecordsForProfileFetch(listOf(alice), 0.minutes, 0.minutes)).isEmpty()
  }

  @Test
  fun `an empty remote name does not overwrite the local name`() {
    val alice = recipients.createRecipient("Alice")
    givenProfile(fetchedProfile(givenName = "", about = "Hello"))

    run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    assertThat(Recipient.resolved(alice).profileName.givenName).isEqualTo("Alice")
    assertThat(Recipient.resolved(alice).about).isEqualTo("Hello")
  }

  @Test
  fun `the etag is not stored when badges could not be resolved`() {
    val alice = recipients.createRecipient("Alice")
    givenProfile(fetchedProfile(givenName = "Alicia", badgeIds = listOf("badge")))
    coEvery { profileService.getBadges(any()) } returns ProfileError.NetworkError(IOException("simulated")).left()

    val result = run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    assertThat(result.isSuccess).isTrue()
    assertThat(Recipient.resolved(alice).profileName.givenName).isEqualTo("Alicia")
    assertThat(SignalDatabase.recipients.getProfileEtags(listOf(alice))).isEmpty()
  }

  @Test
  fun `a new avatar url enqueues an avatar download`() {
    val alice = recipients.createRecipient("Alice")
    givenProfile(fetchedProfile(givenName = "Alice", avatar = "https://cdn.example.org/profiles/abc"))
    val avatarJobs = slot<List<Job>>()
    every { jobManager.addAll(capture(avatarJobs)) } returns Unit

    run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    assertThat(avatarJobs.captured.map { it.factoryKey }).containsExactlyInAnyOrder(RetrieveProfileAvatarJob.KEY)
  }

  @Test
  fun `a missing profile for a missing account marks the recipient unregistered`() {
    val alice = recipients.createRecipient("Alice")
    coEvery { profileService.getProfile(any(), any(), any(), any()) } returns ProfileError.NotFound.left()
    coEvery { profileApi.accountExists(any()) } returns RequestResult.Success(false)

    val result = run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    assertThat(result.isSuccess).isTrue()
    assertThat(Recipient.resolved(alice).isRegistered).isFalse()
  }

  @Test
  fun `a missing profile for an existing account only gets an identity check`() {
    val alice = recipients.createRecipient("Alice")
    coEvery { profileService.getProfile(any(), any(), any(), any()) } returns ProfileError.NotFound.left()
    coEvery { profileApi.accountExists(any()) } returns RequestResult.Success(true)

    val result = run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    assertThat(result.isSuccess).isTrue()
    assertThat(Recipient.resolved(alice).isRegistered).isTrue()
    assertThat(identityCheckJobIds()).containsExactlyInAnyOrder(alice)
  }

  @Test
  fun `a profile that cannot be decoded only gets an identity check`() {
    val alice = recipients.createRecipient("Alice")
    coEvery { profileService.getProfile(any(), any(), any(), any()) } returns ProfileError.CantBeDecoded.left()

    run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    assertThat(identityCheckJobIds()).containsExactlyInAnyOrder(alice)
  }

  @Test
  fun `a profile that cannot be read turns off sealed sender`() {
    val alice = recipients.createRecipient("Alice")
    SignalDatabase.recipients.setSealedSenderAccessMode(alice, SealedSenderAccessMode.ENABLED)
    coEvery { profileService.getProfile(any(), any(), any(), any()) } returns ProfileError.CantBeDecoded.left()

    run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    assertThat(SignalDatabase.recipients.getRecord(alice).sealedSenderAccessMode).isEqualTo(SealedSenderAccessMode.DISABLED)
  }

  @Test
  fun `a profile that cannot be read counts as fetched`() {
    val alice = recipients.createRecipient("Alice")
    coEvery { profileService.getProfile(any(), any(), any(), any()) } returns ProfileError.CantBeDecoded.left()

    run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    val threshold = System.currentTimeMillis().milliseconds - 1.minutes
    assertThat(SignalDatabase.recipients.getRecordsForProfileFetch(setOf(alice), threshold, threshold)).isEmpty()
  }

  @Test
  fun `no identity check is enqueued for a profile that was read`() {
    val alice = recipients.createRecipient("Alice")
    givenProfile(fetchedProfile(givenName = "Alice"))

    run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    assertThat(identityCheckJobIds()).isEmpty()
  }

  @Test
  fun `a recipient without a profile key only gets an identity check and counts as fetched`() {
    val alice = recipients.createRecipient("Alice")
    SignalDatabase.recipients.clearProfileKeyData(alice)

    val result = run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    assertThat(result.isSuccess).isTrue()
    assertThat(identityCheckJobIds()).containsExactlyInAnyOrder(alice)
    coVerify(exactly = 0) { profileService.getProfile(any(), any(), any(), any()) }

    val threshold = System.currentTimeMillis().milliseconds - 1.minutes
    assertThat(SignalDatabase.recipients.getRecordsForProfileFetch(setOf(alice), threshold, threshold)).isEmpty()
  }

  @Test
  fun `a v1 profile job is never enqueued`() {
    val alice = recipients.createRecipient("Alice")
    val bob = recipients.createRecipient("Bob")
    val carol = recipients.createRecipient("Carol")
    val bobAci = Recipient.resolved(bob).requireAci()
    SignalDatabase.recipients.clearProfileKeyData(carol)
    givenProfile(fetchedProfile(givenName = "Alice"))
    coEvery { profileService.getProfile(bobAci, any(), any(), any()) } returns ProfileError.CantBeDecoded.left()

    run(RetrieveProfileJobV2(setOf(alice, bob, carol), Mode.SKIP_DEBOUNCE))

    assertThat(enqueuedJobs.filter { it.factoryKey == RetrieveProfileJob.KEY }).isEmpty()
  }

  @Test
  fun `profiles are still fetched with v2 when profiles v2 is disabled after enqueue`() {
    val alice = recipients.createRecipient("Alice")
    givenProfile(fetchedProfile(givenName = "Alicia"))
    every { RemoteConfig.profilesV2 } returns false

    val result = run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    assertThat(result.isSuccess).isTrue()
    assertThat(Recipient.resolved(alice).profileName.givenName).isEqualTo("Alicia")
  }

  @Test
  fun `a badge missing from the configuration forces a refresh and shows up`() {
    val alice = recipients.createRecipient("Alice")
    givenProfile(fetchedProfile(givenName = "Alicia", badgeIds = listOf("badge")))
    coEvery { profileService.getBadges(true) } returns mapOf("badge" to badge("badge")).right()

    run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    assertThat(Recipient.resolved(alice).badges.map { it.id }).isEqualTo(listOf("badge"))
    assertThat(SignalDatabase.recipients.getProfileEtags(listOf(alice))[alice]).isNotNull().isEqualTo(ETAG)
  }

  @Test
  fun `the etag is not stored when a badge is still missing after a refresh`() {
    val alice = recipients.createRecipient("Alice")
    givenProfile(fetchedProfile(givenName = "Alicia", badgeIds = listOf("badge")))

    val result = run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalDatabase.recipients.getProfileEtags(listOf(alice))).isEmpty()
    coVerify(exactly = 1) { profileService.getBadges(true) }
  }

  @Test
  fun `the configuration is not refreshed when it has every badge`() {
    val alice = recipients.createRecipient("Alice")
    givenProfile(fetchedProfile(givenName = "Alicia", badgeIds = listOf("badge")))
    coEvery { profileService.getBadges(any()) } returns mapOf("badge" to badge("badge")).right()

    run(RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE))

    assertThat(SignalDatabase.recipients.getProfileEtags(listOf(alice))[alice]).isNotNull().isEqualTo(ETAG)
    coVerify(exactly = 0) { profileService.getBadges(true) }
  }

  @Test
  fun `only the recipients that hit a network error are retried`() {
    val alice = recipients.createRecipient("Alice")
    val bob = recipients.createRecipient("Bob")
    val bobAci = Recipient.resolved(bob).requireAci()
    givenProfile(fetchedProfile(givenName = "Alicia"))
    coEvery { profileService.getProfile(bobAci, any(), any(), any()) } returns ProfileError.NetworkError(IOException("simulated")).left()

    val job = RetrieveProfileJobV2(setOf(alice, bob), Mode.SKIP_DEBOUNCE)
    val result = run(job)

    assertThat(result.isRetry).isTrue()
    assertThat(Recipient.resolved(alice).profileName.givenName).isEqualTo("Alicia")
    assertThat(remainingIds(job)).containsExactlyInAnyOrder(bob)
  }

  @Test
  fun `an unexpected error skips the recipient without retrying`() {
    val alice = recipients.createRecipient("Alice")
    coEvery { profileService.getProfile(any(), any(), any(), any()) } returns ProfileError.ApplicationError(IllegalStateException("simulated")).left()

    val job = RetrieveProfileJobV2(setOf(alice), Mode.SKIP_DEBOUNCE)
    val result = run(job)

    assertThat(result.isSuccess).isTrue()
    assertThat(remainingIds(job)).isEmpty()
  }

  @Test
  fun `recently fetched recipients are skipped unless the debounce is skipped`() {
    val alice = recipients.createRecipient("Alice")
    SignalDatabase.recipients.markProfilesFetched(listOf(alice), System.currentTimeMillis())

    val result = run(RetrieveProfileJobV2(setOf(alice), Mode.DEBOUNCED))

    assertThat(result.isSuccess).isTrue()
    coVerify(exactly = 0) { profileService.getProfile(any(), any(), any(), any()) }
    assertThat(capabilitiesJobIds()).isEmpty()
    assertThat(identityCheckJobIds()).isEmpty()
  }

  @Test
  fun `a capabilities fetch is enqueued for every recipient, with or without a profile key`() {
    val alice = recipients.createRecipient("Alice")
    val bob = recipients.createRecipient("Bob")
    SignalDatabase.recipients.clearProfileKeyData(bob)
    givenProfile(fetchedProfile(givenName = "Alice"))

    run(RetrieveProfileJobV2(setOf(alice, bob), Mode.SKIP_DEBOUNCE))

    assertThat(capabilitiesJobIds()).containsExactlyInAnyOrder(alice, bob)
  }

  private fun run(job: RetrieveProfileJobV2): Job.Result {
    job.setContext(ApplicationProvider.getApplicationContext())
    return job.run()
  }

  private fun givenProfile(fetched: FetchedProfile) {
    coEvery { profileService.getProfile(any(), any(), any(), any()) } returns fetched.right()
  }

  private fun fetchedProfile(givenName: String, about: String = "", avatar: String? = null, badgeIds: List<String> = emptyList()): FetchedProfile {
    return FetchedProfile(
      profile = Profile(
        givenName = givenName,
        familyName = "",
        about = about,
        aboutEmoji = "",
        avatar = avatar,
        phoneNumberSharing = false,
        paymentAddress = null,
        badgeIds = badgeIds
      ),
      etag = ETAG,
      v2DataHash = byteArrayOf(9),
      identityKey = IdentityKeyPair.generate().publicKey,
      unidentifiedAccessKeyFingerprint = null,
      unrestrictedUnidentifiedAccess = true
    )
  }

  private fun badge(id: String): Badge {
    return Badge(id, "donor", "Name", "Description", List(6) { "sprite$it.png" }, "svg", emptyList())
  }

  private fun identityCheckJobIds(): List<RecipientId> {
    return enqueuedJobs.filter { it.factoryKey == IdentityCheckJob.KEY }.flatMap { remainingIds(it) }
  }

  private fun capabilitiesJobIds(): List<RecipientId> {
    return enqueuedJobs.filter { it.factoryKey == RetrieveCapabilitiesJob.KEY }.flatMap { remainingIds(it) }
  }

  private fun remainingIds(job: Job): List<RecipientId> {
    return RetrieveProfileJobV2Data.ADAPTER.decode(job.serialize()!!).recipientIds.map { RecipientId.from(it) }
  }
}
