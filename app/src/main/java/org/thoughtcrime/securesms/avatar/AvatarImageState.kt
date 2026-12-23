/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.avatar

import android.content.Context
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.avatar.fallback.FallbackAvatar
import org.thoughtcrime.securesms.contacts.avatars.ContactPhoto
import org.thoughtcrime.securesms.contacts.avatars.ProfileContactPhoto
import org.thoughtcrime.securesms.contacts.avatars.SystemContactPhoto
import org.thoughtcrime.securesms.recipients.Recipient

/**
 * What [AvatarImage] needs from a recipient to draw it. A recipient update that leaves this equal is ignored.
 *
 * Mirrors the decisions in [org.thoughtcrime.securesms.components.AvatarImageView]; keep the two in step.
 */
internal data class AvatarImageState(
  val recipientId: RecipientId,
  val photo: ContactPhoto?,
  val fallback: FallbackAvatar,
  val shouldBlur: Boolean,
  val shouldHaveAvatar: Boolean,
  val isIndividual: Boolean,
  /** A guess, used until the disk has been checked. */
  val likelyHasFile: Boolean
) {

  /** A photo the recipient already reports on disk is loaded without a check, and falls back if that fails. */
  val needsFileCheck: Boolean
    get() = photo !is SystemContactPhoto && !shouldBlur && if (photo != null) !likelyHasFile else shouldHaveAvatar && isIndividual

  fun content(fileExists: Boolean): AvatarContent {
    return when {
      photo != null && hasFile(fileExists) && !shouldBlur -> AvatarContent.PHOTO
      shouldBlur && shouldHaveAvatar -> AvatarContent.GRADIENT
      else -> AvatarContent.FALLBACK
    }
  }

  fun shouldRedownload(fileExists: Boolean): Boolean {
    return content(fileExists) == AvatarContent.FALLBACK && !shouldBlur && shouldHaveAvatar && !hasFile(fileExists) && isIndividual
  }

  private fun hasFile(fileExists: Boolean): Boolean = fileExists || photo is SystemContactPhoto

  companion object {
    /** For a recipient that hasn't loaded yet. Never reads through to the database. */
    fun resolving(recipient: Recipient): AvatarImageState {
      return AvatarImageState(
        recipientId = recipient.id,
        photo = null,
        fallback = if (recipient.isSelf) recipient.getFallbackAvatar() else FallbackAvatar.Transparent,
        shouldBlur = false,
        shouldHaveAvatar = false,
        isIndividual = false,
        likelyHasFile = false
      )
    }
  }
}

internal enum class AvatarContent {
  PHOTO,
  GRADIENT,
  FALLBACK
}

internal fun Recipient.toAvatarImageState(context: Context, useProfile: Boolean): AvatarImageState {
  if (isResolving) {
    return AvatarImageState.resolving(this)
  }

  val useSelfProfile = isSelf && useProfile
  val photo = if (useSelfProfile) ProfileContactPhoto(this) else contactPhoto
  val fallback = if (useSelfProfile) FallbackAvatar.forTextOrDefault(getDisplayName(context), avatarColor) else getFallbackAvatar()

  return AvatarImageState(
    recipientId = id,
    photo = photo,
    fallback = fallback,
    shouldBlur = shouldBlurAvatar,
    shouldHaveAvatar = hasAvatar,
    isIndividual = isIndividual,
    likelyHasFile = photo !is ProfileContactPhoto || profileAvatarFileDetails.hasFile()
  )
}
