/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.network.service

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.signal.core.models.ServiceId.ACI
import org.signal.libsignal.net.Badge
import org.signal.libsignal.net.FetchedProfile
import org.signal.libsignal.net.Profile
import org.signal.libsignal.net.ProfileCantBeDecodedException
import org.signal.libsignal.net.ProfileNotFoundException
import org.signal.libsignal.net.RequestResult
import org.signal.libsignal.net.RequestUnauthorizedException
import org.signal.libsignal.net.S3UploadForm
import org.signal.libsignal.net.SetProfileException
import org.signal.libsignal.net.TaggedBadges
import org.signal.libsignal.zkgroup.profiles.ProfileKey
import org.signal.libsignal.zkgroup.profiles.ProfileKeyVersion
import org.signal.network.api.CdnApi
import org.signal.network.api.ProfileApiV2
import org.signal.network.service.ProfileServiceV2.AvatarAction
import org.signal.network.service.ProfileServiceV2.ProfileFields
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

class ProfileServiceV2Test {

  companion object {
    private const val CDN = "https://cdn.example.org"
    private const val EXISTING_AVATAR_PATH = "profiles/existing"

    private val ACI_SELF = ACI.from(UUID.fromString("11111111-1111-1111-1111-111111111111"))
    private val EXISTING_HASH = byteArrayOf(1, 2, 3)
    private val NEW_HASH = byteArrayOf(4, 5, 6)
    private val ACCESS_KEY = ByteArray(16)

    private val FIELDS = ProfileFields(
      givenName = "Given",
      familyName = "Family",
      about = "About",
      aboutEmoji = "",
      phoneNumberSharing = false,
      paymentAddress = null,
      badgeIds = listOf("badge")
    )
  }

  private val ourVersion = mockk<ProfileKeyVersion>()
  private val profileKey = mockk<ProfileKey> {
    every { getProfileKeyVersion(any()) } returns ourVersion
  }

  private val profileApi = mockk<ProfileApiV2>()
  private val cdnApi = mockk<CdnApi>()
  private var now: Duration = 100.days
  private val service = ProfileServiceV2(profileApi, cdnApi, "$CDN/") { now.inWholeMilliseconds }

  private val writtenProfile = slot<Profile>()

  @Before
  fun setUp() {
    coEvery { profileApi.getProfile(any(), any(), any()) } returns RequestResult.Success(existingProfile())
    coEvery { profileApi.setProfile(any(), any(), capture(writtenProfile), any(), any()) } returns RequestResult.Success(NEW_HASH)
  }

  @Test
  fun `getProfile without an access key makes an authenticated request`() = runTest {
    val result = service.getProfile(ACI_SELF, profileKey, etag = null, unidentifiedAccessKey = null).getOrNull()

    assertThat(result).isNotNull()
    coVerify(exactly = 1) { profileApi.getProfile(ACI_SELF, profileKey, null) }
    coVerify(exactly = 0) { profileApi.getProfileUnauthenticated(any(), any(), any(), any()) }
  }

  @Test
  fun `getProfile with an access key only makes an unauthenticated request`() = runTest {
    val profile = existingProfile()
    coEvery { profileApi.getProfileUnauthenticated(any(), any(), any(), any()) } returns RequestResult.Success(profile)

    val result = service.getProfile(ACI_SELF, profileKey, etag = null, unidentifiedAccessKey = ACCESS_KEY).getOrNull()

    assertThat(result).isSameInstanceAs(profile)
    coVerify(exactly = 0) { profileApi.getProfile(any(), any(), any()) }
  }

  @Test
  fun `getProfile falls back to an authenticated request when the access key is rejected`() = runTest {
    val etag = byteArrayOf(7)
    coEvery { profileApi.getProfileUnauthenticated(any(), any(), any(), any()) } returns RequestResult.NonSuccess(RequestUnauthorizedException("unauthorized"))

    val result = service.getProfile(ACI_SELF, profileKey, etag, unidentifiedAccessKey = ACCESS_KEY).getOrNull()

    assertThat(result).isNotNull()
    coVerify(exactly = 1) { profileApi.getProfile(ACI_SELF, profileKey, etag) }
  }

  @Test
  fun `getProfile does not fall back when the unauthenticated request finds no profile`() = runTest {
    coEvery { profileApi.getProfileUnauthenticated(any(), any(), any(), any()) } returns RequestResult.NonSuccess(ProfileNotFoundException("not found"))

    val error = service.getProfile(ACI_SELF, profileKey, etag = null, unidentifiedAccessKey = ACCESS_KEY).leftOrNull()

    assertThat(error).isEqualTo(ProfileError.NotFound)
    coVerify(exactly = 0) { profileApi.getProfile(any(), any(), any()) }
  }

