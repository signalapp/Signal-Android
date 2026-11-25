/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.ui.compose

import android.app.Application
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentContainerView
import androidx.fragment.app.commitNow
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEmpty
import assertk.assertions.isNotSameInstanceAs
import assertk.assertions.isTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FragmentsTest {

  @get:Rule
  val composeTestRule = createEmptyComposeRule()

  private lateinit var controller: ActivityController<HostActivity>

  private val testFragments: List<TestFragment>
    get() = controller.get().supportFragmentManager.fragments.filterIsInstance<TestFragment>()

  @Before
  fun setUp() {
    isFragmentShown = true
    isNestedFragmentShown = true
    movableGeneration = 0
    controller = Robolectric.buildActivity(HostActivity::class.java).setup()
    composeTestRule.waitForIdle()
  }

  @Test
  fun `a fragment that leaves composition while the host is stopped is removed`() {
    assertThat(testFragments).hasSize(1)

    controller.pause().stop()
    isFragmentShown = false
    composeTestRule.waitForIdle()

    assertThat(testFragments).isEmpty()
  }

  @Test
  fun `a fragment that returns to composition after leaving it while the host was stopped is displayed`() {
    val original = testFragments.single()

    controller.pause().stop()
    isFragmentShown = false
    composeTestRule.waitForIdle()

    controller.start().resume()
    isFragmentShown = true
    composeTestRule.waitForIdle()

    assertThat(testFragments).hasSize(1)
    assertThat(testFragments.single()).isNotSameInstanceAs(original)
    assertThat(testFragments.single().requireView().isAttachedToWindow).isTrue()
  }

  @Test
  fun `a fragment is restored when the host is recreated`() {
    controller = controller.recreate()
    composeTestRule.waitForIdle()

    assertThat(testFragments).hasSize(1)
    assertThat(testFragments.single().requireView().isAttachedToWindow).isTrue()
  }

  @Test
  fun `a nested fragment is displayed when its parent returns from the back stack`() {
    val nestedController = Robolectric.buildActivity(NestedHostActivity::class.java).setup()
    val fragmentManager = nestedController.get().supportFragmentManager
    composeTestRule.waitForIdle()

    fragmentManager.beginTransaction()
      .replace(NestedHostActivity.CONTAINER_ID, Fragment())
      .addToBackStack(null)
      .commit()
    fragmentManager.executePendingTransactions()
    composeTestRule.waitForIdle()

    fragmentManager.popBackStackImmediate()
    composeTestRule.waitForIdle()

    val nested = fragmentManager.findFragmentById(NestedHostActivity.CONTAINER_ID)!!
      .childFragmentManager.fragments.filterIsInstance<TestFragment>()
    assertThat(nested).hasSize(1)
    assertThat(nested.single().requireView().isAttachedToWindow).isTrue()
  }

  @Test
  fun `a nested fragment is not left behind when its parent returns from the back stack without it`() {
    val nestedController = Robolectric.buildActivity(NestedHostActivity::class.java).setup()
    val fragmentManager = nestedController.get().supportFragmentManager
    composeTestRule.waitForIdle()

    fragmentManager.beginTransaction()
      .replace(NestedHostActivity.CONTAINER_ID, Fragment())
      .addToBackStack(null)
      .commit()
    fragmentManager.executePendingTransactions()
    composeTestRule.waitForIdle()

    isNestedFragmentShown = false
    fragmentManager.popBackStackImmediate()
    composeTestRule.waitForIdle()

    val nested = fragmentManager.findFragmentById(NestedHostActivity.CONTAINER_ID)!!
      .childFragmentManager.fragments.filterIsInstance<TestFragment>()
    assertThat(nested).isEmpty()
  }

  @Test
  fun `a fragment whose movable content is replaced is not shared with its replacement`() {
    val movableController = Robolectric.buildActivity(MovableHostActivity::class.java).setup()
    val fragmentManager = movableController.get().supportFragmentManager
    composeTestRule.waitForIdle()
    val original = fragmentManager.fragments.filterIsInstance<TestFragment>().single()

    movableGeneration++
    composeTestRule.waitForIdle()

    val replacement = fragmentManager.fragments.filterIsInstance<TestFragment>()
    assertThat(replacement).hasSize(1)
    assertThat(replacement.single()).isNotSameInstanceAs(original)
    assertThat(replacement.single().requireView().isAttachedToWindow).isTrue()

    isFragmentShown = false
    composeTestRule.waitForIdle()

    assertThat(fragmentManager.fragments.filterIsInstance<TestFragment>()).isEmpty()
  }

  class MovableHostActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
      super.onCreate(savedInstanceState)

      setContent {
        val movable = remember(movableGeneration) {
          movableContentOf { Fragments.Fragment<TestFragment>() }
        }

        if (isFragmentShown) {
          movable()
        }
      }
    }
  }

  class HostActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
      super.onCreate(savedInstanceState)

      setContent {
        if (isFragmentShown) {
          Fragments.Fragment<TestFragment>()
        }
      }
    }
  }

  class NestedHostActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
      super.onCreate(savedInstanceState)
      setContentView(FragmentContainerView(this).apply { id = CONTAINER_ID })

      if (savedInstanceState == null) {
        supportFragmentManager.commitNow { replace(CONTAINER_ID, ParentFragment()) }
      }
    }

    companion object {
      val CONTAINER_ID = View.generateViewId()
    }
  }

  class ParentFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
      return ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
          if (isNestedFragmentShown) {
            Fragments.Fragment<TestFragment>()
          }
        }
      }
    }
  }

  class TestFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
      return View(requireContext())
    }
  }

  companion object {
    private var isFragmentShown by mutableStateOf(true)
    private var isNestedFragmentShown by mutableStateOf(true)
    private var movableGeneration by mutableStateOf(0)
  }
}
