package org.thoughtcrime.securesms.service;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import org.signal.core.models.storage.KeepMessagesDuration;
import org.signal.core.util.logging.Log;
import org.thoughtcrime.securesms.database.MessageTable;
import org.thoughtcrime.securesms.database.SignalDatabase;
import org.thoughtcrime.securesms.database.ThreadTable;
import org.thoughtcrime.securesms.dependencies.AppDependencies;
import org.thoughtcrime.securesms.keyvalue.SignalStore;

import java.util.concurrent.TimeUnit;

public class TrimThreadsByDateManager extends TimedEventManager<TrimThreadsByDateManager.TrimEvent> {

  private static final String TAG = Log.tag(TrimThreadsByDateManager.class);

  @VisibleForTesting
  static final long MIN_TRIM_INTERVAL = TimeUnit.HOURS.toMillis(4);

  private final ThreadTable  threadTable;
  private final MessageTable messageTable;

  public TrimThreadsByDateManager(@NonNull Application application) {
    super(application, "TrimThreadsByDateManager");

    threadTable  = SignalDatabase.threads();
    messageTable = SignalDatabase.messages();

    scheduleIfNecessary();
  }

  @Override
  protected @Nullable TrimEvent getNextClosestEvent() {
    KeepMessagesDuration keepMessagesDuration = SignalStore.settings().getKeepMessagesDuration();
    if (keepMessagesDuration == KeepMessagesDuration.FOREVER) {
      return null;
    }

    long    now                  = System.currentTimeMillis();
    long    trimBeforeDate       = now - keepMessagesDuration.getDuration();
    long    lastTrimTime         = SignalStore.misc().getLastTrimByDateTime();
    boolean lastTrimSameDuration = keepMessagesDuration.getId() == SignalStore.misc().getLastTrimByDateDurationId();

    if (messageTable.getMessageCountBeforeDate(trimBeforeDate) > 0) {
      long delay = applyMinimumInterval(0, now, lastTrimTime, lastTrimSameDuration);
      Log.i(TAG, "Messages exist before date, trim in " + delay + "ms");
      return new TrimEvent(delay);
    }

    long timestamp = messageTable.getTimestampForFirstMessageAfterDate(trimBeforeDate);

    if (timestamp == 0) {
      return null;
    }

    long delay = Math.max(0, keepMessagesDuration.getDuration() - (now - timestamp));
    return new TrimEvent(applyMinimumInterval(delay, now, lastTrimTime, lastTrimSameDuration));
  }

  @Override
  protected void executeEvent(@NonNull TrimEvent event) {
    KeepMessagesDuration keepMessagesDuration = SignalStore.settings().getKeepMessagesDuration();

    int trimLength = SignalStore.settings().isTrimByLengthEnabled() ? SignalStore.settings().getThreadTrimLength()
                                                                    : ThreadTable.NO_TRIM_MESSAGE_COUNT_SET;

    long trimBeforeDate = keepMessagesDuration != KeepMessagesDuration.FOREVER ? System.currentTimeMillis() - keepMessagesDuration.getDuration()
                                                                               : ThreadTable.NO_TRIM_BEFORE_DATE_SET;

    Log.i(TAG, "Trimming all threads with length: " + trimLength + " before: " + trimBeforeDate);
    threadTable.trimAllThreads(trimLength, trimBeforeDate);

    SignalStore.misc().setLastTrimByDateTime(System.currentTimeMillis());
    SignalStore.misc().setLastTrimByDateDurationId(keepMessagesDuration.getId());
  }

  @VisibleForTesting
  static long applyMinimumInterval(long delay, long now, long lastTrimTime, boolean lastTrimSameDuration) {
    if (lastTrimTime <= 0 || lastTrimTime > now || !lastTrimSameDuration) {
      return delay;
    }

    return Math.max(delay, lastTrimTime + MIN_TRIM_INTERVAL - now);
  }

  @Override
  protected long getDelayForEvent(@NonNull TrimEvent event) {
    return event.delay;
  }

  @Override
  protected void scheduleAlarm(@NonNull Application application, TrimEvent event, long delay) {
    setAlarm(application, delay, TrimThreadsByDateAlarm.class);
  }

  public static class TrimThreadsByDateAlarm extends BroadcastReceiver {

    private static final String TAG = Log.tag(TrimThreadsByDateAlarm.class);

    @Override
    public void onReceive(@NonNull Context context, @NonNull Intent intent) {
      Log.d(TAG, "onReceive()");
      AppDependencies.getTrimThreadsByDateManager().scheduleIfNecessary();
    }
  }

  public static class TrimEvent {
    final long delay;

    public TrimEvent(long delay) {
      this.delay = delay;
    }
  }
}
