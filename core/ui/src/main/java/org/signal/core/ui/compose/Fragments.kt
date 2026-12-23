/*
 * Copyright 2025 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.ui.compose

import android.os.Bundle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.commitNow
import androidx.fragment.compose.AndroidFragment
import androidx.fragment.compose.FragmentState
import androidx.fragment.compose.rememberFragmentState
import org.signal.core.ui.compose.Fragments.Fragment
import org.signal.core.util.logging.Log
import kotlin.random.Random

/**
 * Provides the nearest [FragmentManager] to composables that need to show Fragment-based dialogs.
 * Defaults to null; populated by [ComposeBottomSheetDialogFragment] and similar host fragments.
 */
val LocalFragmentManager = compositionLocalOf<FragmentManager?> { null }

object Fragments {
  private val TAG = Log.tag(Fragments::class)

  /**
   * Wraps an [Fragment], displaying the fragment at runtime or a placeholder in compose previews to avoid rendering errors that occur when
   * using [Fragment] in @Preview composables.
   */
  @Composable
  inline fun <reified T : Fragment> Fragment(
    modifier: Modifier = Modifier,
    fragmentState: FragmentState = rememberFragmentState(),
    arguments: Bundle = Bundle.EMPTY,
    noinline onUpdate: (T) -> Unit = { }
  ) {
    Fragment(clazz = T::class.java, modifier, fragmentState, arguments, onUpdate)
  }

  /**
   * Wraps an [Fragment], displaying the fragment at runtime or a placeholder in compose previews to avoid rendering errors that occur when
   * using [Fragment] in @Preview composables.
   *
   * Also removes the fragment if it leaves composition while the host is only stopped, which [AndroidFragment] leaves behind.
   */
  @Composable
  fun <T : Fragment> Fragment(
    clazz: Class<T>,
    modifier: Modifier = Modifier,
    fragmentState: FragmentState = rememberFragmentState(),
    arguments: Bundle = Bundle.EMPTY,
    onUpdate: (T) -> Unit = { }
  ) {
    if (!LocalInspectionMode.current) {
      val current = remember { FragmentHolder() }

      // Declared ahead of AndroidFragment so that this is disposed after it, once it has saved the fragment's state.
      DisposableEffect(clazz, fragmentState) {
        onDispose {
          val fragment = current.fragment
          current.fragment = null

          if (fragment != null && fragment.isAdded && fragment.activity?.isChangingConfigurations != true) {
            val fragmentManager = fragment.parentFragmentManager

            if (fragmentManager.isStateSaved && !fragmentManager.isDestroyed) {
              Log.w(TAG, "Removing ${clazz.simpleName}, which left composition while state was saved.")
              fragmentManager.commitNow(allowStateLoss = true) { remove(fragment) }
            }
          }
        }
      }

      // AndroidFragment derives its container id from the composite key hash, which movable content resets. Two hosts of
      // the same content would otherwise share an id, and with it a fragment.
      val hostId = rememberSaveable { Random.nextInt() }

      key(hostId) {
        AndroidFragment(clazz = clazz, modifier, fragmentState, arguments) { fragment ->
          current.fragment = fragment
          onUpdate(fragment)
        }
      }
    } else {
      Text(
        text = "[${clazz.simpleName}]",
        style = MaterialTheme.typography.bodyLarge,
        modifier = modifier
          .fillMaxSize()
          .background(Color.Gray)
          .wrapContentSize(Alignment.Center)
      )
    }
  }
}

private class FragmentHolder {
  var fragment: Fragment? = null
}
