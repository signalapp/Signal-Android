/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.reminder

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class MessageReminderSchedulerTest {

  private fun reminder(messageId: Long, triggerAtMillis: Long = 1_000L): MessageReminderScheduler.Reminder {
    return MessageReminderScheduler.Reminder(
      messageId = messageId,
      threadId = 10L,
      recipientId = "1",
      snippet = "hello",
      triggerAtMillis = triggerAtMillis
    )
  }

  @Test
  fun `upsertReminder appends a reminder for a new message`() {
    val result = MessageReminderScheduler.upsertReminder(listOf(reminder(1L)), reminder(2L))

    assertThat(result.map { it.messageId }).containsExactly(1L, 2L)
  }

  @Test
  fun `upsertReminder replaces the previous reminder for the same message`() {
    val result = MessageReminderScheduler.upsertReminder(
      listOf(reminder(1L, triggerAtMillis = 1_000L), reminder(2L)),
      reminder(1L, triggerAtMillis = 5_000L)
    )

    assertThat(result.map { it.messageId }).containsExactly(2L, 1L)
    assertThat(result.single { it.messageId == 1L }.triggerAtMillis).isEqualTo(5_000L)
  }

  @Test
  fun `removeReminder drops only the matching message`() {
    val result = MessageReminderScheduler.removeReminder(listOf(reminder(1L), reminder(2L)), 1L)

    assertThat(result.map { it.messageId }).containsExactly(2L)
    assertThat(MessageReminderScheduler.removeReminder(result, 99L).map { it.messageId }).containsExactly(2L)
    assertThat(MessageReminderScheduler.removeReminder(emptyList(), 1L)).isEmpty()
  }

  @Test
  fun `tomorrowMorningMillis is 09-00 local time the next day`() {
    val zone = ZoneId.of("Asia/Jakarta")
    val now = LocalDateTime.of(2026, 12, 12, 19, 26, 42)

    val result = MessageReminderScheduler.tomorrowMorningMillis(now, zone)

    val expected = LocalDateTime.of(2026, 12, 13, 9, 0, 0)
      .atZone(zone)
      .toInstant()
      .toEpochMilli()
    assertThat(result).isEqualTo(expected)
  }

  @Test
  fun `tomorrowMorningMillis rolls over month and year boundaries`() {
    val zone = ZoneId.of("UTC")
    val now = LocalDateTime.of(2026, 12, 31, 23, 59, 59)

    val result = MessageReminderScheduler.tomorrowMorningMillis(now, zone)

    val expected = LocalDateTime.of(2027, 1, 1, 9, 0, 0)
      .atZone(zone)
      .toInstant()
      .toEpochMilli()
    assertThat(result).isEqualTo(expected)
  }
}