  @Test
  fun `getProfile reports an undecodable profile from the authenticated fallback`() = runTest {
    coEvery { profileApi.getProfileUnauthenticated(any(), any(), any(), any()) } returns RequestResult.NonSuccess(RequestUnauthorizedException("unauthorized"))
    coEvery { profileApi.getProfile(any(), any(), any()) } returns RequestResult.NonSuccess(ProfileCantBeDecodedException("can't decode"))

    val error = service.getProfile(ACI_SELF, profileKey, etag = null, unidentifiedAccessKey = ACCESS_KEY).leftOrNull()

    assertThat(error).isEqualTo(ProfileError.CantBeDecoded)
  }

  @Test
  fun `keeping the avatar writes the existing url and proves the current data hash`() = runTest {
    var seenAvatarUrl: String? = null

    val result = service.setProfile(ACI_SELF, profileKey, FIELDS, overrideVersionConflict = false) { currentAvatarUrl ->
      seenAvatarUrl = currentAvatarUrl
      AvatarAction.Keep
    }.getOrNull()!!

    assertThat(seenAvatarUrl).isEqualTo("$CDN/$EXISTING_AVATAR_PATH")
    assertThat(result.avatarUrl).isEqualTo("$CDN/$EXISTING_AVATAR_PATH")
    assertThat(result.dataHash).isSameInstanceAs(NEW_HASH)
    assertThat(writtenProfile.captured.avatar).isEqualTo("$CDN/$EXISTING_AVATAR_PATH")
    assertThat(writtenProfile.captured.givenName).isEqualTo("Given")
    assertThat(writtenProfile.captured.badgeIds).isEqualTo(listOf("badge"))
    coVerify(exactly = 1) { profileApi.setProfile(ACI_SELF, profileKey, any(), EXISTING_HASH, ourVersion) }
  }

  @Test
  fun `clearing the avatar writes a profile without one`() = runTest {
    val result = service.setProfile(ACI_SELF, profileKey, FIELDS, overrideVersionConflict = false) { AvatarAction.Clear }.getOrNull()!!

    assertThat(result.avatarUrl).isNull()
    assertThat(writtenProfile.captured.avatar).isNull()
  }

  @Test
  fun `uploading an avatar writes the url of the uploaded avatar`() = runTest {
    coEvery { profileApi.getAvatarUploadForm(any(), any()) } returns RequestResult.Success(S3UploadForm("profiles/new", "credential", "acl", "algorithm", "date", "policy", "signature"))
    coEvery { cdnApi.uploadProfileAvatar(any(), any()) } returns RequestResult.Success("profiles/new")

    val result = service.setProfile(ACI_SELF, profileKey, FIELDS, overrideVersionConflict = false) {
      AvatarAction.Upload(ByteArrayInputStream(ByteArray(10)), 10, "image/jpeg")
    }.getOrNull()!!

    assertThat(result.avatarUrl).isEqualTo("$CDN/profiles/new")
    assertThat(writtenProfile.captured.avatar).isEqualTo("$CDN/profiles/new")
  }

  @Test
  fun `a failed avatar upload does not write the profile`() = runTest {
    coEvery { profileApi.getAvatarUploadForm(any(), any()) } returns RequestResult.Success(S3UploadForm("profiles/new", "credential", "acl", "algorithm", "date", "policy", "signature"))
    coEvery { cdnApi.uploadProfileAvatar(any(), any()) } returns RequestResult.RetryableNetworkError(IOException("simulated"))

    val error = service.setProfile(ACI_SELF, profileKey, FIELDS, overrideVersionConflict = false) {
      AvatarAction.Upload(ByteArrayInputStream(ByteArray(10)), 10, "image/jpeg")
    }.leftOrNull()

    assertThat(error).isNotNull().isInstanceOf<ProfileError.NetworkError>()
    coVerify(exactly = 0) { profileApi.setProfile(any(), any(), any(), any(), any()) }
  }

  @Test
  fun `no existing profile means no data hash and no current avatar`() = runTest {
    coEvery { profileApi.getProfile(any(), any(), any()) } returns RequestResult.NonSuccess(ProfileNotFoundException("not found"))
    var seenAvatarUrl: String? = "unset"

    service.setProfile(ACI_SELF, profileKey, FIELDS, overrideVersionConflict = false) { currentAvatarUrl ->
      seenAvatarUrl = currentAvatarUrl
      AvatarAction.Keep
    }.getOrNull()!!

    assertThat(seenAvatarUrl).isNull()
    assertThat(writtenProfile.captured.avatar).isNull()
    coVerify(exactly = 1) { profileApi.setProfile(ACI_SELF, profileKey, any(), null, ourVersion) }
  }

