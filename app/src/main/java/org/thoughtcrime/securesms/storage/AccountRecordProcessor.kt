package org.thoughtcrime.securesms.storage

import okio.ByteString
import org.signal.core.util.isNotEmpty
import org.signal.core.util.logging.Log
import org.signal.core.util.nullIfEmpty
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.profiles.ProfileAvatarUrl
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.storage.StorageSyncHelper.applyAccountStorageSyncUpdates
import org.whispersystems.signalservice.api.storage.IAPSubscriptionId
import org.whispersystems.signalservice.api.storage.SignalAccountRecord
import org.whispersystems.signalservice.api.storage.StorageId
import org.whispersystems.signalservice.api.storage.safeSetBackupsSubscriber
import org.whispersystems.signalservice.api.storage.safeSetPayments
import org.whispersystems.signalservice.api.storage.safeSetSubscriber
import org.whispersystems.signalservice.api.storage.toSignalAccountRecord
import java.util.Optional

/**
 * Processes [SignalAccountRecord]s. Unlike some other [StorageRecordProcessor]s, this
 * one has some statefulness in order to reject all but one account record (since we should have
 * exactly one account record).
 */
class AccountRecordProcessor(
  private val self: Recipient,
  private val localAccountRecord: SignalAccountRecord
) : DefaultStorageRecordProcessor<SignalAccountRecord>() {

  companion object {
    private val TAG = Log.tag(AccountRecordProcessor::class.java)
  }

  private var foundAccountRecord = false

  constructor(self: Recipient) : this(
    self = self,
    localAccountRecord = StorageSyncHelper.buildAccountRecord(self).let { it.proto.account!!.toSignalAccountRecord(it.id) }
  )

  /**
   * We want to catch:
   * - Multiple account records
   */
  override fun isInvalid(remote: SignalAccountRecord): Boolean {
    if (foundAccountRecord) {
      Log.w(TAG, "Found an additional account record! Considering it invalid.")
      return true
    }

    foundAccountRecord = true
    return false
  }

  override fun getMatching(remote: SignalAccountRecord, keyGenerator: StorageKeyGenerator): Optional<SignalAccountRecord> {
    return Optional.of(localAccountRecord)
  }

  override fun merge(remote: SignalAccountRecord, local: SignalAccountRecord, keyGenerator: StorageKeyGenerator): SignalAccountRecord {
    val mergedGivenName: String
    val mergedFamilyName: String

    if (remote.proto.givenName.isNotBlank() || remote.proto.familyName.isNotBlank()) {
      mergedGivenName = remote.proto.givenName
      mergedFamilyName = remote.proto.familyName
    } else {
      mergedGivenName = local.proto.givenName
      mergedFamilyName = local.proto.familyName
    }

    val payments = if (remote.proto.payments?.entropy != null) {
      remote.proto.payments
    } else {
      local.proto.payments
    }

    val donationSubscriberId: ByteString
    val donationSubscriberCurrencyCode: String

    if (remote.proto.subscriberId.isNotEmpty()) {
      donationSubscriberId = remote.proto.subscriberId
      donationSubscriberCurrencyCode = remote.proto.subscriberCurrencyCode
    } else {
      donationSubscriberId = local.proto.subscriberId
      donationSubscriberCurrencyCode = remote.proto.subscriberCurrencyCode
    }

    val backupsSubscriberId: ByteString
    val backupsPurchaseToken: IAPSubscriptionId?

    val remoteBackupSubscriberData = remote.proto.backupSubscriberData
    if (remoteBackupSubscriberData != null && remoteBackupSubscriberData.subscriberId.isNotEmpty()) {
      backupsSubscriberId = remoteBackupSubscriberData.subscriberId
      backupsPurchaseToken = IAPSubscriptionId.from(remoteBackupSubscriberData)
    } else {
      backupsSubscriberId = local.proto.backupSubscriberData?.subscriberId ?: ByteString.EMPTY
      backupsPurchaseToken = IAPSubscriptionId.from(local.proto.backupSubscriberData)
    }

    val storyViewReceiptsState = StorageSyncHelper.getOptionalBool(remote.proto.storyViewReceiptsEnabled, local.proto.storyViewReceiptsEnabled)

    val unknownFields = remote.serializedUnknowns

    val unpublishedRotation = SignalStore.account.notSyncedRotatedSelfProfileKey
    val keepLocalProfileKey = unpublishedRotation != null && local.proto.profileKey.toByteArray().contentEquals(unpublishedRotation)

    val remoteAvatarUrl = ProfileAvatarUrl.resolve(remote.proto.avatarUrl, remote.proto.avatarUrlPath)
    val mergedAvatarUrl = if (keepLocalProfileKey) {
      local.proto.avatarUrl
    } else {
      remoteAvatarUrl.nullIfEmpty() ?: local.proto.avatarUrl
    }

    val merged = SignalAccountRecord.newBuilder(unknownFields).apply {
      givenName = mergedGivenName
      familyName = mergedFamilyName
      avatarUrl = mergedAvatarUrl
      avatarUrlPath = ProfileAvatarUrl.toLegacyPath(mergedAvatarUrl)
      profileKey = if (keepLocalProfileKey) local.proto.profileKey else remote.proto.profileKey.nullIfEmpty() ?: local.proto.profileKey
      noteToSelfArchived = remote.proto.noteToSelfArchived
      noteToSelfMarkedUnread = remote.proto.noteToSelfMarkedUnread
      readReceipts = remote.proto.readReceipts
      typingIndicators = remote.proto.typingIndicators
      sealedSenderIndicators = remote.proto.sealedSenderIndicators
      linkPreviews = remote.proto.linkPreviews
      unlistedPhoneNumber = remote.proto.unlistedPhoneNumber
      pinnedConversations = remote.proto.pinnedConversations
      phoneNumberSharingMode = remote.proto.phoneNumberSharingMode
      preferContactAvatars = remote.proto.preferContactAvatars
      universalExpireTimer = remote.proto.universalExpireTimer
      primarySendsSms = false
      preferredReactionEmoji = remote.proto.preferredReactionEmoji.takeIf { it.isNotEmpty() } ?: local.proto.preferredReactionEmoji
      displayBadgesOnProfile = remote.proto.displayBadgesOnProfile
      subscriptionManuallyCancelled = remote.proto.subscriptionManuallyCancelled
      keepMutedChatsArchived = remote.proto.keepMutedChatsArchived
      hasSetMyStoriesPrivacy = remote.proto.hasSetMyStoriesPrivacy
      hasViewedOnboardingStory = remote.proto.hasViewedOnboardingStory || local.proto.hasViewedOnboardingStory
      storiesDisabled = remote.proto.storiesDisabled
      storyViewReceiptsEnabled = storyViewReceiptsState
      hasSeenGroupStoryEducationSheet = remote.proto.hasSeenGroupStoryEducationSheet || local.proto.hasSeenGroupStoryEducationSheet
      hasCompletedUsernameOnboarding = remote.proto.hasCompletedUsernameOnboarding || local.proto.hasCompletedUsernameOnboarding
      username = remote.proto.username
      usernameLink = remote.proto.usernameLink
      notificationProfileManualOverride = remote.proto.notificationProfileManualOverride
      notificationProfileSyncDisabled = remote.proto.notificationProfileSyncDisabled
      backupTier = if (SignalStore.account.isPrimaryDevice) local.proto.backupTier ?: remote.proto.backupTier else remote.proto.backupTier
      avatarColor = if (SignalStore.account.isPrimaryDevice) local.proto.avatarColor else remote.proto.avatarColor
      automaticKeyVerificationDisabled = remote.proto.automaticKeyVerificationDisabled
      hasSeenAdminDeleteEducationDialog = remote.proto.hasSeenAdminDeleteEducationDialog
      releaseNotesChatArchived = remote.proto.releaseNotesChatArchived ?: local.proto.releaseNotesChatArchived
      releaseNotesChatMutedUntilTimestamp = remote.proto.releaseNotesChatMutedUntilTimestamp ?: local.proto.releaseNotesChatMutedUntilTimestamp
      releaseNotesChatBlocked = remote.proto.releaseNotesChatBlocked ?: local.proto.releaseNotesChatBlocked
      releaseNotesChatMarkedUnread = remote.proto.releaseNotesChatMarkedUnread ?: local.proto.releaseNotesChatMarkedUnread
      releaseNotesChatBlockedAt = remote.proto.releaseNotesChatBlockedAt ?: local.proto.releaseNotesChatBlockedAt
      unreadBadgeType = remote.proto.unreadBadgeType
      includeMutedChatsInBadge = remote.proto.includeMutedChatsInBadge
      notifyForCallsIfMuted = StorageSyncHelper.getOptionalBool(remote.proto.notifyForCallsIfMuted, local.proto.notifyForCallsIfMuted)
      notifyForMentionsIfMuted = StorageSyncHelper.getOptionalBool(remote.proto.notifyForMentionsIfMuted, local.proto.notifyForMentionsIfMuted)
      notifyForRepliesIfMuted = StorageSyncHelper.getOptionalBool(remote.proto.notifyForRepliesIfMuted, local.proto.notifyForRepliesIfMuted)
      reactionNotifications = StorageSyncHelper.getOptionalBool(remote.proto.reactionNotifications, local.proto.reactionNotifications)
      showUnreadReminders = StorageSyncHelper.getOptionalBool(remote.proto.showUnreadReminders, local.proto.showUnreadReminders)
      notifyWhenContactJoins = StorageSyncHelper.getOptionalBool(remote.proto.notifyWhenContactJoins, local.proto.notifyWhenContactJoins)

      safeSetPayments(payments?.enabled == true, payments?.entropy?.toByteArray())
      safeSetSubscriber(donationSubscriberId, donationSubscriberCurrencyCode)
      safeSetBackupsSubscriber(backupsSubscriberId, backupsPurchaseToken)
    }.toSignalAccountRecord(StorageId.forAccount(keyGenerator.generate()))

    return if (doParamsMatch(remote, merged)) {
      remote
    } else if (doParamsMatch(local, merged)) {
      local
    } else {
      merged
    }
  }

  override fun insertLocal(record: SignalAccountRecord) {
    throw UnsupportedOperationException("We should always have a local AccountRecord, so we should never been inserting a new one.")
  }

  override fun updateLocal(update: StorageRecordUpdate<SignalAccountRecord>) {
    applyAccountStorageSyncUpdates(self, update, true)
  }

  override fun compare(lhs: SignalAccountRecord, rhs: SignalAccountRecord): Int {
    return 0
  }
}
