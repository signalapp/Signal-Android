/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.PendingIntentFlags
import org.signal.core.util.ServiceUtil
import org.signal.core.util.logging.Log
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Schedules local "remind me about this message" notifications.
 *
 * There is no WorkManager in the app, so this uses [AlarmManager] directly: an exact alarm
 * when the platform allows it (SCHEDULE_EXACT_ALARM is already declared for other features),
 * otherwise an inexact allow-while-idle alarm, which can drift by a few minutes.
 *
 * Reminders are persisted in SharedPreferences so they survive process death, and
 * [MessageReminderReceiver] re-arms them after reboot / app update. One reminder per
 * message: scheduling again for the same message replaces the previous one.
 */
object MessageReminderScheduler {

  private val TAG = Log.tag(MessageReminderScheduler::class.java)

  private const val PREFS_NAME = "message_reminders"
  private const val KEY_REMINDERS = "reminders"
  private const val MAX_SNIPPET_LENGTH = 140

  /**
   * Parsed reminders, cached after first load. This object is the only writer of
   * the prefs value, so the cache stays authoritative and schedule/cancel/remove
   * do not re-parse the whole JSON array on the calling (main) thread each time.
   * Guarded by synchronized(this) at every call site below.
   */
  private var cachedReminders: List<Reminder>? = null

  data class Reminder(
    val messageId: Long,
    val threadId: Long,
    val recipientId: String,
    val snippet: String,
    val triggerAtMillis: Long
  )

  fun schedule(
    context: Context,
    messageId: Long,
    threadId: Long,
    recipientId: RecipientId,
    snippet: String,
    triggerAtMillis: Long
  ) {
    val reminder = Reminder(
      messageId = messageId,
      threadId = threadId,
      recipientId = recipientId.serialize(),
      snippet = snippet.trim().take(MAX_SNIPPET_LENGTH),
      triggerAtMillis = triggerAtMillis
    )

    synchronized(this) {
      save(context, upsertReminder(load(context), reminder))
    }
    setAlarm(context, reminder)
    Log.i(TAG, "Scheduled reminder for message $messageId at $triggerAtMillis")
  }

  fun cancel(context: Context, messageId: Long) {
    synchronized(this) {
      save(context, removeReminder(load(context), messageId))
    }
    val alarmManager = ServiceUtil.getAlarmManager(context)
    alarmManager.cancel(pendingIntent(context, messageId, null))
  }

  /** Re-arms every stored reminder. Past-due reminders fire immediately, as missed ones should. */
  fun rescheduleAll(context: Context) {
    val reminders = synchronized(this) { load(context) }
    reminders.forEach { setAlarm(context, it) }
    if (reminders.isNotEmpty()) {
      Log.i(TAG, "Re-armed ${reminders.size} message reminder(s)")
    }
  }

  internal fun remove(context: Context, messageId: Long) {
    synchronized(this) {
      save(context, removeReminder(load(context), messageId))
    }
  }

  /** One reminder per message: scheduling again replaces the previous one. */
  internal fun upsertReminder(reminders: List<Reminder>, reminder: Reminder): List<Reminder> {
    return reminders.filterNot { it.messageId == reminder.messageId } + reminder
  }

  internal fun removeReminder(reminders: List<Reminder>, messageId: Long): List<Reminder> {
    return reminders.filterNot { it.messageId == messageId }
  }

  /** 09:00 local time tomorrow, for the "tomorrow morning" reminder option. */
  internal fun tomorrowMorningMillis(now: LocalDateTime = LocalDateTime.now(), zone: ZoneId = ZoneId.systemDefault()): Long {
    return now
      .plusDays(1)
      .withHour(9)
      .withMinute(0)
      .withSecond(0)
      .withNano(0)
      .atZone(zone)
      .toInstant()
      .toEpochMilli()
  }

  private fun setAlarm(context: Context, reminder: Reminder) {
    val alarmManager = ServiceUtil.getAlarmManager(context)
    val pendingIntent = pendingIntent(context, reminder.messageId, reminder)

    if (Build.VERSION.SDK_INT >= 31 && alarmManager.canScheduleExactAlarms()) {
      alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, reminder.triggerAtMillis, pendingIntent)
    } else {
      alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, reminder.triggerAtMillis, pendingIntent)
    }
  }

  private fun pendingIntent(context: Context, messageId: Long, reminder: Reminder?): PendingIntent {
    val intent = Intent(context, MessageReminderReceiver::class.java).apply {
      action = MessageReminderReceiver.ACTION_FIRE
      // Distinct data per message so PendingIntents for different messages do not collide.
      data = Uri.parse("signal-reminder://message/$messageId")
      if (reminder != null) {
        putExtra(MessageReminderReceiver.EXTRA_MESSAGE_ID, reminder.messageId)
        putExtra(MessageReminderReceiver.EXTRA_THREAD_ID, reminder.threadId)
        putExtra(MessageReminderReceiver.EXTRA_RECIPIENT_ID, reminder.recipientId)
        putExtra(MessageReminderReceiver.EXTRA_SNIPPET, reminder.snippet)
      }
    }

    return PendingIntent.getBroadcast(
      context,
      (messageId % Int.MAX_VALUE).toInt(),
      intent,
      PendingIntentFlags.updateCurrent()
    )
  }

  /** Callers must hold synchronized(this). */
  private fun load(context: Context): List<Reminder> {
    cachedReminders?.let { return it }

    val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_REMINDERS, null)
      ?: return emptyList<Reminder>().also { cachedReminders = it }

    val parsed = try {
      val array = JSONArray(raw)
      List(array.length()) { index ->
        val json = array.getJSONObject(index)
        Reminder(
          messageId = json.getLong("messageId"),
          threadId = json.getLong("threadId"),
          recipientId = json.getString("recipientId"),
          snippet = json.optString("snippet"),
          triggerAtMillis = json.getLong("triggerAtMillis")
        )
      }
    } catch (e: Exception) {
      Log.w(TAG, "Could not parse stored reminders, dropping them", e)
      emptyList()
    }
    cachedReminders = parsed
    return parsed
  }

  /** Callers must hold synchronized(this). */
  private fun save(context: Context, reminders: List<Reminder>) {
    cachedReminders = reminders
    val array = JSONArray()
    reminders.forEach { reminder ->
      array.put(
        JSONObject()
          .put("messageId", reminder.messageId)
          .put("threadId", reminder.threadId)
          .put("recipientId", reminder.recipientId)
          .put("snippet", reminder.snippet)
          .put("triggerAtMillis", reminder.triggerAtMillis)
      )
    }

    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      .edit()
      .putString(KEY_REMINDERS, array.toString())
      .apply()
  }
}