  @Test
  fun `a version conflict is retried against the server's version when overriding`() = runTest {
    val serverVersion = mockk<ProfileKeyVersion>()
    coEvery { profileApi.setProfile(any(), any(), any(), any(), ourVersion) } returns RequestResult.NonSuccess(SetProfileException.ExpectedVersionWriteConflict(serverVersion, "conflict"))
    coEvery { profileApi.setProfile(any(), any(), any(), null, serverVersion) } returns RequestResult.Success(NEW_HASH)

    val result = service.setProfile(ACI_SELF, profileKey, FIELDS, overrideVersionConflict = true) { AvatarAction.Keep }.getOrNull()!!

    assertThat(result.dataHash).isSameInstanceAs(NEW_HASH)
    coVerify(exactly = 1) { profileApi.setProfile(ACI_SELF, profileKey, any(), null, serverVersion) }
  }

  @Test
  fun `a version conflict is reported when not overriding`() = runTest {
    coEvery { profileApi.setProfile(any(), any(), any(), any(), any()) } returns RequestResult.NonSuccess(SetProfileException.ExpectedVersionWriteConflict(null, "conflict"))

    val error = service.setProfile(ACI_SELF, profileKey, FIELDS, overrideVersionConflict = false) { AvatarAction.Keep }.leftOrNull()

    assertThat(error).isEqualTo(ProfileError.VersionConflict)
    coVerify(exactly = 1) { profileApi.setProfile(any(), any(), any(), any(), any()) }
  }

  @Test
  fun `a data conflict is reported`() = runTest {
    coEvery { profileApi.setProfile(any(), any(), any(), any(), any()) } returns RequestResult.NonSuccess(SetProfileException.ExpectedDataWriteConflict("conflict"))

    val error = service.setProfile(ACI_SELF, profileKey, FIELDS, overrideVersionConflict = true) { AvatarAction.Keep }.leftOrNull()

    assertThat(error).isEqualTo(ProfileError.DataConflict)
  }

  @Test
  fun `an unreadable existing profile is written without a data hash`() = runTest {
    coEvery { profileApi.getProfile(any(), any(), any()) } returns RequestResult.NonSuccess(ProfileCantBeDecodedException("can't decode"))

    val result = service.setProfile(ACI_SELF, profileKey, FIELDS, overrideVersionConflict = false) { AvatarAction.Keep }.getOrNull()!!

    assertThat(result.dataHash).isSameInstanceAs(NEW_HASH)
    coVerify(exactly = 1) { profileApi.setProfile(ACI_SELF, profileKey, any(), null, ourVersion) }
  }

  @Test
  fun `a data conflict after an unreadable existing profile is reported as unreadable`() = runTest {
    coEvery { profileApi.getProfile(any(), any(), any()) } returns RequestResult.NonSuccess(ProfileCantBeDecodedException("can't decode"))
    coEvery { profileApi.setProfile(any(), any(), any(), any(), any()) } returns RequestResult.NonSuccess(SetProfileException.ExpectedDataWriteConflict("conflict"))

    val error = service.setProfile(ACI_SELF, profileKey, FIELDS, overrideVersionConflict = true) { AvatarAction.Keep }.leftOrNull()

    assertThat(error).isEqualTo(ProfileError.UnreadableProfile)
  }

  @Test
  fun `a network error fetching the existing profile stops before writing`() = runTest {
    coEvery { profileApi.getProfile(any(), any(), any()) } returns RequestResult.RetryableNetworkError(IOException("simulated"))

    val error = service.setProfile(ACI_SELF, profileKey, FIELDS, overrideVersionConflict = true) { AvatarAction.Keep }.leftOrNull()

    assertThat(error).isNotNull().isInstanceOf<ProfileError.NetworkError>()
    coVerify(exactly = 0) { profileApi.setProfile(any(), any(), any(), any(), any()) }
  }

  @Test
  fun `badges are only fetched once while the cache is fresh`() = runTest {
    val badges = mapOf("badge" to Badge("badge", "donor", "Name", "Description", emptyList(), "svg", emptyList()))
    coEvery { profileApi.getBadges(any()) } returns RequestResult.Success(TaggedBadges(badges, byteArrayOf(9)))

    assertThat(service.getBadges().getOrNull()).isEqualTo(badges)
    assertThat(service.getBadges().getOrNull()).isEqualTo(badges)

    coVerify(exactly = 1) { profileApi.getBadges(null) }
  }

