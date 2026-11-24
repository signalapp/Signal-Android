package org.thoughtcrime.securesms.recipients;

import android.database.Cursor;

import androidx.annotation.AnyThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;

import org.signal.core.models.recipients.RecipientId;
import org.signal.core.util.ThreadUtil;
import org.signal.core.util.concurrent.SignalExecutors;
import org.signal.core.util.logging.Log;
import org.thoughtcrime.securesms.database.RecipientTable;
import org.thoughtcrime.securesms.database.RecipientTable.MissingRecipientException;
import org.thoughtcrime.securesms.database.SignalDatabase;
import org.thoughtcrime.securesms.database.ThreadTable;
import org.thoughtcrime.securesms.database.model.ThreadWithRecipient;
import org.thoughtcrime.securesms.keyvalue.SignalStore;
import org.signal.core.util.CursorUtil;
import org.signal.core.util.LRUCache;
import org.signal.core.util.Stopwatch;
import org.signal.core.util.concurrent.FilteredExecutor;
import org.signal.core.models.ServiceId.ACI;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

public final class LiveRecipientCache {

  private static final String TAG = Log.tag(LiveRecipientCache.class);

  private static final int CACHE_MAX              = 1000;
  private static final int THREAD_CACHE_WARM_MAX  = 500;
  private static final int CONTACT_CACHE_WARM_MAX = 50;

  private final RecipientTable                  recipientTable;
  private final Map<RecipientId, LiveRecipient> recipients;
  private final LiveRecipient                   unknown;
  private final Executor                        resolveExecutor;

  private final AtomicReference<RecipientId> localRecipientId;
  private final AtomicBoolean                warmedUp;

  public LiveRecipientCache() {
    this(new FilteredExecutor(SignalExecutors.newCachedBoundedExecutor("signal-recipients", ThreadUtil.PRIORITY_UI_BLOCKING_THREAD, 1, 4, 15), () -> !SignalDatabase.inTransaction()));
  }

  @VisibleForTesting
  public LiveRecipientCache(@NonNull Executor executor) {
    this.recipientTable = SignalDatabase.recipients();
    this.recipients     = new LRUCache<>(CACHE_MAX);
    this.warmedUp          = new AtomicBoolean(false);
    this.localRecipientId  = new AtomicReference<>(null);
    this.unknown           = new LiveRecipient(Recipient.UNKNOWN);
    this.resolveExecutor   = executor;
  }

  @AnyThread
  @NonNull LiveRecipient getLive(@NonNull RecipientId id) {
    if (id.isUnknown()) return unknown;

    LiveRecipient live;
    boolean       needsResolve;

    synchronized (recipients) {
      live = recipients.get(id);

      if (live == null) {
        live = new LiveRecipient(RecipientCreator.forId(id));
        recipients.put(id, live);
        needsResolve = true;
      } else {
        needsResolve = false;
      }
    }

    if (needsResolve) {
      resolveExecutor.execute(live::resolve);
    }

    return live;
  }

  /**
   * Handles remapping cache entries when recipients are merged.
   */
  public void remap(@NonNull RecipientId oldId, @NonNull RecipientId newId) {
    synchronized (recipients) {
      if (recipients.containsKey(newId)) {
        recipients.put(oldId, recipients.get(newId));
      } else {
        recipients.remove(oldId);
      }
    }
  }

  /**
   * Resolves and updates entries for each recipient already in the cache.
   */
  @WorkerThread
  public void refresh(@NonNull Collection<RecipientId> recipientIds) {
    Set<RecipientId> cachedIds;
    synchronized (recipients) {
      cachedIds = recipientIds.stream().filter(recipients::containsKey).collect(Collectors.toSet());
    }

    if (!cachedIds.isEmpty()) {
      addToCache(loadRecipients(cachedIds));
    }
  }

  /**
   * Loads any of the given recipients that aren't already resolved in the cache with a single query, rather than a
   * query per recipient like {@link Recipient#resolvedList(Collection)}.
   */
  @WorkerThread
  public void warm(@NonNull Collection<RecipientId> recipientIds) {
    Set<RecipientId> unresolvedIds;
    synchronized (recipients) {
      unresolvedIds = recipientIds.stream()
                                  .filter(id -> {
                                    LiveRecipient live = recipients.get(id);
                                    return live == null || live.get().isResolving();
                                  })
                                  .collect(Collectors.toSet());
    }

    if (!unresolvedIds.isEmpty()) {
      addToCache(loadRecipients(unresolvedIds));
    }
  }

  @WorkerThread
  private @NonNull Set<Recipient> loadRecipients(@NonNull Set<RecipientId> recipientIds) {
    return recipientTable.getExistingRecords(recipientIds)
                         .values()
                         .stream()
                         .map(RecipientCreator::forRecord)
                         .collect(Collectors.toSet());
  }

