package org.thoughtcrime.securesms.gcm;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;

import org.signal.core.util.concurrent.SignalExecutors;
import org.signal.core.util.logging.Log;
import org.thoughtcrime.securesms.dependencies.AppDependencies;
import org.thoughtcrime.securesms.messages.DrainResult;
import org.thoughtcrime.securesms.messages.WebSocketDrainer;
import org.signal.core.util.AppForegroundObserver;
import org.signal.core.util.ServiceUtil;

import java.util.concurrent.TimeUnit;

/**
 * Pulls down messages. Used when we fail to pull down messages in {@link FcmReceiveService}.
 */
@RequiresApi(26)
public class FcmJobService extends JobService {

  private static final String TAG = Log.tag(FcmJobService.class);

  private static final int ID          = 1337;
  private static final int COOLDOWN_ID = 1338;

  private static final long COOLDOWN_DEADLINE_SLACK_MS = TimeUnit.MINUTES.toMillis(15);

  @RequiresApi(26)
  public static void schedule(@NonNull Context context) {
    schedule(context, ID, 0);
  }

  /**
   * Uses its own job id so it neither replaces nor stops a pending or running {@link #schedule(Context)} job.
   */
  @RequiresApi(26)
  public static void scheduleAfterConnectionCooldown(@NonNull Context context, long delayMs) {
    schedule(context, COOLDOWN_ID, delayMs);
  }

  @RequiresApi(26)
  public static void cancelAfterConnectionCooldown(@NonNull Context context) {
    ServiceUtil.getJobScheduler(context).cancel(COOLDOWN_ID);
  }

  @RequiresApi(26)
  private static void schedule(@NonNull Context context, int id, long delayMs) {
    JobInfo.Builder jobInfoBuilder = new JobInfo.Builder(id, new ComponentName(context, FcmJobService.class))
                                                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                                                .setBackoffCriteria(0, JobInfo.BACKOFF_POLICY_LINEAR)
                                                .setMinimumLatency(delayMs)
                                                .setPersisted(true);

    if (delayMs > 0) {
      jobInfoBuilder.setOverrideDeadline(delayMs + COOLDOWN_DEADLINE_SLACK_MS);
    }

    ServiceUtil.getJobScheduler(context).schedule(jobInfoBuilder.build());
  }

  @Override
  public boolean onStartJob(JobParameters params) {
    Log.d(TAG, "onStartJob()");

    if (AppForegroundObserver.isForegrounded()) {
      Log.i(TAG, "App is foregrounded. No need to run.");
      return false;
    }

    SignalExecutors.UNBOUNDED.execute(() -> {
      DrainResult result = WebSocketDrainer.blockUntilDrainedAndProcessed();

      if (result == DrainResult.DRAINED) {
        Log.i(TAG, "Successfully retrieved messages.");
        FcmFetchManager.cancelMayHaveMessagesNotification(this);
        jobFinished(params, false);
      } else if (result == DrainResult.DEFERRED) {
        Log.i(TAG, "Fetch deferred until the connection cooldown ends.");
        jobFinished(params, false);
      } else {
        Log.w(TAG, "Failed to retrieve messages. Scheduling a retry.");
        jobFinished(params, true);
      }
    });

    return true;
  }

  @Override
  public boolean onStopJob(JobParameters params) {
    Log.d(TAG, "onStopJob()");
    return true;
  }
}
