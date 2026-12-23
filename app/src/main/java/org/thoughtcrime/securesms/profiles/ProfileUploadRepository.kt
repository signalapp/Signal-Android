/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.profiles

import android.content.Context
import androidx.annotation.WorkerThread
import arrow.core.Either
import kotlinx.coroutines.runBlocking
import org.signal.core.models.badges.Badge
import org.signal.core.util.logging.Log
import org.signal.network.service.ProfileError
import org.signal.network.service.ProfileServiceV2.AvatarAction
import org.signal.network.service.ProfileServiceV2.ProfileFields
import org.thoughtcrime.securesms.crypto.ProfileKeyUtil
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobs.RefreshOwnProfileJob
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.net.SignalNetwork
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.util.ProfileUtil
import org.whispersystems.signalservice.api.profiles.AvatarUploadParams
import org.whispersystems.signalservice.api.util.StreamDetails
import org.whispersystems.signalservice.internal.push.PaymentAddress
import org.whispersystems.signalservice.internal.push.exceptions.PaymentsRegionException
import java.io.IOException

/**
 * Uploads our own profile with the profiles v2 endpoints, and updates local state to match.
 */
object ProfileUploadRepository {

  private val TAG = Log.tag(ProfileUploadRepository::class)

  /**
   * Uploads the profile based on all state that's already written to disk. Our avatar is only uploaded if the one on the server isn't the one we have.
   */
  suspend fun uploadFromDisk(context: Context): Either<ProfileError, Unit> {
    val self = Recipient.self()

    return upload(
      context = context,
      profileName = self.profileName,
      about = self.about,
      aboutEmoji = self.aboutEmoji,
      paymentAddress = ProfileUtil.getSelfPaymentsAddressProtobuf(),
      avatar = null,
      badges = self.badges
    )
  }

  /**
   * @param avatar What to do with our avatar. If null, the avatar we have on disk is uploaded unless it's already the one on the server.
   */
  suspend fun upload(
    context: Context,
    profileName: ProfileName,
    about: String?,
    aboutEmoji: String?,
    paymentAddress: PaymentAddress?,
    avatar: AvatarUploadParams?,
    badges: List<Badge>
  ): Either<ProfileError, Unit> {
    val self = Recipient.self()
    val badgeIds = badges.filter { it.visible }.map { it.id }

    Log.d(TAG, "Uploading ${if (profileName.isEmpty) "" else "non-"}empty profile name.")
    Log.d(TAG, "Uploading ${if (about.isNullOrEmpty()) "" else "non-"}empty about.")
    Log.d(TAG, "Uploading ${if (aboutEmoji.isNullOrEmpty()) "" else "non-"}empty emoji.")
    Log.d(TAG, "Uploading ${if (paymentAddress == null) "" else "non-"}empty payments address.")
    Log.d(TAG, "Uploading ${if (badgeIds.isEmpty()) "" else "non-"}empty badge list.")

    val fields = ProfileFields(
      givenName = profileName.givenName,
      familyName = profileName.familyName,
      about = about.orEmpty(),
      aboutEmoji = aboutEmoji.orEmpty(),
      phoneNumberSharing = SignalStore.phoneNumberPrivacy.isPhoneNumberSharingEnabled,
      paymentAddress = paymentAddress?.encode(),
      badgeIds = badgeIds
    )

    var avatarAction: AvatarAction = AvatarAction.Keep
    var avatarFromDisk: StreamDetails? = null

    try {
      val result = SignalNetwork.profileServiceV2.setProfile(
        aci = SignalStore.account.requireAci(),
        profileKey = ProfileKeyUtil.getSelfProfileKey(),
        fields = fields,
        overrideVersionConflict = SignalStore.account.isPrimaryDevice
      ) { currentAvatarUrl ->
        val hasLocalAvatar = AvatarHelper.hasAvatar(context, self.id)

        val wantsAvatarFromDisk = if (avatar == null) {
          hasLocalAvatar && (currentAvatarUrl == null || currentAvatarUrl != self.profileAvatar)
        } else {
          avatar.keepTheSame && avatar.hasAvatar && currentAvatarUrl == null
        }

        if (wantsAvatarFromDisk) {
          avatarFromDisk = AvatarHelper.getSelfProfileAvatarStream(context)
        }

        val diskStream = avatarFromDisk
        val providedStream = avatar?.stream

        avatarAction = if (diskStream != null) {
          AvatarAction.Upload(diskStream.stream, diskStream.length, diskStream.contentType)
        } else if (avatar == null) {
          if (hasLocalAvatar) AvatarAction.Keep else AvatarAction.Clear
        } else if (avatar.keepTheSame) {
          if (avatar.hasAvatar && currentAvatarUrl != null) AvatarAction.Keep else AvatarAction.Clear
        } else if (providedStream != null) {
          AvatarAction.Upload(providedStream.stream, providedStream.length, providedStream.contentType)
        } else {
          AvatarAction.Clear
        }

        Log.d(TAG, "Avatar action: ${avatarAction::class.simpleName}")
        avatarAction
      }

      return result.map { success ->
        SignalStore.registration.hasUploadedProfile = true

        if (avatarAction != AvatarAction.Keep) {
          SignalDatabase.recipients.setProfileAvatar(self.id, success.avatarUrl, false)
        }

        AppDependencies.jobManager.add(RefreshOwnProfileJob())
      }
    } finally {
      avatarFromDisk?.close()
    }
  }

  /**
   * A blocking [upload] for callers that expect the exceptions the v1 upload throws.
   */
  @JvmStatic
  @WorkerThread
  @Throws(IOException::class)
  fun uploadSync(
    context: Context,
    profileName: ProfileName,
    about: String?,
    aboutEmoji: String?,
    paymentAddress: PaymentAddress?,
    avatar: AvatarUploadParams,
    badges: List<Badge>
  ) {
    val result = runBlocking { upload(context, profileName, about, aboutEmoji, paymentAddress, avatar, badges) }

    result.onLeft { error ->
      throw when (error) {
        is ProfileError.NetworkError -> {
          error.exception
        }
        is ProfileError.ApplicationError -> {
          error.exception as? RuntimeException ?: RuntimeException(error.exception)
        }
        is ProfileError.PaymentsForbiddenInRegion -> {
          PaymentsRegionException(403)
        }
        is ProfileError.InvalidProfile -> {
          IOException("Invalid profile: ${error.validationError}")
        }
        is ProfileError.DataConflict,
        is ProfileError.VersionConflict,
        is ProfileError.UnreadableProfile,
        is ProfileError.NotFound,
        is ProfileError.CantBeDecoded -> {
          IOException("Unable to write profile: $error")
        }
      }
    }
  }
}
