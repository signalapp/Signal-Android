/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.glide.compose

import android.app.Application
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEqualTo
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.RequestManager
import com.bumptech.glide.load.Option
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

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "mdpi")
class GlideImageSizingTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  private val requestManager = mockk<RequestManager>(relaxed = true)
  private val builder = mockk<RequestBuilder<Drawable>>(relaxed = true)
  private val target = slot<Target<Drawable>>()

  @Before
  fun setUp() {
    mockkStatic(Glide::class)
    every { Glide.with(any<Context>()) } returns requestManager
    every { requestManager.load(any<Any>()) } returns builder
    every { builder.fallback(any<Drawable>()) } returns builder
    every { builder.error(any<Drawable>()) } returns builder
    every { builder.diskCacheStrategy(any()) } returns builder
    every { builder.set(any<Option<Boolean>>(), any()) } returns builder
    every { builder.skipMemoryCache(any()) } returns builder
    every { builder.addListener(any()) } returns builder
    every { builder.fitCenter() } returns builder
    every { builder.centerInside() } returns builder
    every { builder.centerCrop() } returns builder
    every { builder.circleCrop() } returns builder
    every { builder.override(any(), any()) } returns builder
    every { builder.into(capture(target)) } answers { firstArg() }
  }

  @After
  fun tearDown() {
    unmockkStatic(Glide::class)
  }

  private fun settle() {
    composeTestRule.waitForIdle()
    composeTestRule.mainClock.advanceTimeBy(500)
    composeTestRule.waitForIdle()
  }

  @Test
  fun `image cropped into a fixed box when drawn loads as that crop`() {
    composeTestRule.setContent {
      GlideImage(model = "model", modifier = Modifier.size(40.dp, 30.dp))
    }
    composeTestRule.waitForIdle()

    verify(exactly = 1) { builder.centerCrop() }
    verify(exactly = 1) { builder.override(40, 30) }
  }

  @Test
  fun `image drawn to fit loads within its box without being scaled up`() {
    composeTestRule.setContent {
      GlideImage(model = "model", contentScale = ContentScale.Fit, modifier = Modifier.size(40.dp, 30.dp))
    }
    composeTestRule.waitForIdle()

    verify(exactly = 1) { builder.centerInside() }
    verify(exactly = 1) { builder.override(40, 30) }
  }

  @Test
  fun `crop without a fixed box loads at the size of the source`() {
    composeTestRule.setContent {
      Box(modifier = Modifier.size(100.dp)) {
        GlideImage(model = "model", scaleType = GlideImageScaleType.CENTER_CROP)
      }
    }
    composeTestRule.waitForIdle()

    verify(exactly = 1) { builder.centerCrop() }
    verify(exactly = 1) { builder.override(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL) }
  }

  @Test
  fun `image stretched when drawn loads at the size of the source`() {
    composeTestRule.setContent {
      GlideImage(model = "model", contentScale = ContentScale.FillBounds, modifier = Modifier.size(40.dp))
    }
    composeTestRule.waitForIdle()

    verify(exactly = 1) { builder.fitCenter() }
    verify(exactly = 1) { builder.override(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL) }
  }

  @Test
  fun `animated image loads at the size of the source`() {
    composeTestRule.setContent {
      GlideImage(model = "model", enableApngAnimation = true, contentScale = ContentScale.Fit, modifier = Modifier.size(40.dp))
    }
    composeTestRule.waitForIdle()

    verify(exactly = 1) { builder.override(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL) }
  }

  @Test
  fun `finding out the size does not recompose the caller or load twice`() {
    var compositions = 0

    composeTestRule.setContent {
      SideEffect { compositions++ }
      GlideImage(model = "model", modifier = Modifier.size(40.dp))
    }
    composeTestRule.waitForIdle()

    assertThat(compositions).isEqualTo(1)
    verify(exactly = 1) { builder.into(any<Target<Drawable>>()) }
  }

  @Test
  fun `a box that shrinks keeps the image it has`() {
    var side by mutableStateOf(40.dp)

    composeTestRule.setContent {
      GlideImage(model = "model", contentScale = ContentScale.Fit, modifier = Modifier.size(side))
    }
    composeTestRule.waitForIdle()
    composeTestRule.runOnIdle { target.captured.onResourceReady(ColorDrawable(0), null) }

    side = 20.dp
    settle()

    verify(exactly = 1) { builder.into(any<Target<Drawable>>()) }
    verify(exactly = 0) { requestManager.clear(any<Target<*>>()) }
  }

  @Test
  fun `a box that grows loads again once it settles and keeps the image until then`() {
    var side by mutableStateOf(40.dp)

    composeTestRule.setContent {
      Box(modifier = Modifier.testTag("parent")) {
        GlideImage(model = "model", contentScale = ContentScale.Fit, modifier = Modifier.size(side))
      }
    }
    composeTestRule.waitForIdle()
    val first = target.captured
    composeTestRule.runOnIdle { first.onResourceReady(ColorDrawable(0), null) }

    side = 50.dp
    composeTestRule.waitForIdle()
    side = 60.dp
    composeTestRule.waitForIdle()

    verify(exactly = 1) { builder.into(any<Target<Drawable>>()) }

    settle()

    verify(exactly = 2) { builder.into(any<Target<Drawable>>()) }
    verify(exactly = 1) { builder.override(60, 60) }
    verify(exactly = 0) { builder.override(50, 50) }
    verify(exactly = 0) { requestManager.clear(first) }
    composeTestRule.onNodeWithTag("parent").assertWidthIsEqualTo(60.dp)

    composeTestRule.runOnIdle { target.captured.onResourceReady(ColorDrawable(0), null) }
    verify(exactly = 1) { requestManager.clear(first) }
  }

  @Test
  fun `a crop loads again for a box of another shape`() {
    var width by mutableStateOf(40.dp)

    composeTestRule.setContent {
      GlideImage(model = "model", scaleType = GlideImageScaleType.CENTER_CROP, modifier = Modifier.size(width, 40.dp))
    }
    composeTestRule.waitForIdle()
    composeTestRule.runOnIdle { target.captured.onResourceReady(ColorDrawable(0), null) }

    width = 20.dp
    settle()

    verify(exactly = 1) { builder.override(20, 40) }
  }

  @Test
  fun `takes no room until it has loaded`() {
    composeTestRule.setContent {
      Box(modifier = Modifier.testTag("parent")) {
        GlideImage(model = "model", modifier = Modifier.size(40.dp))
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("parent").assertWidthIsEqualTo(0.dp).assertHeightIsEqualTo(0.dp)

    composeTestRule.runOnIdle { target.captured.onResourceReady(ColorDrawable(0), null) }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("parent").assertWidthIsEqualTo(40.dp).assertHeightIsEqualTo(40.dp)
  }
}
