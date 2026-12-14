/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2.items

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.widget.TextView
import androidx.annotation.LayoutRes
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isGreaterThanOrEqualTo
import assertk.assertions.isLessThanOrEqualTo
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.signal.core.util.dp
import org.signal.emoji.EmojiDependenciesRule
import org.signal.emoji.EmojiSource
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.keyvalue.SettingsValues
import org.thoughtcrime.securesms.testutil.MockSignalStoreRule

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V2ConversationItemFooterLayoutTest {

  companion object {
    private const val LONG_ERROR = "Gedeeltelijk verzonden, tik voor details. Gedeeltelijk verzonden, tik voor details. Gedeeltelijk verzonden, tik voor details."
  }

  @get:Rule
  val emoji = EmojiDependenciesRule(ApplicationProvider.getApplicationContext())

  @get:Rule
  val signalStore = MockSignalStoreRule(relaxed = setOf(SettingsValues::class))

  @Before
  fun setUp() {
    EmojiSource.refresh()
  }

  @Test
  fun `Given a pinned and starred text message with a long error, when I lay out, then the footer stays between the start pad and the timer`() {
    assertFooterFits(R.layout.v2_conversation_item_text_only_outgoing)
  }

  @Test
  fun `Given a pinned and starred media message with a long error, when I lay out, then the footer stays between the start pad and the timer`() {
    assertFooterFits(R.layout.v2_conversation_item_media_outgoing)
  }

  private fun assertFooterFits(@LayoutRes layout: Int) {
    val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Application>(), R.style.Theme_Signal_DayNight_NoActionBar)
    val root = LayoutInflater.from(context).inflate(layout, null)

    root.findViewById<TextView>(R.id.conversation_item_body).text = "Hi"

    val date = root.findViewById<TextView>(R.id.conversation_item_footer_date)
    date.maxLines = Int.MAX_VALUE
    date.ellipsize = null
    date.text = LONG_ERROR

    val pinned = root.findViewById<View>(R.id.conversation_item_footer_pinned)
    val starred = root.findViewById<View>(R.id.conversation_item_footer_starred)
    pinned.visibility = View.VISIBLE
    starred.visibility = View.VISIBLE

    root.measure(
      MeasureSpec.makeMeasureSpec(360.dp, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
    )
    root.layout(0, 0, root.measuredWidth, root.measuredHeight)

    val startPad = root.findViewById<View>(R.id.footer_start_pad)
    val timer = root.findViewById<View>(R.id.conversation_item_expiration_timer)

    assertThat(date.lineCount).isGreaterThan(1)
    assertThat(pinned.left).isGreaterThanOrEqualTo(startPad.right)
    assertThat(starred.left).isGreaterThanOrEqualTo(pinned.right)
    assertThat(date.left).isGreaterThanOrEqualTo(starred.right)
    assertThat(date.right).isLessThanOrEqualTo(timer.left)

    val lastLine = root.findViewById<View>(R.id.footer_last_line)
    val lastLineTop = date.top + date.layout.getLineTop(date.lineCount - 1)
    val lastLineBottom = date.top + date.layout.getLineBottom(date.lineCount - 1)

    assertThat(lastLine.bottom).isEqualTo(date.bottom)
    for (icon in listOf(pinned, starred, timer)) {
      assertThat(icon.contentCenterY()).isGreaterThanOrEqualTo(lastLineTop)
      assertThat(icon.contentCenterY()).isLessThanOrEqualTo(lastLineBottom)
    }
  }

  private fun View.contentCenterY(): Int = (top + bottom - paddingBottom) / 2
}
