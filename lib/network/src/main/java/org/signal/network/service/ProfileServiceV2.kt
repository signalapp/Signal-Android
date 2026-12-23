/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.network.service

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.either
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.signal.core.models.ServiceId.ACI
import org.signal.core.util.logging.Log
import org.signal.libsignal.net.BadRequestError
import org.signal.libsignal.net.Badge
import org.signal.libsignal.net.FetchedProfile
import org.signal.libsignal.net.Profile
import org.signal.libsignal.net.ProfileCantBeDecodedException
import org.signal.libsignal.net.ProfileNotFoundException
import org.signal.libsignal.net.ProfileValidationError
import org.signal.libsignal.net.RequestResult
import org.signal.libsignal.net.RequestUnauthorizedException
import org.signal.libsignal.net.SetProfileException
import org.signal.libsignal.zkgroup.profiles.ProfileKey
import org.signal.libsignal.zkgroup.profiles.ProfileKeyVersion
import org.signal.network.api.CdnApi
import org.signal.network.api.CdnApi.UploadError
import org.signal.network.api.ProfileApiV2
import org.whispersystems.signalservice.api.crypto.ProfileCipherOutputStream
import org.whispersystems.signalservice.internal.push.ProfileAvatarData
import org.whispersystems.signalservice.internal.push.ProfileAvatarUploadAttributes
import org.whispersystems.signalservice.internal.push.http.ProfileCipherOutputStreamFactory
import java.io.IOException
import java.io.InputStream
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.toKotlinDuration

/**
 * Higher-level profile operations that need more than one [ProfileApiV2] call.
 *
 * @param avatarUrlPrefix The CDN url prefix that uploaded avatars live under. Must end in a slash, and must be one of the prefixes given to [ProfileApiV2].
 * @param currentTimeMillis The current time in milliseconds since the epoch.
 */
