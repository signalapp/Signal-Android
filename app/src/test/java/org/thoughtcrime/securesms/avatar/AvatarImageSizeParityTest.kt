/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.avatar

import android.app.Application
import android.view.ViewGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import assertk.assertThat
import assertk.assertions.isCloseTo
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.components.AvatarImageView

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AvatarImageSizeParityTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun `takes up the same space as the view however it is sized`() {
    val cases: List<Pair<String, @Composable (@Composable (Modifier) -> Unit) -> Unit>> = listOf(
      "fixed size" to { avatar -> avatar(Modifier.size(40.dp)) },
      "padded then sized" to { avatar -> avatar(Modifier.padding(top = 8.dp, end = 16.dp).size(40.dp)) },
      "clipped fixed size" to { avatar -> avatar(Modifier.clip(CircleShape).size(28.dp)) },
      "fills a sized parent" to { avatar -> Box(Modifier.size(48.dp)) { avatar(Modifier.fillMaxSize()) } },
      "scaled inside a sized parent" to { avatar -> Box(Modifier.size(48.dp)) { avatar(Modifier.fillMaxSize().scale(0.8f)) } },
      "width with aspect ratio" to { avatar -> avatar(Modifier.width(64.dp).aspectRatio(1f)) },
      "height with aspect ratio" to { avatar -> avatar(Modifier.height(64.dp).aspectRatio(1f)) },
      "not square" to { avatar -> avatar(Modifier.size(width = 80.dp, height = 50.dp)) },
      "unsized in a sized parent" to { avatar -> Box(Modifier.size(72.dp)) { avatar(Modifier) } },
      "bounded width only" to { avatar -> Column(Modifier.size(100.dp)) { avatar(Modifier.widthIn(max = 60.dp).height(30.dp)) } },
      "unbounded width" to { avatar -> Row(Modifier.horizontalScroll(rememberScrollState())) { avatar(Modifier.height(40.dp)) } }
    )

    composeTestRule.setContent {
      CompositionLocalProvider(LocalInspectionMode provides true) {
        Column {
          cases.forEachIndexed { index, (_, case) ->
            Row {
              case { modifier -> ViewAvatar(modifier.testTag("view-$index")) }
              case { modifier -> AvatarImage(recipientId = RecipientId.from(1), modifier = modifier.testTag("compose-$index")) }
            }
          }
        }
      }
    }

    cases.forEachIndexed { index, (name, _) ->
      val view = composeTestRule.onNodeWithTag("view-$index").getUnclippedBoundsInRoot()
      val compose = composeTestRule.onNodeWithTag("compose-$index").getUnclippedBoundsInRoot()

      assertThat((compose.right - compose.left).value, name = "$name width").isCloseTo((view.right - view.left).value, delta = 0.01f)
      assertThat((compose.bottom - compose.top).value, name = "$name height").isCloseTo((view.bottom - view.top).value, delta = 0.01f)
    }
  }

  @Composable
  private fun ViewAvatar(modifier: Modifier) {
    AndroidView(
      factory = { context ->
        AvatarImageView(context).apply {
          layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
      },
      modifier = modifier
    )
  }
}
