/*
 * Copyright 2027 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import android.app.Activity
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.components.ComposeText
import org.thoughtcrime.securesms.components.TypingStatusSender
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.database.DraftTable
import org.thoughtcrime.securesms.database.MessageTestHelper
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.SignalActivityRule

/**
 * Verifies that restoring a draft isn't reported to the other side as typing, while real edits to it still are.
 */
@RunWith(AndroidJUnit4::class)
class DraftTypingIndicatorTest {

  @get:Rule
  val harness = SignalActivityRule(othersCount = 1)

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val typingStatusSender: TypingStatusSender by lazy { AppDependencies.typingStatusSender }
  private var threadId: Long = -1

  @Before
  fun setUp() {
    mockkObject(typingStatusSender)

    val recipientId = harness.others.first()
    SignalDatabase.recipients.setProfileSharing(recipientId, true)
    threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(recipientId))
    MessageTestHelper.insertIncoming(from = recipientId, sentTimeMillis = 1000L, body = "hi", threadId = threadId)
    SignalDatabase.drafts.replaceDrafts(threadId, listOf(DraftTable.Draft(DraftTable.Draft.TEXT, DRAFT)))

    val conversationIntent = ConversationIntents.createBuilder(harness.context, recipientId, -1L).blockingGet().build()
    harness.context.startActivity(
      Intent(harness.context, MainActivity::class.java).apply {
        action = ConversationIntents.ACTION
        putExtras(conversationIntent)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
    )
    awaitRestoredDraft()
  }

  @After
  fun tearDown() {
    instrumentation.runOnMainSync { resumedActivity()?.finish() }
    unmockkObject(typingStatusSender)
  }

  @Test
  fun openingAndRecreatingAConversationWithADraftDoesNotSendTyping() {
    verify(exactly = 0) { typingStatusSender.onTypingStarted(any()) }

    instrumentation.runOnMainSync { resumedActivity()!!.recreate() }
    awaitRestoredDraft()

    verify(exactly = 0) { typingStatusSender.onTypingStarted(any()) }
  }

  @Test
  fun addingToARestoredDraftSendsTyping() {
    instrumentation.runOnMainSync { composeText()!!.append("!") }

    verify(exactly = 1) { typingStatusSender.onTypingStarted(threadId) }
  }

  @Test
  fun deletingFromARestoredDraftDoesNotSendTyping() {
    instrumentation.runOnMainSync { composeText()!!.text!!.apply { delete(length - 1, length) } }

    verify(exactly = 0) { typingStatusSender.onTypingStarted(any()) }
  }

  private fun resumedActivity(): Activity? {
    return ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()
  }

  private fun composeText(): ComposeText? = resumedActivity()?.findViewById(R.id.embedded_text_editor)

  private fun awaitRestoredDraft() {
    val deadline = System.currentTimeMillis() + 20_000
    var restored = false
    while (!restored) {
      check(System.currentTimeMillis() < deadline) { "Timed out waiting for the draft to be restored" }
      Thread.sleep(100)
      instrumentation.runOnMainSync { restored = composeText()?.text?.toString() == DRAFT }
    }

    // After a recreation the text is first restored from view state, so leave time for the draft itself to load.
    Thread.sleep(3_000)
  }

  companion object {
    private const val DRAFT = "unsent draft"
  }
}
