package org.thoughtcrime.securesms.service;


import android.content.Context;

import androidx.annotation.NonNull;

import org.signal.core.util.JavaTimeExtensionsKt;
import org.signal.core.util.logging.Log;
import org.thoughtcrime.securesms.jobs.LocalBackupJob;
import org.thoughtcrime.securesms.keyvalue.SignalStore;

import java.time.LocalDateTime;
import java.util.Random;
import java.util.concurrent.TimeUnit;

public class LocalBackupListener extends PersistentAlarmManagerListener {

  private static final String TAG = Log.tag(LocalBackupListener.class);

  private static final int BACKUP_JITTER_WINDOW_SECONDS = Math.toIntExact(TimeUnit.MINUTES.toSeconds(10));

  @Override
  protected boolean shouldScheduleExact() {
    return true;
  }

  @Override
  protected long getNextScheduledExecutionTime(Context context) {
    return SignalStore.settings().getLocalBackupNextTime();
  }

  @Override
  protected long onAlarm(Context context, long scheduledTime) {
    if (!SignalStore.account().isRegistered() || SignalStore.account().isUnauthorizedReceived()) {
      Log.w(TAG, "Skipping scheduled local backup, not registered.");
      return setNextBackupTimeToIntervalFromNow(context);
    }

    if (SignalStore.settings().isBackupEnabled()) {
      LocalBackupJob.enqueue(false);
    }

    if (SignalStore.backup().getNewLocalBackupsEnabled()) {
      LocalBackupJob.enqueueArchive(SignalStore.settings().isBackupEnabled());
    }

    return setNextBackupTimeToIntervalFromNow(context);
  }

  public static void schedule(Context context) {
    if (SignalStore.settings().isBackupEnabled() || SignalStore.backup().getNewLocalBackupsEnabled()) {
      new LocalBackupListener().onReceive(context, getScheduleIntent());
    }
  }

  public static long setNextBackupTimeToIntervalFromNow(@NonNull Context context) {
    LocalDateTime now    = LocalDateTime.now();
    int           hour   = SignalStore.settings().getBackupHour();
    int           minute = SignalStore.settings().getBackupMinute();
    LocalDateTime next   = MessageBackupListener.getNextDailyBackupTimeFromNowWithJitter(now, hour, minute, BACKUP_JITTER_WINDOW_SECONDS, new Random());

    long nextTime = JavaTimeExtensionsKt.toMillis(next);

    SignalStore.settings().setLocalBackupNextTime(nextTime);

    return nextTime;
  }
}
