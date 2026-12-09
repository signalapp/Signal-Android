/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.network.api

import org.signal.core.models.ServiceId
import org.signal.libsignal.net.AuthGetProfileError
import org.signal.libsignal.net.AuthProfilesService
import org.signal.libsignal.net.AuthRemoteConfigurationService
import org.signal.libsignal.net.AvatarCdnUrlValidationConfig
import org.signal.libsignal.net.DeviceCapability
import org.signal.libsignal.net.FetchedProfile
import org.signal.libsignal.net.GetProfileKeyCredentialFailure
import org.signal.libsignal.net.Profile
import org.signal.libsignal.net.RequestResult
import org.signal.libsignal.net.S3UploadForm
import org.signal.libsignal.net.SetProfileException
import org.signal.libsignal.net.TaggedBadges
import org.signal.libsignal.net.UnauthGetCapabilitiesFailure
import org.signal.libsignal.net.UnauthGetProfileErrorException
import org.signal.libsignal.net.UnauthProfileAuthorization
import org.signal.libsignal.net.UnauthProfilesService
import org.signal.libsignal.net.UserBasedAuthorization
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.zkgroup.ServerPublicParams
import org.signal.libsignal.zkgroup.profiles.ClientZkProfileOperations
import org.signal.libsignal.zkgroup.profiles.ExpiringProfileKeyCredential
import org.signal.libsignal.zkgroup.profiles.ProfileKey
import org.signal.libsignal.zkgroup.profiles.ProfileKeyVersion
import org.signal.network.util.JsonUtil
import org.signal.network.websocket.WebSocketRequestMessage
import org.signal.network.websocket.post
import org.whispersystems.signalservice.api.websocket.SignalWebSocket
import org.whispersystems.signalservice.internal.push.IdentityCheckRequest
import org.whispersystems.signalservice.internal.push.IdentityCheckResponse
import java.security.SecureRandom

/**
 * Profile endpoints backed by libsignal's profiles v2 services. libsignal handles all profile encryption and decryption.
 *
 * @param avatarCdnUrlPrefixes The CDN url prefixes an avatar is allowed to live under. Each must end in a slash. Profile etags do not account for this list, so
 * stored etags need to be discarded whenever it changes.
 */
