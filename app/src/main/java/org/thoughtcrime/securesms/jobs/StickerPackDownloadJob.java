package org.thoughtcrime.securesms.jobs;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.util.Preconditions;

import org.signal.core.util.logging.Log;
import org.signal.libsignal.protocol.InvalidMessageException;
import org.thoughtcrime.securesms.database.SignalDatabase;
import org.thoughtcrime.securesms.database.StickerTables;
import org.thoughtcrime.securesms.database.model.IncomingSticker;
import org.thoughtcrime.securesms.dependencies.AppDependencies;
import org.thoughtcrime.securesms.jobmanager.JsonJobData;
import org.thoughtcrime.securesms.jobmanager.Job;
import org.thoughtcrime.securesms.jobmanager.JobManager;
import org.thoughtcrime.securesms.jobmanager.impl.DataRestoreConstraint;
import org.thoughtcrime.securesms.jobmanager.impl.NetworkConstraint;
import org.thoughtcrime.securesms.stickers.BlessedPacks;
import org.signal.core.util.Hex;
import org.whispersystems.signalservice.api.SignalServiceMessageReceiver;
import org.whispersystems.signalservice.api.messages.SignalServiceStickerManifest;
import org.whispersystems.signalservice.api.messages.SignalServiceStickerManifest.StickerInfo;
import org.signal.network.exceptions.PushNetworkException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

public class StickerPackDownloadJob extends BaseJob {

  public static final String KEY = "StickerPackDownloadJob";

  private static final String TAG = Log.tag(StickerPackDownloadJob.class);

  private static final int NO_FAVORITE_STICKER_ID = -1;
  private static final int MAX_STICKERS_PER_PACK  = 1024;

  private static final String KEY_PACK_ID             = "pack_key";
  private static final String KEY_PACK_KEY            = "pack_id";
  private static final String KEY_REFERENCE_PACK      = "reference_pack";
  private static final String KEY_NOTIFY              = "notify";
  private static final String KEY_FAVORITE_STICKER_ID = "favorite_sticker_id";

  private final String  packId;
  private final String  packKey;
  private final boolean isReferencePack;
  private final boolean notify;
  private final int     favoriteStickerId;

  /**
   * Downloads all the stickers in a pack.
   * @param notify Whether or not a tooltip will be shown indicating the pack was installed.
   */
  public static @NonNull StickerPackDownloadJob forInstall(@NonNull String packId, @NonNull String packKey, boolean notify) {
    return new StickerPackDownloadJob(packId, packKey, false, notify);
  }

  /**
   * Just installs a reference to the pack -- i.e. just the cover.
   */
  public static @NonNull StickerPackDownloadJob forReference(@NonNull String packId, @NonNull String packKey) {
    return new StickerPackDownloadJob(packId, packKey, true, true, NO_FAVORITE_STICKER_ID);
  }

  /**
   * Downloads the pack reference (ie cover) and the favorited sticker. Used when receiving a synced favorited sticker from an unknown pack.
   */
  public static @NonNull StickerPackDownloadJob forFavoriteSticker(@NonNull String packId, @NonNull String packKey, int stickerId) {
    return new StickerPackDownloadJob(packId, packKey, true, false, stickerId);
  }

  private StickerPackDownloadJob(@NonNull String packId, @NonNull String packKey, boolean isReferencePack, boolean notify) {
    this(packId, packKey, isReferencePack, notify, NO_FAVORITE_STICKER_ID);
  }

  private StickerPackDownloadJob(@NonNull String packId, @NonNull String packKey, boolean isReferencePack, boolean notify, int favoriteStickerId)
  {
    this(new Parameters.Builder()
                       .addConstraint(NetworkConstraint.KEY)
                       .addConstraint(DataRestoreConstraint.KEY)
                       .setLifespan(TimeUnit.DAYS.toMillis(30))
                       .setQueue("StickerPackDownloadJob_" + packId)
                       .setMaxAttempts(10)
                       .build(),
        packId,
        packKey,
        isReferencePack,
        notify,
        favoriteStickerId);
  }

  private StickerPackDownloadJob(@NonNull Parameters parameters,
                                 @NonNull String packId,
                                 @NonNull String packKey,
                                 boolean isReferencePack,
                                 boolean notify,
                                 int favoriteStickerId)
  {
    super(parameters);

    Preconditions.checkNotNull(packId);
    Preconditions.checkNotNull(packKey);

    this.packId            = packId;
    this.packKey           = packKey;
    this.isReferencePack   = isReferencePack;
    this.notify            = notify;
    this.favoriteStickerId = favoriteStickerId;
  }

  @Override
  public @Nullable byte[] serialize() {
    return new JsonJobData.Builder().putString(KEY_PACK_ID, packId)
                                    .putString(KEY_PACK_KEY, packKey)
                                    .putBoolean(KEY_REFERENCE_PACK, isReferencePack)
                                    .putBoolean(KEY_NOTIFY, notify)
                                    .putInt(KEY_FAVORITE_STICKER_ID, favoriteStickerId)
                                    .serialize();
  }

  @Override
  public @NonNull String getFactoryKey() {
    return KEY;
  }

