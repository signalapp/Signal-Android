package org.thoughtcrime.securesms.service;

import android.content.Context;

import androidx.annotation.NonNull;

import org.signal.core.util.logging.Log;
import org.thoughtcrime.securesms.database.MessageTable;
import org.thoughtcrime.securesms.database.SignalDatabase;
import org.thoughtcrime.securesms.database.model.MessageRecord;
import org.thoughtcrime.securesms.dependencies.AppDependencies;

import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

public class ExpiringMessageManager {

  private static final String TAG = Log.tag(ExpiringMessageManager.class);

  private final TreeSet<ExpiringMessageReference> expiringMessageReferences = new TreeSet<>(new ExpiringMessageComparator());
  private final Executor                          executor                  = Executors.newSingleThreadExecutor();

  private final MessageTable smsDatabase;
  private final MessageTable mmsDatabase;
  private final Context      context;

  public ExpiringMessageManager(Context context) {
    this.context     = context.getApplicationContext();
    this.smsDatabase = SignalDatabase.messages();
    this.mmsDatabase = SignalDatabase.messages();

    executor.execute(new LoadTask());
    executor.execute(new ProcessTask());
  }

  public void scheduleDeletion(long id, boolean mms, long expiresInMillis) {
    scheduleDeletion(id, mms, System.currentTimeMillis(), expiresInMillis);
  }

  public void scheduleDeletion(long id, boolean mms, long startedAtTimestamp, long expiresInMillis) {
    long expiresAtMillis = startedAtTimestamp + expiresInMillis;

    synchronized (expiringMessageReferences) {
      expiringMessageReferences.add(new ExpiringMessageReference(id, mms, expiresAtMillis));
      expiringMessageReferences.notifyAll();
    }
  }

  public void scheduleDeletion(@NonNull List<MessageTable.ExpirationInfo> expirationInfos) {
    List<ExpiringMessageReference> references = expirationInfos.stream()
                                                               .map(info -> new ExpiringMessageReference(info.getId(), info.isMms(), info.getExpireStarted() + info.getExpiresIn()))
                                                               .collect(Collectors.toList());

    synchronized (expiringMessageReferences) {
      expiringMessageReferences.addAll(references);
      expiringMessageReferences.notifyAll();
    }
  }

  public void checkSchedule() {
    synchronized (expiringMessageReferences) {
      expiringMessageReferences.notifyAll();
    }
  }

  private class LoadTask implements Runnable {
    public void run() {
      MessageTable.MmsReader mmsReader = MessageTable.mmsReaderFor(mmsDatabase.getExpirationStartedMessages());

      MessageRecord messageRecord;

      while ((messageRecord = mmsReader.getNext()) != null) {
        expiringMessageReferences.add(new ExpiringMessageReference(messageRecord.getId(),
                                                                   messageRecord.isMms(),
                                                                   messageRecord.getExpireStarted() + messageRecord.getExpiresIn()));
      }

      mmsReader.close();
    }
  }

  @SuppressWarnings("InfiniteLoopStatement")
  private class ProcessTask implements Runnable {
    public void run() {
      boolean notificationUpdatePending = false;

      while (true) {
        ExpiringMessageReference expiredMessage      = null;
        boolean                  updateNotifications = false;

        synchronized (expiringMessageReferences) {
          try {
            if (notificationUpdatePending && !hasExpiredReference()) {
              updateNotifications = true;
            } else {
              while (expiringMessageReferences.isEmpty()) expiringMessageReferences.wait();

              ExpiringMessageReference nextReference = expiringMessageReferences.first();
              long                     waitTime      = nextReference.expiresAtMillis - System.currentTimeMillis();

              if (waitTime > 0) {
                ExpirationListener.setAlarm(context, waitTime);
                expiringMessageReferences.wait(waitTime);
              } else {
                expiredMessage = nextReference;
                expiringMessageReferences.remove(nextReference);
              }
            }
          } catch (InterruptedException e) {
            Log.w(TAG, e);
          }
        }

        if (expiredMessage != null) {
          MessageTable table                =expiredMessage.mms ? mmsDatabase : smsDatabase;
          boolean      inActiveNotification = table.isInActiveNotification(expiredMessage.id);

          table.deleteMessage(expiredMessage.id);

          if (inActiveNotification) {
            notificationUpdatePending = true;
          }
        }

        if (updateNotifications) {
          AppDependencies.getMessageNotifier().updateNotification(context);
          notificationUpdatePending = false;
        }
      }
    }

    private boolean hasExpiredReference() {
      return !expiringMessageReferences.isEmpty() && expiringMessageReferences.first().expiresAtMillis <= System.currentTimeMillis();
    }
  }

  private static class ExpiringMessageReference {
    private final long    id;
    private final boolean mms;
    private final long    expiresAtMillis;

    private ExpiringMessageReference(long id, boolean mms, long expiresAtMillis) {
      this.id = id;
      this.mms = mms;
      this.expiresAtMillis = expiresAtMillis;
    }

    @Override
    public boolean equals(Object other) {
      if (other == null) return false;
      if (!(other instanceof ExpiringMessageReference)) return false;

      ExpiringMessageReference that = (ExpiringMessageReference)other;
      return this.id == that.id && this.mms == that.mms && this.expiresAtMillis == that.expiresAtMillis;
    }

    @Override
    public int hashCode() {
      return (int)this.id ^ (mms ? 1 : 0) ^ (int)expiresAtMillis;
    }
  }

  private static class ExpiringMessageComparator implements Comparator<ExpiringMessageReference> {
    @Override
    public int compare(ExpiringMessageReference lhs, ExpiringMessageReference rhs) {
      if      (lhs.expiresAtMillis < rhs.expiresAtMillis) return -1;
      else if (lhs.expiresAtMillis > rhs.expiresAtMillis) return 1;
      else if (lhs.id < rhs.id)                           return -1;
      else if (lhs.id > rhs.id)                           return 1;
      else if (!lhs.mms && rhs.mms)                       return -1;
      else if (lhs.mms && !rhs.mms)                       return 1;
      else                                                return 0;
    }
  }

}
