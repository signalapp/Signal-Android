/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components.settings.app.subscription

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.net.Uri
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.ReusableContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import assertk.assertThat
import assertk.assertions.isEqualTo
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.RequestManager
import com.bumptech.glide.load.Transformation
import com.bumptech.glide.request.target.Target
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.badges.Badge
import org.signal.glide.badges.BadgeSpriteTransformation
import org.thoughtcrime.securesms.badges.BadgeImageView

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class BadgeImageTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val requestManager = mockk<RequestManager>(relaxed = true)
  private val requestBuilder = mockk<RequestBuilder<Drawable>>(relaxed = true)
  private val transformation = slot<Transformation<Bitmap>>()

  @Before
  fun setUp() {
    mockkStatic(Glide::class)
    every { Glide.with(any<Context>()) } returns requestManager
    every { requestManager.load(any<Any>()) } returns requestBuilder
    every { requestBuilder.diskCacheStrategy(any()) } returns requestBuilder
    every { requestBuilder.downsample(any()) } returns requestBuilder
    every { requestBuilder.transform(capture(transformation)) } returns requestBuilder
    every { requestBuilder.addListener(any()) } returns requestBuilder
    every { requestBuilder.into(any<Target<Drawable>>()) } answers { firstArg() }
  }

  @After
  fun tearDown() {
    unmockkStatic(Glide::class)
  }

  @Test
  fun `loads the badge sprite for its size`() {
    val badge = badge()
    composeTestRule.setContent { BadgeImageMedium(badge = badge, modifier = Modifier.size(24.dp)) }
    composeTestRule.waitForIdle()

    verify(exactly = 1) { requestManager.load(badge as Any) }
    assertThat(transformation.captured).isEqualTo(BadgeSpriteTransformation(BadgeSpriteTransformation.Size.MEDIUM, "xxhdpi", false))
  }

  @Test
  fun `loads nothing without a badge`() {
    composeTestRule.setContent { BadgeImageMedium(badge = null, modifier = Modifier.size(24.dp)) }
    composeTestRule.waitForIdle()

    verify(exactly = 0) { requestManager.load(any<Any>()) }
  }

  @Test
  fun `a new badge replaces the old one`() {
    var badge by mutableStateOf(badge(id = "first"))
    composeTestRule.setContent { BadgeImageMedium(badge = badge, modifier = Modifier.size(24.dp)) }
    composeTestRule.waitForIdle()

    val second = badge(id = "second")
    badge = second
    composeTestRule.waitForIdle()

    verify(exactly = 1) { requestManager.load(second as Any) }
    verify(exactly = 1) { requestManager.clear(any<Target<*>>()) }
  }

  @Test
  fun `a reused badge loads the badge it was reused for`() {
    var badge by mutableStateOf(badge(id = "first"))
    composeTestRule.setContent {
      ReusableContent(badge.id) { BadgeImageMedium(badge = badge, modifier = Modifier.size(24.dp)) }
    }
    composeTestRule.waitForIdle()

    val second = badge(id = "second")
    badge = second
    composeTestRule.waitForIdle()

    verify(exactly = 1) { requestManager.load(second as Any) }
  }

  @Test
  fun `takes up the same space as the view`() {
    composeTestRule.setContent {
      Row {
        AndroidView(factory = { BadgeImageView(it, BadgeImageSize.MEDIUM) }, modifier = Modifier.size(24.dp).testTag("view"))
        BadgeImageMedium(badge = null, modifier = Modifier.size(24.dp).testTag("compose"))
      }
    }

    val view = composeTestRule.onNodeWithTag("view").getUnclippedBoundsInRoot()
    val compose = composeTestRule.onNodeWithTag("compose").getUnclippedBoundsInRoot()

    assertThat(compose.right - compose.left).isEqualTo(view.right - view.left)
    assertThat(compose.bottom - compose.top).isEqualTo(view.bottom - view.top)
  }

  private fun badge(id: String = "badge", visible: Boolean = true, expirationTimestamp: Long = 0L): Badge {
    return Badge(
      id = id,
      category = Badge.Category.Donor,
      name = "Badge",
      description = "A badge",
      imageUrl = Uri.EMPTY,
      imageDensity = "xxhdpi",
      expirationTimestamp = expirationTimestamp,
      visible = visible,
      duration = 0L
    )
  }
}
