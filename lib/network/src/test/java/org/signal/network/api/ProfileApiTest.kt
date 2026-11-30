/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.network.api

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isSameInstanceAs
import assertk.assertions.prop
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.reactivex.rxjava3.core.Single
import org.junit.Test
import org.signal.core.models.ServiceId
import org.signal.libsignal.net.RequestResult
import org.signal.libsignal.zkgroup.profiles.ClientZkProfileOperations
import org.signal.libsignal.zkgroup.profiles.ProfileKey
import org.signal.network.NetworkResult
import org.signal.network.util.JsonUtil
import org.signal.network.websocket.WebsocketResponse
import org.whispersystems.signalservice.api.profiles.AvatarUploadParams
import org.whispersystems.signalservice.api.util.StreamDetails
import org.whispersystems.signalservice.api.websocket.SignalWebSocket
import org.whispersystems.signalservice.internal.push.ProfileAvatarUploadAttributes
import org.whispersystems.signalservice.internal.util.Util
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class ProfileApiTest {

  private val authWebSocket = mockk<SignalWebSocket.AuthenticatedWebSocket>()
  private val cdnApi = mockk<CdnApi>()
  private val api = ProfileApi(authWebSocket, mockk(), cdnApi, mockk<ClientZkProfileOperations>())

  private val aci = ServiceId.ACI.from(UUID.randomUUID())
  private val profileKey = ProfileKey(Util.getSecretBytes(32))

  private val avatarForm = ProfileAvatarUploadAttributes(
    key = "profiles/avatar-key",
    credential = "credential",
    acl = "private",
    algorithm = "AWS4-HMAC-SHA256",
    date = "20261130T000000Z",
    policy = "policy",
    signature = "signature"
  )

  @Test
  fun `setVersionedProfile uploads the avatar with the returned form and returns its key`() {
    respondWithForm()
    coEvery { cdnApi.uploadProfileAvatar(avatarForm, any()) } returns RequestResult.Success("profiles/avatar-key")

    val result = setProfile(newAvatar())

    assertThat(result).isEqualTo(NetworkResult.Success("profiles/avatar-key"))
  }

  @Test
  fun `setVersionedProfile does not contact the CDN when the avatar is unchanged`() {
    respondWithForm()

    val result = setProfile(AvatarUploadParams.unchanged(true))

    assertThat(result).isEqualTo(NetworkResult.Success(null))
    coVerify(exactly = 0) { cdnApi.uploadProfileAvatar(any(), any()) }
  }

  @Test
  fun `setVersionedProfile reports CDN rejections as status code errors`() {
    respondWithForm()

    coEvery { cdnApi.uploadProfileAvatar(any(), any()) } returns RequestResult.NonSuccess(CdnApi.UploadError.TooLarge)
    assertThat(setProfile(newAvatar()))
      .isInstanceOf<NetworkResult.StatusCodeError<String?>>()
      .prop(NetworkResult.StatusCodeError<String?>::code)
      .isEqualTo(413)

    coEvery { cdnApi.uploadProfileAvatar(any(), any()) } returns RequestResult.NonSuccess(CdnApi.UploadError.RateLimited(5.seconds))
    assertThat(setProfile(newAvatar()))
      .isInstanceOf<NetworkResult.StatusCodeError<String?>>()
      .prop(NetworkResult.StatusCodeError<String?>::code)
      .isEqualTo(429)
  }

  @Test
  fun `setVersionedProfile reports CDN network failures as network errors`() {
    respondWithForm()
    val offline = IOException("offline")
    coEvery { cdnApi.uploadProfileAvatar(any(), any()) } returns RequestResult.RetryableNetworkError(offline)

    assertThat(setProfile(newAvatar()))
      .isInstanceOf<NetworkResult.NetworkError<String?>>()
      .prop(NetworkResult.NetworkError<String?>::exception)
      .isSameInstanceAs(offline)
  }

  private fun setProfile(avatar: AvatarUploadParams): NetworkResult<String?> {
    return api.setVersionedProfile(aci, profileKey, "name", "about", "", null, avatar, emptyList(), false)
  }

  private fun newAvatar(): AvatarUploadParams {
    val bytes = "avatar-bytes".toByteArray()
    return AvatarUploadParams.forAvatar(StreamDetails(ByteArrayInputStream(bytes), "image/jpeg", bytes.size.toLong()))
  }

  private fun respondWithForm() {
    every { authWebSocket.request(any(), any<Duration>()) } returns Single.just(WebsocketResponse(200, JsonUtil.toJson(avatarForm), emptyMap<String, String>(), false))
  }
}