  /**
   * Adds a recipient to the cache if we don't have an entry. This will also update a cache entry
   * if the provided recipient is resolved, or if the existing cache entry is unresolved.
   *
   * If the recipient you add is unresolved, this will enqueue a resolve on a background thread.
   */
  @AnyThread
  public void addToCache(@NonNull Collection<Recipient> newRecipients) {
    newRecipients.stream().filter(this::isValidForCache).forEach(recipient -> {
      LiveRecipient live;
      boolean       needsResolve;
      boolean       needsSet = false;

      synchronized (recipients) {
        live = recipients.get(recipient.getId());

        if (live == null) {
          live = new LiveRecipient(recipient);
          recipients.put(recipient.getId(), live);
          needsResolve = recipient.isResolving();
        } else if (live.get().isResolving() || !recipient.isResolving()) {
          needsSet = true;
          needsResolve = recipient.isResolving();
        } else {
          needsResolve = false;
        }
      }

      // This requires taking another lock, so we move it out of the critical section above
      if (needsSet) {
        live.set(recipient);
      }

      if (needsResolve) {
        LiveRecipient toResolve = live;

        MissingRecipientException prettyStackTraceError = new MissingRecipientException(toResolve.getId());
        resolveExecutor.execute(() -> {
          try {
            toResolve.resolve();
          } catch (MissingRecipientException e) {
            throw prettyStackTraceError;
          }
        });
      }
    });
  }

  @NonNull Recipient getSelf() {
    RecipientId selfId;

    synchronized (localRecipientId) {
      selfId = localRecipientId.get();
    }

    if (selfId == null) {
      ACI    localAci  = SignalStore.account().getAci();
      String localE164 = SignalStore.account().getE164();

      if (localAci == null && localE164 == null) {
        throw new IllegalStateException("Tried to call getSelf() before local data was set!");
      }

      if (localAci != null) {
        selfId = recipientTable.getByAci(localAci).orElse(null);
      }

      if (selfId == null && localE164 != null) {
        selfId = recipientTable.getByE164(localE164).orElse(null);
      }

      if (selfId == null) {
        Log.i(TAG, "Creating self for the first time.");
        selfId = recipientTable.getAndPossiblyMerge(localAci, localE164);
        recipientTable.updatePendingSelfData(selfId);
      }

      synchronized (localRecipientId) {
        if (localRecipientId.get() == null) {
          localRecipientId.set(selfId);
        }
      }
    }

    return getLive(selfId).resolve();
  }

  /** Can safely get self id. If used during early registration (backup), will return null as we don't know self yet. */
  @Nullable RecipientId getSelfId() {
    RecipientId selfId;

    synchronized (localRecipientId) {
      selfId = localRecipientId.get();
    }

    if (selfId != null) {
      return selfId;
    }

    ACI    localAci  = SignalStore.account().getAci();
    String localE164 = SignalStore.account().getE164();

    if (localAci == null && localE164 == null) {
      return null;
    } else {
      return getSelf().getId();
    }
  }

  @AnyThread
  public void warmUp() {
    if (warmedUp.getAndSet(true)) {
      return;
    }

    Stopwatch stopwatch = new Stopwatch("recipient-warm-up");

    SignalExecutors.BOUNDED.execute(() -> {
      ThreadTable     threadTable = SignalDatabase.threads();
      List<Recipient> recipients  = new ArrayList<>();

      try (ThreadTable.Reader reader = threadTable.readerFor(threadTable.getRecentConversationList(THREAD_CACHE_WARM_MAX, false, false))) {
        int                 i      = 0;
        ThreadWithRecipient record = null;

        while ((record = reader.getNext()) != null && i < THREAD_CACHE_WARM_MAX) {
          recipients.add(record.getRecipient());
          i++;
        }
      }

      Log.d(TAG, "Warming up " + recipients.size() + " thread recipients.");
      addToCache(recipients);

      stopwatch.split("thread");

      if (SignalStore.registration().isRegistrationComplete() && SignalStore.account().getAci() != null) {
        try (Cursor cursor = SignalDatabase.recipients().getNonGroupContacts(RecipientTable.IncludeSelfMode.Exclude.INSTANCE)) {
          int count = 0;
          while (cursor != null && cursor.moveToNext() && count < CONTACT_CACHE_WARM_MAX) {
            RecipientId id = RecipientId.from(CursorUtil.requireLong(cursor, RecipientTable.ID));
            Recipient.resolved(id);
            count++;
          }

          Log.d(TAG, "Warmed up " + count + " contact recipient.");

          stopwatch.split("contact");
        }
      }

      stopwatch.stop(TAG);
    });
  }

  @AnyThread
  public void clearSelf() {
    synchronized (localRecipientId) {
      localRecipientId.set(null);
    }
  }

  @AnyThread
  public void clear() {
    synchronized (recipients) {
      recipients.clear();
    }
  }

  private boolean isValidForCache(@NonNull Recipient recipient) {
    return !recipient.getId().isUnknown() && (recipient.getHasServiceId() || recipient.getGroupId().isPresent() || recipient.getHasSmsAddress());
  }
}
