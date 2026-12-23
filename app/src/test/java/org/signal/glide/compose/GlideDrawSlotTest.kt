/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.glide.compose

import android.app.Application
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import androidx.compose.ui.unit.IntSize
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.RequestManager
import com.bumptech.glide.request.target.Target
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GlideDrawSlotTest {

  private val context: Context = ApplicationProvider.getApplicationContext()
  private val requestManager = mockk<RequestManager>(relaxed = true)
  private val builder = mockk<RequestBuilder<Drawable>>(relaxed = true)
  private val targets = mutableListOf<Target<Drawable>>()

  private var changes = 0
  private val slot = GlideDrawSlot(onChanged = { changes++ })

  @Before
  fun setUp() {
    mockkStatic(Glide::class)
    every { Glide.with(any<Context>()) } returns requestManager
    every { requestManager.load(any<Any>()) } returns builder
    every { requestManager.clear(any<Target<*>>()) } answers { firstArg<Target<*>>().onLoadCleared(null) }
    every { builder.addListener(any()) } returns builder
    every { builder.into(capture(targets)) } answers { firstArg() }
  }

  @After
  fun tearDown() {
    unmockkStatic(Glide::class)
  }

  @Test
  fun `loading again draws nothing until the new load finishes`() {
    val first = ColorDrawable(1)
    load()
    targets[0].onResourceReady(first, null)
    assertThat(slot.drawable).isSameInstanceAs(first)

    load()

    assertThat(slot.drawable).isNull()
    verify(exactly = 1) { requestManager.clear(targets[0]) }
  }

  @Test
  fun `keeping the current image holds on to it until the new load finishes`() {
    val first = ColorDrawable(1)
    val second = ColorDrawable(2)
    load()
    targets[0].onResourceReady(first, null)

    load(keepCurrent = true)

    assertThat(slot.drawable).isSameInstanceAs(first)
    verify(exactly = 0) { requestManager.clear(targets[0]) }

    targets[1].onResourceReady(second, null)

    assertThat(slot.drawable).isSameInstanceAs(second)
    verify(exactly = 1) { requestManager.clear(targets[0]) }
  }

  @Test
  fun `keeping the current image twice over never lets go of what is being drawn`() {
    val first = ColorDrawable(1)
    val third = ColorDrawable(3)
    load()
    targets[0].onResourceReady(first, null)

    load(keepCurrent = true)
    load(keepCurrent = true)

    assertThat(slot.drawable).isSameInstanceAs(first)
    verify(exactly = 0) { requestManager.clear(targets[0]) }
    verify(exactly = 1) { requestManager.clear(targets[1]) }

    targets[2].onResourceReady(third, null)

    assertThat(slot.drawable).isSameInstanceAs(third)
    verify(exactly = 1) { requestManager.clear(targets[0]) }
  }

  @Test
  fun `a failed load lets go of the image that was kept`() {
    load()
    targets[0].onResourceReady(ColorDrawable(1), null)

    load(keepCurrent = true)
    targets[1].onLoadFailed(null)

    assertThat(slot.drawable).isNull()
    assertThat(slot.failed).isTrue()
    verify(exactly = 1) { requestManager.clear(targets[0]) }
  }

  @Test
  fun `clearing lets go of everything without reporting a change`() {
    load()
    targets[0].onResourceReady(ColorDrawable(1), null)
    load(keepCurrent = true)
    val changesBefore = changes

    slot.clear()

    assertThat(slot.drawable).isNull()
    assertThat(slot.hasRequest).isFalse()
    assertThat(changes == changesBefore).isTrue()
    verify(exactly = 1) { requestManager.clear(targets[0]) }
    verify(exactly = 1) { requestManager.clear(targets[1]) }
  }

  private fun load(keepCurrent: Boolean = false) {
    slot.load(context, IntSize(40, 40), keepCurrent) { it.load("model" as Any) }
  }
}
