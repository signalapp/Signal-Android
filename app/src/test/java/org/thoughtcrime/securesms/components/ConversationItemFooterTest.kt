/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.components

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.View
import android.view.View.MeasureSpec
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isGreaterThanOrEqualTo
import assertk.assertions.isLessThanOrEqualTo
import io.mockk.every
import io.mockk.mockk
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.signal.core.ui.util.ViewUtil
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.conversation.ConversationItemDisplayMode
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConversationItemFooterTest {

  companion object {
    private const val LONG_DATE = "Gedeeltelijk verzonden, tik voor details"
  }

  private lateinit var footer: ConversationItemFooter
  private lateinit var date: TextView
  private lateinit var timer: View

  @Before
  fun setUp() {
    val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Application>(), R.style.Theme_Signal_DayNight_NoActionBar)

    footer = ConversationItemFooter(context)
    date = footer.findViewById(R.id.footer_date)
    timer = footer.findViewById(R.id.footer_expiration_timer)
  }

  @Test
  fun `Given a date wider than the footer, when I lay out with a timer, then the date stays inside the footer`() {
    date.text = LONG_DATE
    timer.visibility = View.VISIBLE

    val naturalDateWidth = date.paint.measureText(LONG_DATE).toInt()
    val maxWidth = naturalDateWidth - 10

    layoutWithin(maxWidth = maxWidth)

    assertThat(footer.width).isLessThanOrEqualTo(maxWidth)
    assertThat(date.left).isGreaterThanOrEqualTo(0)
    assertThat(timer.left).isEqualTo(date.right + ViewUtil.getRightMargin(date))
    assertThat(footer.width).isEqualTo(timer.right + ViewUtil.getRightMargin(timer))
  }

  @Test
  fun `Given a failed message wider than the footer, when I lay out, then the error wraps without ellipsizing`() {
    val failedRecord = mockk<MessageRecord>(relaxed = true) {
      every { isFailed } returns true
    }

    footer.setMessageRecord(failedRecord, Locale.US, ConversationItemDisplayMode.Standard)

    val naturalDateWidth = date.paint.measureText(date.text.toString()).toInt()
    layoutWithin(maxWidth = naturalDateWidth / 2)

    assertThat(date.lineCount).isGreaterThan(1)
    assertThat(date.layout.getEllipsisCount(date.lineCount - 1)).isEqualTo(0)
    assertThat(date.left).isGreaterThanOrEqualTo(0)
    assertThat(footer.width).isLessThanOrEqualTo(naturalDateWidth / 2)
  }

  @Test
  fun `Given a pinned and starred failed message wider than the footer, when I lay out, then the icons stay inside the footer before the error`() {
    val failedRecord = mockk<MessageRecord>(relaxed = true) {
      every { isFailed } returns true
      every { isStarred } returns true
      every { pinnedUntil } returns Long.MAX_VALUE
    }

    footer.setMessageRecord(failedRecord, Locale.US, ConversationItemDisplayMode.Standard)

    val naturalDateWidth = date.paint.measureText(date.text.toString()).toInt()
    layoutWithin(maxWidth = naturalDateWidth / 2)

    val pinned = footer.findViewById<View>(R.id.footer_pinned)
    val starred = footer.findViewById<View>(R.id.footer_starred)

    assertThat(date.lineCount).isGreaterThan(1)
    assertThat(pinned.left).isGreaterThanOrEqualTo(0)
    assertThat(starred.left).isGreaterThanOrEqualTo(pinned.right)
    assertThat(date.left).isGreaterThanOrEqualTo(starred.right)
    assertThat(footer.width).isLessThanOrEqualTo(naturalDateWidth / 2)
  }

  @Test
  fun `Given a failed disappearing message wider than the footer, when I lay out, then the timer lines up with the last line of the error`() {
    val failedRecord = mockk<MessageRecord>(relaxed = true) {
      every { isFailed } returns true
      every { isOutgoing } returns true
      every { expiresIn } returns 86_400_000L
    }

    footer.setMessageRecord(failedRecord, Locale.US, ConversationItemDisplayMode.Standard)

    val naturalDateWidth = date.paint.measureText(date.text.toString()).toInt()
    layoutWithin(maxWidth = naturalDateWidth / 2)

    val lastLine = footer.findViewById<View>(R.id.footer_last_line)
    val lastLineTop = date.top + date.layout.getLineTop(date.lineCount - 1)
    val lastLineBottom = date.top + date.layout.getLineBottom(date.lineCount - 1)
    val timerCenterY = (timer.top + timer.bottom) / 2

    assertThat(timer.visibility).isEqualTo(View.VISIBLE)
    assertThat(date.lineCount).isGreaterThan(1)
    assertThat(lastLine.bottom).isEqualTo(date.bottom)
    assertThat(timerCenterY).isGreaterThanOrEqualTo(lastLineTop)
    assertThat(timerCenterY).isLessThanOrEqualTo(lastLineBottom)
  }

  @Test
  fun `Given a failed voice note wider than the footer, when I lay out, then the error stays after the duration`() {
    val failedRecord = mockk<MmsMessageRecord>(relaxed = true) {
      every { isFailed } returns true
      every { isMms } returns true
      every { scheduledDate } returns -1L
      every { slideDeck.audioSlide } returns mockk(relaxed = true)
    }

    footer.setMessageRecord(failedRecord, Locale.US, ConversationItemDisplayMode.Standard)
    footer.setAudioDuration(12_000, 0)

    val naturalDateWidth = date.paint.measureText(date.text.toString()).toInt()
    layoutWithin(maxWidth = naturalDateWidth / 2)

    val duration = footer.findViewById<View>(R.id.footer_audio_duration)
    val revealDot = footer.findViewById<View>(R.id.footer_revealed_dot)

    assertThat(duration.visibility).isEqualTo(View.VISIBLE)
    assertThat(date.lineCount).isGreaterThan(1)
    assertThat(date.left).isGreaterThanOrEqualTo(revealDot.right)
    assertThat(revealDot.left).isGreaterThanOrEqualTo(duration.right)
  }

  private fun layoutWithin(maxWidth: Int) {
    footer.measure(
      MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.AT_MOST),
      MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
    )
    footer.layout(0, 0, footer.measuredWidth, footer.measuredHeight)
  }
}