  @Override
  protected void onRun() throws IOException, InvalidMessageException {
    boolean isForFavorites = favoriteStickerId != NO_FAVORITE_STICKER_ID;

    if (isForFavorites) {
      if (!Boolean.TRUE.equals(SignalDatabase.stickers().isFavorite(packId, favoriteStickerId))) {
        Log.w(TAG, "Sticker is no longer favorited. Skipping.");
        return;
      }
    } else {
      if (isReferencePack && !SignalDatabase.attachments().containsStickerPackId(packId) && !BlessedPacks.contains(packId) && !SignalDatabase.stickers().isPackHidden(packId)) {
        Log.w(TAG, "There are no attachments with the requested packId present for this reference pack. Skipping.");
        return;
      }

      if (isReferencePack && SignalDatabase.stickers().isPackAvailableAsReference(packId)) {
        Log.i(TAG, "Sticker pack already available for reference. Skipping.");
        return;
      }
    }

    SignalServiceMessageReceiver receiver        = AppDependencies.getSignalServiceMessageReceiver();
    JobManager                   jobManager      = AppDependencies.getJobManager();
    StickerTables                stickerDatabase = SignalDatabase.stickers();
    byte[]                       packIdBytes     = Hex.fromStringCondensed(packId);
    byte[]                       packKeyBytes    = Hex.fromStringCondensed(packKey);
    SignalServiceStickerManifest manifest        = receiver.retrieveStickerManifest(packIdBytes, packKeyBytes);

    if (manifest.getStickers().isEmpty()) {
      Log.w(TAG, "No stickers in pack!");
      return;
    }

    List<StickerInfo> stickers = manifest.getStickers();
    if (stickers.size() > MAX_STICKERS_PER_PACK) {
      Log.w(TAG, "Pack manifest contains " + stickers.size() + " stickers, which exceeds the cap of " + MAX_STICKERS_PER_PACK + ". Truncating.");
      stickers = stickers.subList(0, MAX_STICKERS_PER_PACK);
    }

    if (!isReferencePack && stickerDatabase.isPackAvailableAsReference(packId)) {
      stickerDatabase.markPackAsInstalled(packId, notify);
    }

    StickerInfo      cover = manifest.getCover().orElse(stickers.get(0));
    JobManager.Chain chain = jobManager.startChain(new StickerDownloadJob(new IncomingSticker(packId,
                                                                                              packKey,
                                                                                              manifest.getTitle().orElse(""),
                                                                                              manifest.getAuthor().orElse(""),
                                                                                              cover.getId(),
                                                                                              "",
                                                                                              cover.getContentType(),
                                                                                              true,
                                                                                              !isReferencePack),
                                                                          notify));



    if (isForFavorites) {
      StickerInfo favorite = null;
      for (StickerInfo stickerInfo : stickers) {
        if (stickerInfo.getId() == favoriteStickerId) {
          favorite = stickerInfo;
          break;
        }
      }

      if (favorite != null) {
        chain.then(StickerDownloadJob.forFavorite(packId, packKey, favorite.getId(), favorite.getEmoji() != null ? favorite.getEmoji() : "", favorite.getContentType()));
      } else {
        Log.w(TAG, "Could not find favorited sticker in pack manifest.");
      }
    } else if (!isReferencePack) {
      Set<Integer> downloadedStickerIds = stickerDatabase.getDownloadedStickerIds(packId);
      List<Job>    jobs                 = new ArrayList<>(stickers.size());

      for (StickerInfo stickerInfo : stickers) {
        if (downloadedStickerIds.contains(stickerInfo.getId())) {
          continue;
        }

        jobs.add(new StickerDownloadJob(new IncomingSticker(packId,
                                                            packKey,
                                                            manifest.getTitle().orElse(""),
                                                            manifest.getAuthor().orElse(""),
                                                            stickerInfo.getId(),
                                                            stickerInfo.getEmoji(),
                                                            stickerInfo.getContentType(),
                                                            false,
                                                            true),
                                        notify));
      }

      if (jobs.size() < stickers.size()) {
        Log.i(TAG, "Skipping " + (stickers.size() - jobs.size()) + " of " + stickers.size() + " stickers that are already downloaded.");
      }

      if (!jobs.isEmpty()) {
        chain.then(jobs);
      }
    }

    chain.enqueue();
  }

  @Override
  protected boolean onShouldRetry(@NonNull Exception e) {
    return e instanceof PushNetworkException;
  }

  @Override
  public void onFailure() {
    if (favoriteStickerId != NO_FAVORITE_STICKER_ID) {
      Log.w(TAG, "Failed to download manifest for favorited sticker " + favoriteStickerId + ".");
      return;
    }

    Log.w(TAG, "Failed to download manifest! Uninstalling pack.");
    SignalDatabase.stickers().uninstallPack(packId);
    SignalDatabase.stickers().deleteOrphanedPacks();
  }

  public static final class Factory implements Job.Factory<StickerPackDownloadJob> {
    @Override
    public @NonNull StickerPackDownloadJob create(@NonNull Parameters parameters, @Nullable byte[] serializedData) {
      JsonJobData data = JsonJobData.deserialize(serializedData);

      return new StickerPackDownloadJob(parameters,
                                        data.getString(KEY_PACK_ID),
                                        data.getString(KEY_PACK_KEY),
                                        data.getBoolean(KEY_REFERENCE_PACK),
                                        data.getBoolean(KEY_NOTIFY),
                                        data.getIntOrDefault(KEY_FAVORITE_STICKER_ID, NO_FAVORITE_STICKER_ID));
    }
  }
}