class ProfileApiV2(
  private val authWebSocket: SignalWebSocket.AuthenticatedWebSocket,
  private val unauthWebSocket: SignalWebSocket.UnauthenticatedWebSocket,
  private val serverPublicParams: ServerPublicParams,
  avatarCdnUrlPrefixes: List<String>
) {

  companion object {
    const val MAX_IDENTITY_CHECK_BATCH_SIZE = 1000
  }

  private val avatarCdnUrlValidationConfig: AvatarCdnUrlValidationConfig by lazy { AvatarCdnUrlValidationConfig.fromUrlPrefixes(avatarCdnUrlPrefixes) }
  private val clientZkProfileOperations: ClientZkProfileOperations by lazy { ClientZkProfileOperations(serverPublicParams) }

  /**
   * Fetches and decrypts a profile using the authenticated socket.
   *
   * A successful null result means the profile still matches [etag].
   */
  suspend fun getProfile(aci: ServiceId.ACI, profileKey: ProfileKey, etag: ByteArray?): RequestResult<FetchedProfile?, AuthGetProfileError> {
    return authWebSocket.runCatchingWithChatConnection { connection ->
      AuthProfilesService(connection).getProfile(
        aci = aci.libSignalAci,
        profileKey = profileKey,
        etag = etag,
        avatarCdnUrlValidationConfig = avatarCdnUrlValidationConfig
      )
    }
  }

  /**
   * Fetches and decrypts a profile using the unauthenticated socket, authorized with the account's [unidentifiedAccessKey].
   *
   * A successful null result means the profile still matches [etag].
   */
  suspend fun getProfileUnauthenticated(
    aci: ServiceId.ACI,
    profileKey: ProfileKey,
    etag: ByteArray?,
    unidentifiedAccessKey: ByteArray
  ): RequestResult<FetchedProfile?, UnauthGetProfileErrorException> {
    return unauthWebSocket.runCatchingWithChatConnection { connection ->
      UnauthProfilesService(connection).getProfile(
        aci = aci.libSignalAci,
        profileKey = profileKey,
        auth = UnauthProfileAuthorization.AccessKey(unidentifiedAccessKey),
        etag = etag,
        avatarCdnUrlValidationConfig = avatarCdnUrlValidationConfig
      )
    }
  }

  /**
   * Fetches a fresh profile key credential for the account. This is an unauthenticated request.
   */
  suspend fun getProfileKeyCredential(aci: ServiceId.ACI, profileKey: ProfileKey): RequestResult<ExpiringProfileKeyCredential, GetProfileKeyCredentialFailure> {
    return unauthWebSocket.runCatchingWithChatConnection { connection ->
      val requestContext = clientZkProfileOperations.createProfileKeyCredentialRequestContext(SecureRandom(), aci.libSignalAci, profileKey)
      UnauthProfilesService(connection).getProfileKeyCredential(requestContext, serverPublicParams)
    }
  }

  /**
   * Whether an account with the given ACI or PNI exists. This is an unauthenticated request.
   */
  suspend fun accountExists(serviceId: ServiceId): RequestResult<Boolean, Nothing> {
    return unauthWebSocket.runCatchingWithChatConnection { connection ->
      UnauthProfilesService(connection).accountExists(serviceId.libSignalServiceId)
    }
  }

  /**
   * Fetches the capabilities of an account, which aren't part of a v2 profile. This is an unauthenticated request.
   *
   * A missing account is only reported as not found when authorizing with a group send token. With an access key it's reported as unauthorized.
   */
  suspend fun getCapabilities(aci: ServiceId.ACI, auth: UserBasedAuthorization): RequestResult<Set<DeviceCapability>, UnauthGetCapabilitiesFailure> {
    return unauthWebSocket.runCatchingWithChatConnection { connection ->
      UnauthProfilesService(connection).getCapabilities(aci.libSignalAci, auth)
    }
  }

  /**
   * Compares the identity keys we have for other accounts against the ones the server has. Returns the server's key for each account whose key differs
   * from ours. Accounts that match or don't exist are left out. This is an unauthenticated request.
   *
   * POST /v1/profile/identity_check/batch
   *
   * @param identityKeys The keys we currently have. At most [MAX_IDENTITY_CHECK_BATCH_SIZE] entries.
   */
  suspend fun checkIdentityKeys(identityKeys: Map<ServiceId, IdentityKey>): RequestResult<Map<ServiceId, IdentityKey>, Nothing> {
    val body = IdentityCheckRequest(identityKeys.map { (serviceId, identityKey) -> IdentityCheckRequest.ServiceIdFingerprintPair(serviceId, identityKey) })

    return unauthWebSocket.requestResult(
      request = WebSocketRequestMessage.post("/v1/profile/identity_check/batch", body),
      parseSuccess = { response ->
        JsonUtil.fromJson(response.body, IdentityCheckResponse::class.java)
          .serviceIdKeyPairs
          .orEmpty()
          .mapNotNull { pair ->
            val serviceId = pair.serviceId
            val identityKey = pair.identityKey
            if (serviceId != null && identityKey != null) serviceId to identityKey else null
          }
          .toMap()
      },
      mapError = { null }
    )
  }

  /**
   * Fetches a CDN0 upload form for our own avatar. The avatar has to be uploaded before calling [setProfile] with its url.
   */
  suspend fun getAvatarUploadForm(aci: ServiceId.ACI, profileKey: ProfileKey): RequestResult<S3UploadForm, Nothing> {
    return authWebSocket.runCatchingWithChatConnection { connection ->
      AuthProfilesService(connection).getAvatarUploadFormLegacy(aci.libSignalAci, profileKey)
    }
  }

  /**
   * Sets our own profile, writing both a v2 profile and a v1 profile for backwards compatibility.
   *
   * @param expectedCurrentDataHash The [FetchedProfile.v2DataHash] of our current profile. Must be null when writing with a new profile key.
   * @param expectedCurrentProfileKeyVersion The profile key version the server currently has for us, or null if it has none.
   * @return The data hash of the profile that was written.
   */
  suspend fun setProfile(
    aci: ServiceId.ACI,
    profileKey: ProfileKey,
    profile: Profile,
    expectedCurrentDataHash: ByteArray?,
    expectedCurrentProfileKeyVersion: ProfileKeyVersion?
  ): RequestResult<ByteArray, SetProfileException> {
    return authWebSocket.runCatchingWithChatConnection { connection ->
      AuthProfilesService(connection).setProfile(
        aci = aci.libSignalAci,
        profileKey = profileKey,
        profile = profile,
        expectedCurrentDataHash = expectedCurrentDataHash,
        expectedCurrentProfileKeyVersion = expectedCurrentProfileKeyVersion,
        avatarCdnUrlValidationConfig = avatarCdnUrlValidationConfig
      )
    }
  }

  /**
   * Fetches the full descriptions of every badge, keyed by badge id. Profiles only carry badge ids, so this is needed to render them.
   *
   * A successful null result means the configuration still matches [etag].
   */
  suspend fun getBadges(etag: ByteArray?): RequestResult<TaggedBadges?, Nothing> {
    return authWebSocket.runCatchingWithChatConnection { connection ->
      AuthRemoteConfigurationService(connection).getBadges(etag)
    }
  }
}
