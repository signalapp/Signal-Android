/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.jobs

import org.signal.core.util.logging.Log
import org.signal.network.service.ProfileError
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobmanager.CoroutineJob
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobmanager.impl.NetworkConstraint
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.profiles.ProfileUploadRepository
import kotlin.time.Duration.Companion.days

/**
 * Uploads our profile with the profiles v2 endpoints, based on all state that's written to disk. The v2 counterpart to [ProfileUploadJob].
 *
 * Don't create this directly. Use [ProfileUploadJob.create], which picks the right job. Once enqueued, this uploads with v2 even if the flag is later turned off.
 */
class ProfileUploadJobV2 private constructor(parameters: Parameters) : CoroutineJob(parameters) {

  companion object {
    const val KEY = "ProfileUploadJobV2"

    private val TAG = Log.tag(ProfileUploadJobV2::class)
  }

  internal constructor() : this(
    Parameters.Builder()
      .addConstraint(NetworkConstraint.KEY)
      .setQueue(ProfileUploadJob.QUEUE)
      .setLifespan(30.days.inWholeMilliseconds)
      .setMaxAttempts(Parameters.UNLIMITED)
      .setMaxInstancesForFactory(2)
      .build()
  )

  override fun serialize(): ByteArray? = null

  override fun getFactoryKey(): String = KEY

  override fun onFailure() = Unit

  override suspend fun doRun(): Result {
    if (!SignalStore.account.isRegistered) {
      Log.w(TAG, "Not registered. Skipping.")
      return Result.success()
    }

    if (SignalStore.account.isLinkedDevice && !SignalStore.registration.hasDownloadedProfile) {
      Log.w(TAG, "Attempting to upload profile before downloading, forcing download first")
      AppDependencies.jobManager
        .startChain(RefreshOwnProfileJob())
        .then(ProfileUploadJob.create())
        .enqueue()

      return Result.success()
    }

    return ProfileUploadRepository.uploadFromDisk(context).fold(
      ifLeft = { error ->
        when (error) {
          is ProfileError.NetworkError -> {
            Log.w(TAG, "Network error uploading profile. Retrying.", error.exception)
            Result.retry(error.retryAfter?.inWholeMilliseconds ?: defaultBackoff())
          }
          is ProfileError.DataConflict -> {
            Log.w(TAG, "Our profile was changed by another device mid-upload. Retrying.")
            Result.retry(defaultBackoff())
          }
          is ProfileError.VersionConflict -> {
            Log.w(TAG, "The server has a profile key version we don't know about. Retrying, since we should learn the new profile key from storage service.")
            Result.retry(defaultBackoff())
          }
          is ProfileError.UnreadableProfile -> {
            Log.w(TAG, "The server has a profile for us that we can't read or replace. Failing.")
            Result.failure()
          }
          is ProfileError.InvalidProfile -> {
            Log.w(TAG, "Our profile is invalid: ${error.validationError}. Failing.")
            Result.failure()
          }
          is ProfileError.PaymentsForbiddenInRegion -> {
            Log.w(TAG, "Payments aren't allowed in our region. Failing.")
            Result.failure()
          }
          is ProfileError.ApplicationError -> {
            Log.w(TAG, "Unexpected error uploading profile. Failing.", error.exception)
            Result.failure()
          }
          is ProfileError.NotFound, is ProfileError.CantBeDecoded -> {
            Log.w(TAG, "Unexpected error uploading profile: $error. Failing.")
            Result.failure()
          }
        }
      },
      ifRight = {
        Log.i(TAG, "Profile uploaded.")
        Result.success()
      }
    )
  }

  class Factory : Job.Factory<ProfileUploadJobV2> {
    override fun create(parameters: Parameters, serializedData: ByteArray?): ProfileUploadJobV2 {
      return ProfileUploadJobV2(parameters)
    }
  }
}