class ProfileServiceV2 @JvmOverloads constructor(
  private val profileApi: ProfileApiV2,
  private val cdnApi: CdnApi,
  private val avatarUrlPrefix: String,
  private val currentTimeMillis: () -> Long = System::currentTimeMillis
) {

  companion object {
    private val TAG = Log.tag(ProfileServiceV2::class)

    private val BADGE_CACHE_LIFESPAN = 1.days
    private val BADGE_FORCE_REFRESH_MIN_INTERVAL = 10.minutes
  }

  private val badgeMutex = Mutex()
  private var cachedBadges: CachedBadges? = null

  /**
   * Fetches and decrypts a profile. Uses the unauthenticated socket when an [unidentifiedAccessKey] is provided, falling back to an authenticated request
   * if the key is rejected.
   *
   * A successful null result means the profile still matches [etag].
   */
  suspend fun getProfile(aci: ACI, profileKey: ProfileKey, etag: ByteArray?, unidentifiedAccessKey: ByteArray?): Either<ProfileError, FetchedProfile?> = either {
    if (unidentifiedAccessKey == null) {
      return@either fetchProfileAuthenticated(aci, profileKey, etag)
    }

    bind(profileApi.getProfileUnauthenticated(aci, profileKey, etag, unidentifiedAccessKey)) { error ->
      when (error) {
        is ProfileNotFoundException -> {
          raise(ProfileError.NotFound)
        }
        is ProfileCantBeDecodedException -> {
          raise(ProfileError.CantBeDecoded)
        }
        is RequestUnauthorizedException -> {
          Log.i(TAG, "[getProfile] Unidentified access key was rejected. Falling back to an authenticated request.")
          fetchProfileAuthenticated(aci, profileKey, etag)
        }
      }
    }
  }

  /**
   * Writes our own profile. Setting a profile requires proving we know what's currently on the server, so this first fetches our current profile, then uploads
   * a new avatar if needed, and finally writes the profile.
   *
   * @param overrideVersionConflict If true, a write that's rejected because the server has a profile key version we don't know about is retried against
   * whatever version the server reports. That's expected right after we rotate our own profile key, but otherwise means another device changed the key.
   * @param resolveAvatar Decides what to do with the avatar, given the url of the avatar that's currently on our profile, if any.
   */
  suspend fun setProfile(
    aci: ACI,
    profileKey: ProfileKey,
    fields: ProfileFields,
    overrideVersionConflict: Boolean,
    resolveAvatar: (currentAvatarUrl: String?) -> AvatarAction
  ): Either<ProfileError, SetProfileResult> = either {
    val ownProfile: OwnProfile = fetchOwnProfile(aci, profileKey)
    val current: FetchedProfile? = ownProfile.fetched
    val currentAvatarUrl: String? = current?.profile?.avatar?.takeIf { it.isNotEmpty() }

    val avatarUrl: String? = when (val action = resolveAvatar(currentAvatarUrl)) {
      is AvatarAction.Keep -> {
        currentAvatarUrl
      }
      is AvatarAction.Clear -> {
        null
      }
      is AvatarAction.Upload -> {
        avatarUrlPrefix + uploadAvatar(aci, profileKey, action)
      }
    }

    val profile = Profile(
      givenName = fields.givenName,
      familyName = fields.familyName,
      about = fields.about,
      aboutEmoji = fields.aboutEmoji,
      avatar = avatarUrl,
      phoneNumberSharing = fields.phoneNumberSharing,
      paymentAddress = fields.paymentAddress,
      badgeIds = fields.badgeIds
    )

    val ourVersion: ProfileKeyVersion = profileKey.getProfileKeyVersion(aci.libSignalAci)

    val dataHash: ByteArray = bind(profileApi.setProfile(aci, profileKey, profile, current?.v2DataHash, ourVersion)) { error ->
      if (error is SetProfileException.ExpectedVersionWriteConflict && overrideVersionConflict) {
        Log.w(TAG, "[setProfile] The server has a different profile key version than ours. Overriding it.")
        bind(profileApi.setProfile(aci, profileKey, profile, null, error.currentProfileVersion)) { raise(it.toProfileError()) }
      } else if (error is SetProfileException.ExpectedDataWriteConflict && ownProfile.unreadable) {
        Log.w(TAG, "[setProfile] The server has data for our profile that we were unable to read, so we can't prove what we're replacing.")
        raise(ProfileError.UnreadableProfile)
      } else {
        raise(error.toProfileError())
      }
    }

    SetProfileResult(
      avatarUrl = avatarUrl,
      dataHash = dataHash
    )
  }

  /**
   * The full descriptions of every badge, keyed by badge id. Cached in memory for up to a day, after which it's revalidated with an etag.
   * If revalidating fails, the stale configuration is returned.
   *
   * @param forceRefresh If true, the configuration is revalidated now, unless that already happened in the last few minutes. For when a profile has a badge
   * the configuration doesn't know about.
   */
  suspend fun getBadges(forceRefresh: Boolean = false): Either<ProfileError, Map<String, Badge>> = either {
    badgeMutex.withLock {
      val cached = cachedBadges
      val now = currentTimeMillis().milliseconds
      val maxAge = if (forceRefresh) BADGE_FORCE_REFRESH_MIN_INTERVAL else BADGE_CACHE_LIFESPAN

      if (cached != null && now - cached.fetchedAt < maxAge) {
        return@withLock cached.badges
      }

      when (val result = profileApi.getBadges(cached?.etag)) {
        is RequestResult.Success -> {
          val fresh = result.result
          val updated = if (fresh != null) {
            CachedBadges(fresh.badges, fresh.etag, now)
          } else if (cached != null) {
            cached.copy(fetchedAt = now)
          } else {
            raise(ProfileError.ApplicationError(IllegalStateException("No badges returned for a request without an etag!")))
          }

          cachedBadges = updated
          updated.badges
        }
        is RequestResult.NonSuccess -> {
          result.error
        }
        is RequestResult.RetryableNetworkError -> {
          cached?.badges ?: raise(result.toProfileError())
        }
        is RequestResult.ApplicationError -> {
          cached?.badges ?: raise(ProfileError.ApplicationError(result.cause))
        }
      }
    }
  }

  private suspend fun Raise<ProfileError>.fetchProfileAuthenticated(aci: ACI, profileKey: ProfileKey, etag: ByteArray?): FetchedProfile? {
    return bind(profileApi.getProfile(aci, profileKey, etag)) { error ->
      when (error) {
        is ProfileNotFoundException -> {
          raise(ProfileError.NotFound)
        }
        is ProfileCantBeDecodedException -> {
          raise(ProfileError.CantBeDecoded)
        }
      }
    }
  }

  private suspend fun Raise<ProfileError>.fetchOwnProfile(aci: ACI, profileKey: ProfileKey): OwnProfile {
    val fetched: FetchedProfile? = bind(profileApi.getProfile(aci, profileKey, etag = null)) { error ->
      when (error) {
        is ProfileNotFoundException -> {
          Log.i(TAG, "[setProfile] No existing profile for our current profile key.")
          return OwnProfile(fetched = null, unreadable = false)
        }
        is ProfileCantBeDecodedException -> {
          Log.w(TAG, "[setProfile] Unable to read our existing profile.", error)
          return OwnProfile(fetched = null, unreadable = true)
        }
      }
    }

    return OwnProfile(fetched, unreadable = false)
  }

  /**
   * @return The CDN path of the uploaded avatar.
   */
  private suspend fun Raise<ProfileError>.uploadAvatar(aci: ACI, profileKey: ProfileKey, avatar: AvatarAction.Upload): String {
    val form = bind(profileApi.getAvatarUploadForm(aci, profileKey)) { it }

    val attributes = ProfileAvatarUploadAttributes(
      key = form.key,
      credential = form.credential,
      acl = form.acl,
      algorithm = form.algorithm,
      date = form.date,
      policy = form.policy,
      signature = form.signature
    )

    val data = ProfileAvatarData(
      avatar.stream,
      ProfileCipherOutputStream.getCiphertextLength(avatar.length),
      avatar.contentType,
      ProfileCipherOutputStreamFactory(profileKey)
    )

    return bind(cdnApi.uploadProfileAvatar(attributes, data)) { error ->
      val retryAfter = (error as? UploadError.RateLimited)?.retryAfter
      raise(ProfileError.NetworkError(error.toException(), retryAfter))
    }
  }

  /**
   * Unwraps a successful result, raising for the errors every request shares. [onNonSuccess] handles the errors specific to the request.
   */
  private inline fun <T, E : BadRequestError> Raise<ProfileError>.bind(result: RequestResult<T, E>, onNonSuccess: (E) -> T): T {
    return when (result) {
      is RequestResult.Success -> {
        result.result
      }
      is RequestResult.NonSuccess -> {
        onNonSuccess(result.error)
      }
      is RequestResult.RetryableNetworkError -> {
        raise(result.toProfileError())
      }
      is RequestResult.ApplicationError -> {
        raise(ProfileError.ApplicationError(result.cause))
      }
    }
  }

  private fun SetProfileException.toProfileError(): ProfileError {
    return when (this) {
      is SetProfileException.InvalidProfile -> {
        ProfileError.InvalidProfile(profileValidationError)
      }
      is SetProfileException.ExpectedDataWriteConflict -> {
        ProfileError.DataConflict
      }
      is SetProfileException.ExpectedVersionWriteConflict -> {
        ProfileError.VersionConflict
      }
      is SetProfileException.PaymentsForbiddenInRegion -> {
        ProfileError.PaymentsForbiddenInRegion
      }
    }
  }

  private fun RequestResult.RetryableNetworkError.toProfileError(): ProfileError {
    return ProfileError.NetworkError(networkError, retryAfter?.toKotlinDuration())
  }

  /**
   * @param fetched Our current profile, or null if the server has none for this profile key or we're unable to read it.
   * @param unreadable True if the server has a profile for this profile key, but we couldn't read it.
   */
  private class OwnProfile(val fetched: FetchedProfile?, val unreadable: Boolean)

  private data class CachedBadges(val badges: Map<String, Badge>, val etag: ByteArray, val fetchedAt: Duration)

  /**
   * The non-avatar contents of a profile.
   */
  class ProfileFields(
    val givenName: String,
    val familyName: String,
    val about: String,
    val aboutEmoji: String,
    val phoneNumberSharing: Boolean,
    val paymentAddress: ByteArray?,
    val badgeIds: List<String>
  )

  sealed interface AvatarAction {
    /** Leave whatever avatar is currently on the profile. */
    data object Keep : AvatarAction

    /** Remove the avatar from the profile. */
    data object Clear : AvatarAction

    /** Upload a new avatar. The [stream] is plaintext and will be encrypted during upload. */
    class Upload(val stream: InputStream, val length: Long, val contentType: String) : AvatarAction
  }

  /**
   * @param avatarUrl The url of the avatar that's now on the profile, if any.
   * @param dataHash The hash of the encrypted v2 profile that was written.
   */
  class SetProfileResult(
    val avatarUrl: String?,
    val dataHash: ByteArray
  )
}

sealed interface ProfileError {
  data class NetworkError(val exception: IOException, val retryAfter: Duration? = null) : ProfileError

  data class ApplicationError(val exception: Throwable) : ProfileError

  /** The account doesn't exist, or it has no profile for this profile key version. Use [ProfileApiV2.accountExists] to tell the two apart. */
  data object NotFound : ProfileError

  /** The profile couldn't be decrypted, most likely because the profile key is wrong. */
  data object CantBeDecoded : ProfileError

  /** The profile was rejected before upload because a field was too long or the avatar url was invalid. */
  data class InvalidProfile(val validationError: ProfileValidationError) : ProfileError

  /** Another device wrote our profile after we read it. Safe to retry from the top. */
  data object DataConflict : ProfileError

  /** The server has a profile for our profile key that we can't read, so we're unable to prove what we'd be replacing. Retrying won't help. */
  data object UnreadableProfile : ProfileError

  /** The server has a profile key version we don't know about, likely because another device rotated our profile key. */
  data object VersionConflict : ProfileError

  /** Payments aren't allowed in our region. The write can be retried without a payment address. */
  data object PaymentsForbiddenInRegion : ProfileError
}
