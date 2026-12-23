/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.profiles

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import arrow.core.left
import arrow.core.right
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFailure
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.network.service.ProfileError
import org.signal.network.service.ProfileServiceV2
import org.signal.network.service.ProfileServiceV2.AvatarAction
import org.signal.network.service.ProfileServiceV2.SetProfileResult
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.whispersystems.signalservice.api.profiles.AvatarUploadParams
import org.whispersystems.signalservice.api.util.StreamDetails
import org.whispersystems.signalservice.internal.push.exceptions.PaymentsRegionException
import java.io.ByteArrayInputStream
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class ProfileUploadRepositoryTest {

  companion object {
    private const val SERVER_AVATAR_URL = "https://cdn.example.org/profiles/server"
    private const val UPLOADED_AVATAR_URL = "https://cdn.example.org/profiles/uploaded"
  }

  @get:Rule
  val recipients = RecipientTestRule()

  private val context: Context = ApplicationProvider.getApplicationContext()

  private lateinit var profileService: ProfileServiceV2

  private var serverAvatarUrl: String? = null
  private var resolvedAction: AvatarAction? = null

  @Before
  fun setUp() {
    profileService = AppDependencies.profileServiceV2

    every { recipients.signalStore.phoneNumberPrivacy.isPhoneNumberSharingEnabled } returns false
    every { recipients.signalStore.payments.mobileCoinPaymentsEnabled() } returns false
    Recipient.live(recipients.self).refresh()

    mockkStatic(AvatarHelper::class)
    every { AvatarHelper.hasAvatar(any(), any()) } returns false
    every { AvatarHelper.getSelfProfileAvatarStream(any()) } answers { streamDetails() }

    coEvery { profileService.setProfile(any(), any(), any(), any(), any()) } coAnswers {
      val action = arg<(String?) -> AvatarAction>(4).invoke(serverAvatarUrl)
      resolvedAction = action
      SetProfileResult(avatarUrl = if (action is AvatarAction.Upload) UPLOADED_AVATAR_URL else serverAvatarUrl, dataHash = byteArrayOf(1)).right()
    }
  }

  @After
  fun tearDown() {
    unmockkStatic(AvatarHelper::class)
  }

  @Test
  fun `uploading from disk clears the avatar when we have none locally`() = runTest {
    serverAvatarUrl = SERVER_AVATAR_URL

    ProfileUploadRepository.uploadFromDisk(context)

    assertThat(resolvedAction).isEqualTo(AvatarAction.Clear)
  }

  @Test
  fun `uploading from disk keeps the avatar when the server already has ours`() = runTest {
    every { AvatarHelper.hasAvatar(any(), any()) } returns true
    SignalDatabase.recipients.setProfileAvatar(recipients.self, SERVER_AVATAR_URL, false)
    Recipient.live(recipients.self).refresh()
    serverAvatarUrl = SERVER_AVATAR_URL

    ProfileUploadRepository.uploadFromDisk(context)

    assertThat(resolvedAction).isEqualTo(AvatarAction.Keep)
  }

  @Test
  fun `uploading from disk uploads our avatar when the server has none`() = runTest {
    every { AvatarHelper.hasAvatar(any(), any()) } returns true
    serverAvatarUrl = null

    ProfileUploadRepository.uploadFromDisk(context)

    assertThat(resolvedAction).isNotNull().isInstanceOf<AvatarAction.Upload>()
    assertThat(storedAvatarUrl()).isEqualTo(UPLOADED_AVATAR_URL)
  }

  @Test
  fun `uploading from disk uploads our avatar when the server has a different one`() = runTest {
    every { AvatarHelper.hasAvatar(any(), any()) } returns true
    serverAvatarUrl = SERVER_AVATAR_URL

    ProfileUploadRepository.uploadFromDisk(context)

    assertThat(resolvedAction).isNotNull().isInstanceOf<AvatarAction.Upload>()
  }

  @Test
  fun `a provided avatar is uploaded`() = runTest {
    serverAvatarUrl = SERVER_AVATAR_URL

    upload(AvatarUploadParams.forAvatar(streamDetails()))

    assertThat(resolvedAction).isNotNull().isInstanceOf<AvatarAction.Upload>()
    assertThat(storedAvatarUrl()).isEqualTo(UPLOADED_AVATAR_URL)
  }

  @Test
  fun `removing the avatar clears it`() = runTest {
    serverAvatarUrl = SERVER_AVATAR_URL

    upload(AvatarUploadParams.forAvatar(null))

    assertThat(resolvedAction).isEqualTo(AvatarAction.Clear)
  }

  @Test
  fun `an unchanged avatar is kept when the server has one`() = runTest {
    serverAvatarUrl = SERVER_AVATAR_URL

    upload(AvatarUploadParams.unchanged(true))

    assertThat(resolvedAction).isEqualTo(AvatarAction.Keep)
  }

  @Test
  fun `an unchanged avatar is uploaded from disk when the server lost it`() = runTest {
    serverAvatarUrl = null

    upload(AvatarUploadParams.unchanged(true))

    assertThat(resolvedAction).isNotNull().isInstanceOf<AvatarAction.Upload>()
  }

  @Test
  fun `unchanged with no avatar clears it`() = runTest {
    serverAvatarUrl = SERVER_AVATAR_URL

    upload(AvatarUploadParams.unchanged(false))

    assertThat(resolvedAction).isEqualTo(AvatarAction.Clear)
  }

  @Test
  fun `a successful upload marks the profile as uploaded`() = runTest {
    val result = ProfileUploadRepository.uploadFromDisk(context)

    assertThat(result.isRight()).isTrue()
    verify { recipients.signalStore.registration.hasUploadedProfile = true }
  }

  @Test
  fun `a failed upload is returned and does not mark the profile as uploaded`() = runTest {
    coEvery { profileService.setProfile(any(), any(), any(), any(), any()) } returns ProfileError.DataConflict.left()

    val result = ProfileUploadRepository.uploadFromDisk(context)

    assertThat(result.leftOrNull()).isEqualTo(ProfileError.DataConflict)
    verify(exactly = 0) { recipients.signalStore.registration.hasUploadedProfile = any() }
    assertThat(storedAvatarUrl()).isNull()
  }

  @Test
  fun `the sync upload throws the network exception for a network error`() {
    val exception = IOException("simulated")
    coEvery { profileService.setProfile(any(), any(), any(), any(), any()) } returns ProfileError.NetworkError(exception).left()

    assertThat(runCatching { uploadSync() }).isFailure().isEqualTo(exception)
  }

  @Test
  fun `the sync upload throws a payments exception when payments are forbidden`() {
    coEvery { profileService.setProfile(any(), any(), any(), any(), any()) } returns ProfileError.PaymentsForbiddenInRegion.left()

    assertThat(runCatching { uploadSync() }).isFailure().isInstanceOf<PaymentsRegionException>()
  }

  @Test
  fun `the sync upload throws an io exception for a write conflict`() {
    coEvery { profileService.setProfile(any(), any(), any(), any(), any()) } returns ProfileError.VersionConflict.left()

    assertThat(runCatching { uploadSync() }).isFailure().isInstanceOf<IOException>()
  }

  private fun storedAvatarUrl(): String? {
    return SignalDatabase.recipients.getRecord(recipients.self).signalProfileAvatar
  }

  private suspend fun upload(avatar: AvatarUploadParams) {
    ProfileUploadRepository.upload(context, ProfileName.fromParts("Tester", ""), about = null, aboutEmoji = null, paymentAddress = null, avatar = avatar, badges = emptyList())
  }

  private fun uploadSync() {
    ProfileUploadRepository.uploadSync(context, ProfileName.fromParts("Tester", ""), null, null, null, AvatarUploadParams.unchanged(false), emptyList())
  }

  private fun streamDetails(): StreamDetails {
    return StreamDetails(ByteArrayInputStream(ByteArray(10)), "image/jpeg", 10)
  }
}
