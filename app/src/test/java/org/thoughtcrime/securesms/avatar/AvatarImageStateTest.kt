/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.avatar

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.avatar.fallback.FallbackAvatar
import org.thoughtcrime.securesms.contacts.avatars.GroupRecordContactPhoto
import org.thoughtcrime.securesms.contacts.avatars.ProfileContactPhoto
import org.thoughtcrime.securesms.contacts.avatars.SystemContactPhoto
import org.thoughtcrime.securesms.conversation.colors.AvatarColor
import org.thoughtcrime.securesms.database.RecipientTable
import org.thoughtcrime.securesms.database.model.ProfileAvatarFileDetails
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.profiles.ProfileName
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule
import org.thoughtcrime.securesms.testutil.SignalStoreRule
import java.util.Optional

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AvatarImageStateTest {

  @get:Rule
  val dependencies: RuleChain = RuleChain
    .outerRule(MockAppDependenciesRule())
    .around(SignalStoreRule())

  private val context: Context = ApplicationProvider.getApplicationContext()

  @Test
  fun `resolving recipient draws nothing`() {
    val state = Recipient(id = RecipientId.from(1), isResolving = true).toAvatarImageState(context, useProfile = true)

    assertThat(state.fallback).isEqualTo(FallbackAvatar.Transparent)
    assertThat(state.photo).isNull()
    assertThat(state.needsFileCheck).isFalse()
    assertThat(state.content(fileExists = true)).isEqualTo(AvatarContent.FALLBACK)
  }

  @Test
  fun `trusted contact with profile avatar on disk draws the photo`() {
    val state = person(profileAvatar = "avatar", hasFile = true).toAvatarImageState(context, useProfile = true)

    assertThat(state.photo is ProfileContactPhoto).isTrue()
    assertThat(state.likelyHasFile).isTrue()
    assertThat(state.content(fileExists = true)).isEqualTo(AvatarContent.PHOTO)
    assertThat(state.shouldRedownload(fileExists = true)).isFalse()
  }

  @Test
  fun `photo missing from disk falls back and asks for a redownload`() {
    val state = person(profileAvatar = "avatar", hasFile = true).toAvatarImageState(context, useProfile = true)

    assertThat(state.content(fileExists = false)).isEqualTo(AvatarContent.FALLBACK)
    assertThat(state.shouldRedownload(fileExists = false)).isTrue()
  }

  @Test
  fun `profile avatar that was never downloaded falls back and asks for a redownload`() {
    val state = person(profileAvatar = "avatar", hasFile = false).toAvatarImageState(context, useProfile = true)

    assertThat(state.photo).isNull()
    assertThat(state.needsFileCheck).isTrue()
    assertThat(state.content(fileExists = false)).isEqualTo(AvatarContent.FALLBACK)
    assertThat(state.shouldRedownload(fileExists = false)).isTrue()
  }

  @Test
  fun `person without an avatar draws initials and never asks for a redownload`() {
    val state = person().toAvatarImageState(context, useProfile = true)

    assertThat(state.fallback).isEqualTo(FallbackAvatar.Text("PP", AvatarColor.A120))
    assertThat(state.needsFileCheck).isFalse()
    assertThat(state.content(fileExists = false)).isEqualTo(AvatarContent.FALLBACK)
    assertThat(state.shouldRedownload(fileExists = false)).isFalse()
  }

  @Test
  fun `untrusted sender with an avatar draws the gradient`() {
    val state = person(profileAvatar = "avatar", hasFile = true, profileSharing = false).toAvatarImageState(context, useProfile = true)

    assertThat(state.shouldBlur).isTrue()
    assertThat(state.needsFileCheck).isFalse()
    assertThat(state.content(fileExists = true)).isEqualTo(AvatarContent.GRADIENT)
    assertThat(state.shouldRedownload(fileExists = false)).isFalse()
  }

  @Test
  fun `untrusted sender without an avatar draws the fallback`() {
    val state = person(profileSharing = false).toAvatarImageState(context, useProfile = true)

    assertThat(state.shouldBlur).isTrue()
    assertThat(state.content(fileExists = false)).isEqualTo(AvatarContent.FALLBACK)
    assertThat(state.shouldRedownload(fileExists = false)).isFalse()
  }

  @Test
  fun `self with profile draws the profile photo with initials behind it`() {
    val state = person(isSelf = true, profileAvatar = "avatar", hasFile = true).toAvatarImageState(context, useProfile = true)

    assertThat(state.photo is ProfileContactPhoto).isTrue()
    assertThat(state.fallback).isEqualTo(FallbackAvatar.Text("PP", AvatarColor.A120))
    assertThat(state.content(fileExists = true)).isEqualTo(AvatarContent.PHOTO)
  }

  @Test
  fun `self with profile but no avatar file is not loaded optimistically`() {
    val state = person(isSelf = true).toAvatarImageState(context, useProfile = true)

    assertThat(state.photo is ProfileContactPhoto).isTrue()
    assertThat(state.likelyHasFile).isFalse()
    assertThat(state.content(fileExists = false)).isEqualTo(AvatarContent.FALLBACK)
    assertThat(state.shouldRedownload(fileExists = false)).isFalse()
  }

  @Test
  fun `self without profile draws note to self`() {
    val state = person(isSelf = true, profileAvatar = "avatar", hasFile = true).toAvatarImageState(context, useProfile = false)

    assertThat(state.photo).isNull()
    assertThat(state.fallback).isEqualTo(FallbackAvatar.Resource.NoteToSelf(AvatarColor.A120))
    assertThat(state.content(fileExists = true)).isEqualTo(AvatarContent.FALLBACK)
  }

  @Test
  fun `system contact photo is drawn without a file on disk`() {
    val state = Recipient(
      id = RecipientId.from(1),
      isResolving = false,
      registeredValue = RecipientTable.RegisteredState.REGISTERED,
      contactUri = Uri.parse("content://contacts/1"),
      systemContactPhoto = Uri.parse("content://contacts/1/photo"),
      systemContactName = "Peter Parker"
    ).toAvatarImageState(context, useProfile = true)

    assertThat(state.photo is SystemContactPhoto).isTrue()
    assertThat(state.needsFileCheck).isFalse()
    assertThat(state.content(fileExists = false)).isEqualTo(AvatarContent.PHOTO)
  }

  @Test
  fun `group with an avatar draws the photo and never asks for a redownload`() {
    val state = group(avatarId = 5L).toAvatarImageState(context, useProfile = true)

    assertThat(state.photo is GroupRecordContactPhoto).isTrue()
    assertThat(state.content(fileExists = true)).isEqualTo(AvatarContent.PHOTO)
    assertThat(state.content(fileExists = false)).isEqualTo(AvatarContent.FALLBACK)
    assertThat(state.shouldRedownload(fileExists = false)).isFalse()
  }

  @Test
  fun `group without an avatar draws the group icon`() {
    val state = group(avatarId = null).toAvatarImageState(context, useProfile = true)

    assertThat(state.photo).isNull()
    assertThat(state.fallback is FallbackAvatar.Resource.Group).isTrue()
    assertThat(state.needsFileCheck).isFalse()
  }

  @Test
  fun `a change of avatar color changes the state`() {
    val first = person().toAvatarImageState(context, useProfile = true)
    val second = person(avatarColor = AvatarColor.A200).toAvatarImageState(context, useProfile = true)

    assertThat(first == second).isFalse()
  }

  @Test
  fun `a change that does not affect the avatar leaves the state equal`() {
    val first = person(about = "one").toAvatarImageState(context, useProfile = true)
    val second = person(about = "two").toAvatarImageState(context, useProfile = true)

    assertThat(first).isEqualTo(second)
  }

  private fun person(
    isSelf: Boolean = false,
    profileAvatar: String? = null,
    hasFile: Boolean = false,
    profileSharing: Boolean = true,
    avatarColor: AvatarColor = AvatarColor.A120,
    about: String? = null
  ): Recipient {
    return Recipient(
      id = RecipientId.from(1),
      isResolving = false,
      isSelf = isSelf,
      registeredValue = RecipientTable.RegisteredState.REGISTERED,
      profileName = ProfileName.fromParts("Peter", "Parker"),
      profileAvatar = profileAvatar,
      profileAvatarFileDetails = if (hasFile) ProfileAvatarFileDetails(1, 1) else ProfileAvatarFileDetails.NO_DETAILS,
      isProfileSharing = profileSharing,
      avatarColor = avatarColor,
      about = about
    )
  }

  private fun group(avatarId: Long?): Recipient {
    return Recipient(
      id = RecipientId.from(2),
      isResolving = false,
      groupIdValue = GroupId.v2(org.signal.libsignal.zkgroup.groups.GroupMasterKey(ByteArray(32))),
      groupAvatarId = Optional.ofNullable(avatarId),
      isProfileSharing = true,
      groupName = "Avengers",
      avatarColor = AvatarColor.A120
    )
  }
}