  @Test
  fun `a forced refresh revalidates a fresh cache with its etag`() = runTest {
    val stale = mapOf("badge" to Badge("badge", "donor", "Name", "Description", emptyList(), "svg", emptyList()))
    val fresh = stale + ("new" to Badge("new", "donor", "Name", "Description", emptyList(), "svg", emptyList()))
    val etag = byteArrayOf(9)
    coEvery { profileApi.getBadges(null) } returns RequestResult.Success(TaggedBadges(stale, etag))
    coEvery { profileApi.getBadges(etag) } returns RequestResult.Success(TaggedBadges(fresh, byteArrayOf(10)))

    assertThat(service.getBadges().getOrNull()).isEqualTo(stale)
    now += 11.minutes

    assertThat(service.getBadges(forceRefresh = true).getOrNull()).isEqualTo(fresh)
    assertThat(service.getBadges().getOrNull()).isEqualTo(fresh)
  }

  @Test
  fun `a forced refresh is skipped when the configuration was just fetched`() = runTest {
    val badges = mapOf("badge" to Badge("badge", "donor", "Name", "Description", emptyList(), "svg", emptyList()))
    coEvery { profileApi.getBadges(any()) } returns RequestResult.Success(TaggedBadges(badges, byteArrayOf(9)))

    service.getBadges()
    now += 1.minutes
    service.getBadges(forceRefresh = true)

    coVerify(exactly = 1) { profileApi.getBadges(any()) }
  }

  @Test
  fun `a failed badge fetch with nothing cached is an error`() = runTest {
    coEvery { profileApi.getBadges(any()) } returns RequestResult.RetryableNetworkError(IOException("simulated"))

    assertThat(service.getBadges().leftOrNull()).isNotNull().isInstanceOf<ProfileError.NetworkError>()
  }

  @Test
  fun `a network error revalidating an expired cache returns the stale badges`() = runTest {
    val badges = mapOf("badge" to Badge("badge", "donor", "Name", "Description", emptyList(), "svg", emptyList()))
    val etag = byteArrayOf(9)
    coEvery { profileApi.getBadges(null) } returns RequestResult.Success(TaggedBadges(badges, etag))
    coEvery { profileApi.getBadges(etag) } returns RequestResult.RetryableNetworkError(IOException("simulated"))

    service.getBadges()
    now += 2.days

    assertThat(service.getBadges().getOrNull()).isEqualTo(badges)
    coVerify(exactly = 1) { profileApi.getBadges(etag) }
  }

  @Test
  fun `an application error revalidating an expired cache returns the stale badges`() = runTest {
    val badges = mapOf("badge" to Badge("badge", "donor", "Name", "Description", emptyList(), "svg", emptyList()))
    val etag = byteArrayOf(9)
    coEvery { profileApi.getBadges(null) } returns RequestResult.Success(TaggedBadges(badges, etag))
    coEvery { profileApi.getBadges(etag) } returns RequestResult.ApplicationError(IllegalStateException("simulated"))

    service.getBadges()
    now += 2.days

    assertThat(service.getBadges().getOrNull()).isEqualTo(badges)
  }

  @Test
  fun `an unchanged configuration keeps the cached badges and restarts the cache lifespan`() = runTest {
    val badges = mapOf("badge" to Badge("badge", "donor", "Name", "Description", emptyList(), "svg", emptyList()))
    val etag = byteArrayOf(9)
    coEvery { profileApi.getBadges(null) } returns RequestResult.Success(TaggedBadges(badges, etag))
    coEvery { profileApi.getBadges(etag) } returns RequestResult.Success(null)

    service.getBadges()
    now += 2.days

    assertThat(service.getBadges().getOrNull()).isEqualTo(badges)
    now += 1.minutes
    assertThat(service.getBadges().getOrNull()).isEqualTo(badges)

    coVerify(exactly = 1) { profileApi.getBadges(null) }
    coVerify(exactly = 1) { profileApi.getBadges(etag) }
  }

  private fun existingProfile(): FetchedProfile {
    val profile = Profile(
      givenName = "Old",
      familyName = "",
      about = "",
      aboutEmoji = "",
      avatar = "$CDN/$EXISTING_AVATAR_PATH",
      phoneNumberSharing = false,
      paymentAddress = null,
      badgeIds = emptyList()
    )

    return mockk {
      every { this@mockk.profile } returns profile
      every { v2DataHash } returns EXISTING_HASH
    }
  }
}
