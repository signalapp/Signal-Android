/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.thoughtcrime.securesms.testutil.RxPluginsRule

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class ScrollToPositionDelegateTest {

  @get:Rule
  val rxRule = RxPluginsRule()

  private val performedScrolls = mutableListOf<Int>()

  private val recordingStrategy = object : ScrollToPositionDelegate.ScrollStrategy {
    override fun performScroll(recyclerView: RecyclerView, layoutManager: LinearLayoutManager, position: Int, smooth: Boolean) {
      performedScrolls += position
    }
  }

  private lateinit var recyclerView: RecyclerView

  @Before
  fun setUp() {
    val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    recyclerView = RecyclerView(activity).apply {
      layoutManager = LinearLayoutManager(context)
      adapter = FixedHeightAdapter(itemCount = 50)
    }
    activity.setContentView(recyclerView)
    layoutRecycler()
  }

  @Test
  fun `request is performed once when several lists are committed before the next layout`() {
    val delegate = ScrollToPositionDelegate(recyclerView)
    delegate.notifyListCommitted()
    delegate.requestScrollPosition(10, smooth = false, scrollStrategy = recordingStrategy)
    delegate.notifyListCommitted()
    delegate.notifyListCommitted()

    deliverRequestsAndLayout()

    assertThat(performedScrolls).containsExactly(10)
  }

  @Test
  fun `request waits for a list commit that makes its position available`() {
    var isPositionAvailable = false
    val delegate = ScrollToPositionDelegate(recyclerView, canJumpToPosition = { isPositionAvailable })
    delegate.notifyListCommitted()
    delegate.requestScrollPosition(10, smooth = false, scrollStrategy = recordingStrategy)

    deliverRequestsAndLayout()
    assertThat(performedScrolls).isEmpty()

    isPositionAvailable = true
    delegate.notifyListCommitted()
    deliverRequestsAndLayout()

    assertThat(performedScrolls).containsExactly(10)
  }

  @Test
  fun `repeated request for the same position is performed again`() {
    val delegate = ScrollToPositionDelegate(recyclerView)
    delegate.notifyListCommitted()

    delegate.requestScrollPosition(10, smooth = false, scrollStrategy = recordingStrategy)
    deliverRequestsAndLayout()
    delegate.requestScrollPosition(10, smooth = false, scrollStrategy = recordingStrategy)
    deliverRequestsAndLayout()

    assertThat(performedScrolls).containsExactly(10, 10)
  }

  private fun deliverRequestsAndLayout() {
    rxRule.defaultScheduler.triggerActions()
    layoutRecycler()
    shadowOf(Looper.getMainLooper()).idle()
    rxRule.defaultScheduler.triggerActions()
  }

  private fun layoutRecycler() {
    recyclerView.measure(
      View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
    )
    recyclerView.layout(0, 0, 1080, 1920)
  }

  private class FixedHeightAdapter(private val itemCount: Int) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
      return object : RecyclerView.ViewHolder(View(parent.context).apply { layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 100) }) {}
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit

    override fun getItemCount(): Int = itemCount
  }
}
