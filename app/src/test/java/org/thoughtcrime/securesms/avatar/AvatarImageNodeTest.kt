/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.avatar

import android.app.Application
import android.content.Context
import android.graphics.drawable.Drawable
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.ReusableContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.RequestManager
import com.bumptech.glide.request.target.Target
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import io.reactivex.rxjava3.subjects.BehaviorSubject
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.contacts.avatars.ProfileContactPhoto
import org.thoughtcrime.securesms.database.RecipientTable
import org.thoughtcrime.securesms.database.model.ProfileAvatarFileDetails
import org.thoughtcrime.securesms.profiles.ProfileName
import org.thoughtcrime.securesms.recipients.LiveRecipient
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.CoroutineDispatcherRule

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AvatarImageNodeTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @get:Rule
  val dispatcherRule = CoroutineDispatcherRule(UnconfinedTestDispatcher())

  private val refetched = mutableListOf<Recipient>()
  private val updates = BehaviorSubject.create<Recipient>()
  private val live = mockk<LiveRecipient>()
  private val requestManager = mockk<RequestManager>(relaxed = true)
  private val requestBuilder = mockk<RequestBuilder<Drawable>>(relaxed = true)

  private var fileExists = false

  @Before
  fun setUp() {
    mockkObject(AvatarImageRepository)
    every { AvatarImageRepository.getLive(any()) } returns live
    coEvery { AvatarImageRepository.hasAvatarFile(any(), any()) } answers { fileExists }
    every { AvatarImageRepository.refetchAvatar(any()) } answers { refetched += firstArg<Recipient>() }
    every { live.observable() } returns updates
    every { live.get() } returns Recipient.UNKNOWN

    mockkStatic(Glide::class)
    every { Glide.with(any<Context>()) } returns requestManager
    every { requestManager.load(any<Any>()) } returns requestBuilder
    every { requestBuilder.diskCacheStrategy(any()) } returns requestBuilder
    every { requestBuilder.downsample(any()) } returns requestBuilder
    every { requestBuilder.transform(any<com.bumptech.glide.load.Transformation<android.graphics.Bitmap>>()) } returns requestBuilder
    every { requestBuilder.dontAnimate() } returns requestBuilder
    every { requestBuilder.addListener(any()) } returns requestBuilder
    every { requestBuilder.into(any<Target<Drawable>>()) } answers { firstArg() }
  }

  @After
  fun tearDown() {
    unmockkStatic(Glide::class)
    unmockkObject(AvatarImageRepository)
  }

  @Test
  fun `recipient without an avatar loads nothing and reports nothing`() {
    setContent(person())

    assertThat(refetched).isEmpty()
    verify(exactly = 0) { requestManager.load(any<Any>()) }
  }

  @Test
  fun `expected avatar that is missing from disk is reported once`() {
    val recipient = person(profileAvatar = "avatar")
    setContent(recipient)

    assertThat(refetched).containsExactly(recipient)
  }

  @Test
  fun `photo on disk is loaded without reporting anything`() {
    fileExists = true
    val recipient = person(profileAvatar = "avatar", hasFile = true)
    setContent(recipient)

    verify(exactly = 1) { requestManager.load(ProfileContactPhoto(recipient) as Any) }
    assertThat(refetched).isEmpty()
  }

  @Test
  fun `photo the recipient says is on disk is loaded without checking the disk`() {
    val recipient = person(profileAvatar = "avatar", hasFile = true)
    setContent(recipient)

    verify(exactly = 1) { requestManager.load(any<Any>()) }
    coVerify(exactly = 0) { AvatarImageRepository.hasAvatarFile(any(), any()) }
  }

  @Test
  fun `photo that fails to load is reported`() {
    val target = slot<Target<Drawable>>()
    every { requestBuilder.into(capture(target)) } answers { firstArg() }

    val recipient = person(profileAvatar = "avatar", hasFile = true)
    setContent(recipient)

    composeTestRule.runOnIdle { target.captured.onLoadFailed(null) }
    composeTestRule.waitForIdle()

    assertThat(refetched).containsExactly(recipient)
  }

  @Test
  fun `live recipient is drawn in preference to the one passed in`() {
    val stale = person()
    val current = person(profileAvatar = "avatar")
    every { live.get() } returns current

    setContent(stale)

    assertThat(refetched).containsExactly(current)
  }

  @Test
  fun `recipient update is picked up`() {
    setContent(person())
    assertThat(refetched).isEmpty()

    val updated = person(profileAvatar = "avatar")
    composeTestRule.runOnIdle { updates.onNext(updated) }
    composeTestRule.waitForIdle()

    assertThat(refetched).containsExactly(updated)
  }

  @Test
  fun `recipient id alone draws from the live recipient`() {
    val recipient = person(profileAvatar = "avatar")
    every { live.get() } returns recipient

    composeTestRule.setContent {
      AvatarImage(recipientId = recipient.id, recipient = null, modifier = Modifier.size(40.dp))
    }
    composeTestRule.waitForIdle()

    assertThat(refetched).containsExactly(recipient)
  }

  @Test
  fun `a reused avatar loads the recipient it was reused for`() {
    val first = person()
    val second = Recipient(
      id = RecipientId.from(2),
      isResolving = false,
      registeredValue = RecipientTable.RegisteredState.REGISTERED,
      profileName = ProfileName.fromParts("Miles", "Morales"),
      profileAvatar = "avatar",
      isProfileSharing = true
    )
    var shown by mutableStateOf(first)

    composeTestRule.setContent {
      ReusableContent(shown.id) {
        AvatarImage(recipientId = shown.id, recipient = shown, modifier = Modifier.size(40.dp))
      }
    }
    composeTestRule.waitForIdle()
    assertThat(refetched).isEmpty()

    shown = second
    composeTestRule.waitForIdle()

    assertThat(refetched).containsExactly(second)
  }

  @Test
  fun `stops observing once it leaves the composition`() {
    var visible by mutableStateOf(true)
    val recipient = person()

    composeTestRule.setContent {
      if (visible) {
        AvatarImage(recipientId = recipient.id, recipient = recipient, modifier = Modifier.size(40.dp))
      }
    }
    composeTestRule.waitForIdle()
    assertThat(updates.hasObservers()).isTrue()

    visible = false
    composeTestRule.waitForIdle()
    assertThat(updates.hasObservers()).isFalse()
  }

  @Test
  fun `content description is exposed and follows changes`() {
    var description by mutableStateOf("First")
    val recipient = person()

    composeTestRule.setContent {
      AvatarImage(recipientId = recipient.id, recipient = recipient, modifier = Modifier.size(40.dp), contentDescription = description)
    }
    composeTestRule.onNodeWithContentDescription("First").assertExists()

    description = "Second"
    composeTestRule.onNodeWithContentDescription("Second").assertExists()
  }

  private fun setContent(recipient: Recipient) {
    composeTestRule.setContent {
      AvatarImage(recipientId = recipient.id, recipient = recipient, modifier = Modifier.size(40.dp))
    }
    composeTestRule.waitForIdle()
  }

  private fun person(profileAvatar: String? = null, hasFile: Boolean = false): Recipient {
    return Recipient(
      id = RecipientId.from(1),
      isResolving = false,
      registeredValue = RecipientTable.RegisteredState.REGISTERED,
      profileName = ProfileName.fromParts("Peter", "Parker"),
      profileAvatar = profileAvatar,
      profileAvatarFileDetails = if (hasFile) ProfileAvatarFileDetails(1, 1) else ProfileAvatarFileDetails.NO_DETAILS,
      isProfileSharing = true
    )
  }
}
