package org.thoughtcrime.securesms.messages

import android.content.Context
import androidx.annotation.WorkerThread
import com.mobilecoin.lib.exceptions.SerializationException
import org.signal.core.models.AccountEntropyPool
import org.signal.core.models.ServiceId
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.PNI
import org.signal.core.models.backup.MediaRootBackupKey
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.Base64
import org.signal.core.util.Hex
import org.signal.core.util.Util
import org.signal.core.util.UuidUtil
import org.signal.core.util.groups.GroupChangeBusyException
import org.signal.core.util.isNotEmpty
import org.signal.core.util.orNull
import org.signal.emoji.EmojiUtil
import org.signal.libsignal.net.KeyTransparency
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyException
import org.signal.libsignal.protocol.ServiceId.Pni
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.remoteconfig.RemoteConfig
import org.signal.ringrtc.CallException
import org.signal.ringrtc.CallId
import org.signal.ringrtc.CallLinkRootKey
import org.thoughtcrime.securesms.attachments.Attachment
import org.thoughtcrime.securesms.attachments.DatabaseAttachment
import org.thoughtcrime.securesms.attachments.TombstoneAttachment
import org.thoughtcrime.securesms.components.settings.app.changenumber.ChangeNumberRepository
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository.DeleteResult
import org.thoughtcrime.securesms.contactshare.Contact
import org.thoughtcrime.securesms.database.AttachmentTable
import org.thoughtcrime.securesms.database.CallLinkTable
import org.thoughtcrime.securesms.database.CallTable
import org.thoughtcrime.securesms.database.GroupReceiptTable
import org.thoughtcrime.securesms.database.GroupTable
import org.thoughtcrime.securesms.database.MessageTable
import org.thoughtcrime.securesms.database.MessageTable.MarkedMessageInfo
import org.thoughtcrime.securesms.database.NoSuchMessageException
import org.thoughtcrime.securesms.database.PaymentMetaDataUtil
import org.thoughtcrime.securesms.database.RecipientTable
import org.thoughtcrime.securesms.database.SentStorySyncManifest
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.DistributionListId
import org.thoughtcrime.securesms.database.model.KeyTransparencyStore
import org.thoughtcrime.securesms.database.model.Mention
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.database.model.ParentStoryId
import org.thoughtcrime.securesms.database.model.ParentStoryId.DirectReply
import org.thoughtcrime.securesms.database.model.ParentStoryId.GroupReply
import org.thoughtcrime.securesms.database.model.StickerPackId
import org.thoughtcrime.securesms.database.model.StoryType
import org.thoughtcrime.securesms.database.model.databaseprotos.BodyRangeList
import org.thoughtcrime.securesms.database.model.databaseprotos.GiftBadge
import org.thoughtcrime.securesms.database.model.databaseprotos.MessageExtras
import org.thoughtcrime.securesms.database.model.databaseprotos.PinnedMessage
import org.thoughtcrime.securesms.database.model.databaseprotos.PollTerminate
import org.thoughtcrime.securesms.database.model.toBodyRangeList
import org.thoughtcrime.securesms.database.withAttachments
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.dependencies.KeyTransparencyApi
import org.thoughtcrime.securesms.groups.BadGroupIdException
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.groups.v2.processing.TriggeringMessage
import org.thoughtcrime.securesms.jobs.AttachmentBackfill
import org.thoughtcrime.securesms.jobs.AttachmentDownloadJob
import org.thoughtcrime.securesms.jobs.AttachmentUploadJob
import org.thoughtcrime.securesms.jobs.GroupV2UpdateSelfProfileKeyJob
import org.thoughtcrime.securesms.jobs.MultiDeviceAttachmentBackfillMissingJob
import org.thoughtcrime.securesms.jobs.MultiDeviceAttachmentBackfillUpdateJob
import org.thoughtcrime.securesms.jobs.MultiDeviceBlockedUpdateJob
import org.thoughtcrime.securesms.jobs.MultiDeviceConfigurationUpdateJob
import org.thoughtcrime.securesms.jobs.MultiDeviceContactSyncJob
import org.thoughtcrime.securesms.jobs.MultiDeviceContactUpdateJob
import org.thoughtcrime.securesms.jobs.MultiDeviceKeysUpdateJob
import org.thoughtcrime.securesms.jobs.MultiDeviceStickerPackSyncJob
import org.thoughtcrime.securesms.jobs.PreKeysSyncJob
import org.thoughtcrime.securesms.jobs.RefreshCallLinkDetailsJob
import org.thoughtcrime.securesms.jobs.RefreshDonationSubscriptionStatusJob
import org.thoughtcrime.securesms.jobs.RefreshOwnProfileJob
import org.thoughtcrime.securesms.jobs.StickerPackDownloadJob
import org.thoughtcrime.securesms.jobs.StorageSyncJob
import org.thoughtcrime.securesms.jobs.UploadAttachmentToArchiveJob
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.linkpreview.LinkPreview
import org.thoughtcrime.securesms.messages.MessageContentProcessor.Companion.log
import org.thoughtcrime.securesms.messages.MessageContentProcessor.Companion.warn
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.expireTimerDuration
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.groupId
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.groupMasterKey
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.hasGroupContext
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.hasRemoteDelete
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.isEmptyGroupV2Message
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.isExpirationUpdate
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.isGroupV2Update
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.isMediaMessage
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.isProfileKeyUpdate
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.isUnidentified
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.serviceIdsToUnidentifiedStatus
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.toMobileCoinMoney
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.toPointer
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.toPointersWithinLimit
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.toSignalServiceAttachmentPointer
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.type
import org.thoughtcrime.securesms.mms.MmsException
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.mms.QuoteMissingState
import org.thoughtcrime.securesms.mms.QuoteModel
import org.thoughtcrime.securesms.notifications.MarkReadReceiver
import org.thoughtcrime.securesms.payments.MobileCoinPublicAddress
import org.thoughtcrime.securesms.polls.Poll
import org.thoughtcrime.securesms.ratelimit.RateLimitUtil
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.RecipientIds
import org.thoughtcrime.securesms.recipients.RecipientUtil
import org.thoughtcrime.securesms.service.webrtc.links.CallLinkCredentials
import org.thoughtcrime.securesms.service.webrtc.links.CallLinkRoomId
import org.thoughtcrime.securesms.service.webrtc.links.SignalCallLinkState
import org.thoughtcrime.securesms.stories.Stories
import org.thoughtcrime.securesms.util.EarlyMessageCacheEntry
import org.thoughtcrime.securesms.util.IdentityUtil
import org.thoughtcrime.securesms.util.MediaUtil
import org.thoughtcrime.securesms.util.MessageConstraintsUtil
import org.thoughtcrime.securesms.util.SignalE164Util
import org.thoughtcrime.securesms.util.hasGiftBadge
import org.whispersystems.signalservice.api.crypto.EnvelopeMetadata
import org.whispersystems.signalservice.api.messages.SignalServiceAttachmentPointer
import org.whispersystems.signalservice.api.push.DistributionId
import org.whispersystems.signalservice.api.push.SignalServiceAddress
import org.whispersystems.signalservice.internal.push.AddressableMessage
import org.whispersystems.signalservice.internal.push.Content
import org.whispersystems.signalservice.internal.push.ConversationIdentifier
import org.whispersystems.signalservice.internal.push.DataMessage
import org.whispersystems.signalservice.internal.push.EditMessage
import org.whispersystems.signalservice.internal.push.Envelope
import org.whispersystems.signalservice.internal.push.StoryMessage
import org.whispersystems.signalservice.internal.push.SyncMessage
import org.whispersystems.signalservice.internal.push.SyncMessage.AttachmentBackfillResponse
import org.whispersystems.signalservice.internal.push.SyncMessage.Blocked
import org.whispersystems.signalservice.internal.push.SyncMessage.CallLinkUpdate
import org.whispersystems.signalservice.internal.push.SyncMessage.CallLogEvent
import org.whispersystems.signalservice.internal.push.SyncMessage.Configuration
import org.whispersystems.signalservice.internal.push.SyncMessage.DeleteContact
import org.whispersystems.signalservice.internal.push.SyncMessage.FetchLatest
import org.whispersystems.signalservice.internal.push.SyncMessage.MessageRequestResponse
import org.whispersystems.signalservice.internal.push.SyncMessage.Read
import org.whispersystems.signalservice.internal.push.SyncMessage.Request
import org.whispersystems.signalservice.internal.push.SyncMessage.Sent
import org.whispersystems.signalservice.internal.push.SyncMessage.StickerPackOperation
import org.whispersystems.signalservice.internal.push.SyncMessage.ViewOnceOpen
import org.whispersystems.signalservice.internal.push.Verified
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.jvm.optionals.getOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import org.whispersystems.signalservice.internal.util.Util as Utils

object SyncMessageProcessor {

  @WorkerThread
  fun process(
    context: Context,
    senderRecipient: Recipient,
    threadRecipient: Recipient,
    envelope: Envelope,
    content: Content,
    metadata: EnvelopeMetadata,
    earlyMessageCacheEntry: EarlyMessageCacheEntry?,
    batchCache: BatchCache
  ) {
    val syncMessage = content.syncMessage!!

    when {
      syncMessage.sent != null -> handleSynchronizeSentMessage(context, envelope, content, metadata, syncMessage.sent!!, senderRecipient, threadRecipient, earlyMessageCacheEntry, batchCache)
      syncMessage.request != null -> handleSynchronizeRequestMessage(syncMessage.request!!, envelope.clientTimestamp!!)
      syncMessage.read.isNotEmpty() -> handleSynchronizeReadMessage(context, syncMessage.read, envelope.clientTimestamp!!, earlyMessageCacheEntry, batchCache)
      syncMessage.viewed.isNotEmpty() -> handleSynchronizeViewedMessage(context, syncMessage.viewed, envelope.clientTimestamp!!)
      syncMessage.viewOnceOpen != null -> handleSynchronizeViewOnceOpenMessage(context, syncMessage.viewOnceOpen!!, envelope.clientTimestamp!!, earlyMessageCacheEntry, batchCache)
      syncMessage.verified != null -> handleSynchronizeVerifiedMessage(context, syncMessage.verified!!)
      syncMessage.stickerPackOperation.isNotEmpty() -> handleSynchronizeStickerPackOperation(syncMessage.stickerPackOperation, envelope.clientTimestamp!!)
      syncMessage.configuration != null -> handleSynchronizeConfigurationMessage(syncMessage.configuration!!, envelope.clientTimestamp!!)
      syncMessage.blocked != null -> handleSynchronizeBlockedListMessage(syncMessage.blocked!!, envelope.clientTimestamp!!)
      syncMessage.fetchLatest?.type != null -> handleSynchronizeFetchMessage(syncMessage.fetchLatest!!.type!!, envelope.clientTimestamp!!)
      syncMessage.messageRequestResponse != null -> handleSynchronizeMessageRequestResponse(syncMessage.messageRequestResponse!!, envelope.clientTimestamp!!)
      syncMessage.outgoingPayment != null -> handleSynchronizeOutgoingPayment(syncMessage.outgoingPayment!!, envelope.clientTimestamp!!)
      syncMessage.contacts != null -> handleSynchronizeContacts(syncMessage.contacts!!, envelope.clientTimestamp!!)
      syncMessage.keys != null -> handleSynchronizeKeys(syncMessage.keys!!, envelope.clientTimestamp!!)
      syncMessage.pniChangeNumber != null -> handleSynchronizePniChangeNumber(envelope, metadata, syncMessage.pniChangeNumber!!)
      syncMessage.callEvent != null -> handleSynchronizeCallEvent(syncMessage.callEvent!!, envelope.clientTimestamp!!)
      syncMessage.callLinkUpdate != null -> handleSynchronizeCallLink(syncMessage.callLinkUpdate!!, envelope.clientTimestamp!!)
      syncMessage.callLogEvent != null -> handleSynchronizeCallLogEvent(syncMessage.callLogEvent!!, envelope.clientTimestamp!!)
      syncMessage.deleteForMe != null -> handleSynchronizeDeleteForMe(context, syncMessage.deleteForMe!!, envelope.clientTimestamp!!, earlyMessageCacheEntry, batchCache)
      syncMessage.attachmentBackfillRequest != null -> handleSynchronizeAttachmentBackfillRequest(syncMessage.attachmentBackfillRequest!!, envelope.clientTimestamp!!)
      syncMessage.attachmentBackfillResponse != null -> handleSynchronizeAttachmentBackfillResponse(syncMessage.attachmentBackfillResponse!!, envelope.clientTimestamp!!)
      syncMessage.usernameChange != null -> handleSynchronizeUsernameChange(envelope.clientTimestamp!!)
      syncMessage.deleteContact != null -> handleSynchronizeDeleteContact(context, syncMessage.deleteContact!!, envelope.clientTimestamp!!)
      else -> warn(envelope.clientTimestamp!!, "Contains no known sync types...")
    }
  }

  @Throws(StorageFailedException::class, BadGroupIdException::class, IOException::class, GroupChangeBusyException::class)
  private fun handleSynchronizeSentMessage(
    context: Context,
    envelope: Envelope,
    content: Content,
    metadata: EnvelopeMetadata,
    sent: Sent,
    senderRecipient: Recipient,
    threadRecipient: Recipient,
    earlyMessageCacheEntry: EarlyMessageCacheEntry?,
    batchCache: BatchCache
  ) {
    log(envelope.clientTimestamp!!, "Processing sent transcript for message with ID ${sent.timestamp!!}")

    try {
      handlePniIdentityKeys(envelope, sent)

      if (sent.storyMessage != null || sent.storyMessageRecipients.isNotEmpty()) {
        handleSynchronizeSentStoryMessage(envelope, sent)
        SignalStore.misc.lastSyncMessageSeenTimeMs = System.currentTimeMillis()
        return
      }

      if (sent.editMessage != null) {
        handleSynchronizeSentEditMessage(context, envelope, sent, senderRecipient, earlyMessageCacheEntry, batchCache)
        SignalStore.misc.lastSyncMessageSeenTimeMs = System.currentTimeMillis()
        return
      }

      if (sent.isRecipientUpdate == true) {
        handleGroupRecipientUpdate(sent, envelope.clientTimestamp!!)
        return
      }

      val dataMessage = if (sent.message != null) {
        sent.message!!
      } else {
        warn(envelope.clientTimestamp!!, "Sync message missing nested message to sync")
        return
      }

      val groupId: GroupId.V2? = if (dataMessage.hasGroupContext) GroupId.v2(dataMessage.groupV2!!.groupMasterKey) else null

      if (groupId != null) {
        if (MessageContentProcessor.handleGv2PreProcessing(context, envelope.clientTimestamp!!, content, metadata, groupId, dataMessage.groupV2!!, senderRecipient) == MessageContentProcessor.Gv2PreProcessResult.IGNORE) {
          return
        }
      }

      var threadId: Long = -1
      when {
        dataMessage.isGroupV2Update -> {
          handleSynchronizeSentGv2Update(context, envelope, sent)
          threadId = SignalDatabase.threads.getOrCreateThreadIdFor(getSyncMessageDestination(sent))
        }
        dataMessage.groupCallUpdate != null -> DataMessageProcessor.handleGroupCallUpdateMessage(envelope, senderRecipient.id, groupId, batchCache)
        dataMessage.isEmptyGroupV2Message && dataMessage.isViewOnce != true -> warn(envelope.clientTimestamp!!, "Empty GV2 message! Doing nothing.")
        dataMessage.isExpirationUpdate -> threadId = handleSynchronizeSentExpirationUpdate(sent)
        dataMessage.storyContext != null -> threadId = handleSynchronizeSentStoryReply(sent, envelope.clientTimestamp!!)
        dataMessage.reaction != null -> {
          DataMessageProcessor.handleReaction(context, envelope, dataMessage, senderRecipient.id, earlyMessageCacheEntry, batchCache)
          threadId = SignalDatabase.threads.getOrCreateThreadIdFor(getSyncMessageDestination(sent))
        }
        dataMessage.hasRemoteDelete -> DataMessageProcessor.handleRemoteDelete(context, envelope, dataMessage, senderRecipient.id, earlyMessageCacheEntry, batchCache)
        dataMessage.payment != null -> log(envelope.clientTimestamp!!, "Ignoring payment notification/activation from sync transcript; payment row arrives via SyncMessage.OutgoingPayment.")
        dataMessage.isMediaMessage || dataMessage.giftBadge != null || dataMessage.isViewOnce == true -> threadId = handleSynchronizeSentMediaMessage(context, sent, envelope.clientTimestamp!!, senderRecipient)
        dataMessage.pollCreate != null -> threadId = handleSynchronizedPollCreate(envelope, dataMessage, sent, senderRecipient)
        dataMessage.pollVote != null -> {
          val destination = getSyncMessageDestination(sent)
          DataMessageProcessor.handlePollVote(context, envelope, dataMessage, senderRecipient, destination, earlyMessageCacheEntry, batchCache)
          threadId = SignalDatabase.threads.getOrCreateThreadIdFor(getSyncMessageDestination(sent))
        }
        dataMessage.pollTerminate != null -> threadId = handleSynchronizedPollEnd(envelope, dataMessage, sent, senderRecipient, earlyMessageCacheEntry, batchCache)
        dataMessage.pinMessage != null -> threadId = handleSynchronizedPinMessage(envelope, dataMessage, sent, senderRecipient, earlyMessageCacheEntry, batchCache)
        dataMessage.unpinMessage != null -> {
          val destination = getSyncMessageDestination(sent)
          DataMessageProcessor.handleUnpinMessage(envelope, dataMessage, senderRecipient, destination, earlyMessageCacheEntry, batchCache)
          threadId = SignalDatabase.threads.getOrCreateThreadIdFor(destination)
        }
        dataMessage.adminDelete != null -> {
          DataMessageProcessor.handleAdminRemoteDelete(context, envelope, dataMessage, senderRecipient, threadRecipient, earlyMessageCacheEntry, batchCache)
          threadId = SignalDatabase.threads.getOrCreateThreadIdFor(getSyncMessageDestination(sent))
        }
        dataMessage.isProfileKeyUpdate -> log(envelope.clientTimestamp!!, "Sent transcript for a profile key update. Nothing to insert.")
        !dataMessage.body.isNullOrEmpty() -> threadId = handleSynchronizeSentTextMessage(sent, envelope.clientTimestamp!!)
        else -> warn(envelope.clientTimestamp!!, "Sent transcript has no content we know how to handle. Ignoring. Flags: ${dataMessage.flags}")
      }

      if (groupId != null && SignalDatabase.groups.isUnknownGroup(groupId)) {
        DataMessageProcessor.handleUnknownGroupMessage(envelope.clientTimestamp!!, dataMessage.groupV2!!)
      }

      if (dataMessage.profileKey.isNotEmpty()) {
        val recipient: Recipient = getSyncMessageDestination(sent)
        if (!recipient.isSystemContact && !recipient.isProfileSharing) {
          SignalDatabase.recipients.setProfileSharing(recipient.id, true)
        }
      }

      if (threadId != -1L) {
        SignalDatabase.threads.setRead(threadId)
        AppDependencies.messageNotifier.updateNotification(context)
      }

      if (SignalStore.rateLimit.needsRecaptcha()) {
        log(envelope.clientTimestamp!!, "Got a sent transcript while in reCAPTCHA mode. Assuming we're good to message again.")
        RateLimitUtil.retryAllRateLimitedMessages()
      }

      SignalStore.misc.lastSyncMessageSeenTimeMs = System.currentTimeMillis()
    } catch (e: MmsException) {
      throw StorageFailedException(e, metadata.sourceServiceId.toString(), metadata.sourceDeviceId)
    }
  }

  private fun handlePniIdentityKeys(envelope: Envelope, sent: Sent) {
    for (status in sent.unidentifiedStatus) {
      if (status.destinationPniIdentityKey == null) {
        continue
      }

      val pni = PNI.parsePrefixedOrNull(status.destinationServiceId, status.destinationServiceIdBinary)
      if (pni == null) {
        continue
      }

      val address = SignalProtocolAddress(pni.toString(), SignalServiceAddress.DEFAULT_DEVICE_ID)

      if (AppDependencies.protocolStore.aci().identities().getIdentity(address) != null) {
        log(envelope.clientTimestamp!!, "Ignoring identity on sent transcript for $pni because we already have one.")
        continue
      }

      try {
        log(envelope.clientTimestamp!!, "Saving identity from sent transcript for $pni")
        val identityKey = IdentityKey(status.destinationPniIdentityKey!!.toByteArray())
        AppDependencies.protocolStore.aci().identities().saveIdentity(address, identityKey)
      } catch (e: InvalidKeyException) {
        warn(envelope.clientTimestamp!!, "Failed to deserialize identity key for $pni")
      }
    }
  }

  private fun getSyncMessageDestination(message: Sent): Recipient {
    return if (message.message.hasGroupContext) {
      Recipient.externalPossiblyMigratedGroup(GroupId.v2(message.message!!.groupV2!!.groupMasterKey))
    } else {
      Recipient.externalPush(SignalServiceAddress(ServiceId.parseOrThrow(message.destinationServiceId, message.destinationServiceIdBinary), message.destinationE164))
    }
  }

  @Throws(MmsException::class)
  private fun handleSynchronizeSentEditMessage(
    context: Context,
    envelope: Envelope,
    sent: Sent,
    senderRecipient: Recipient,
    earlyMessageCacheEntry: EarlyMessageCacheEntry?,
    batchCache: BatchCache
  ) {
    val editMessage: EditMessage = sent.editMessage!!
    val targetSentTimestamp: Long = editMessage.targetSentTimestamp!!
    val targetMessage: MessageRecord? = SignalDatabase.messages.getMessageFor(targetSentTimestamp, senderRecipient.id)
    val senderRecipientId = senderRecipient.id

    if (targetMessage == null) {
      warn(envelope.clientTimestamp!!, "[handleSynchronizeSentEditMessage] Could not find matching message! targetTimestamp: $targetSentTimestamp  author: $senderRecipientId")
      if (earlyMessageCacheEntry != null) {
        AppDependencies.earlyMessageCache.store(senderRecipientId, targetSentTimestamp, earlyMessageCacheEntry)
        batchCache.requiresEarlyMessageProcessing()
      }
    } else if (!targetMessage.isViewOnce && MessageConstraintsUtil.isValidEditMessageReceive(targetMessage, senderRecipient, envelope.serverTimestamp!!)) {
      val message: DataMessage = editMessage.dataMessage!!
      val toRecipient: Recipient = if (message.hasGroupContext) {
        val groupRecipient = Recipient.externalPossiblyMigratedGroup(GroupId.v2(message.groupV2!!.groupMasterKey))
        if (!groupRecipient.isActiveGroup) {
          warn(envelope.clientTimestamp!!, "[handleSynchronizeSentEditMessage] Group is inactive, skipping sync edit message")
          return
        }
        groupRecipient
      } else {
        Recipient.externalPush(ServiceId.parseOrThrow(sent.destinationServiceId, sent.destinationServiceIdBinary))
      }

      if (message.isMediaMessage) {
        handleSynchronizeSentEditMediaMessage(targetMessage, toRecipient, sent, message, envelope.clientTimestamp!!)
      } else {
        handleSynchronizeSentEditTextMessage(targetMessage, toRecipient, sent, message, envelope.clientTimestamp!!)
      }
    } else {
      warn(envelope.clientTimestamp!!, "[handleSynchronizeSentEditMessage] Invalid message edit! editTime: ${envelope.serverTimestamp}, targetTime: ${targetMessage.serverTimestamp}, sendAuthor: $senderRecipientId, targetAuthor: ${targetMessage.fromRecipient.id}, targetViewOnce: ${targetMessage.isViewOnce}")
    }
  }

  private fun handleSynchronizeSentEditTextMessage(
    targetMessage: MessageRecord,
    toRecipient: Recipient,
    sent: Sent,
    message: DataMessage,
    envelopeTimestamp: Long
  ) {
    log(envelopeTimestamp, "Synchronize sent edit text message for message: ${targetMessage.id}")

    val body = message.body ?: ""
    val bodyRanges = message.bodyRanges.filter { Utils.allAreNull(it.mentionAci, it.mentionAciBinary) }.toBodyRangeList()

    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(toRecipient)
    val isGroup = toRecipient.isGroup
    val messageId: Long

    if (isGroup) {
      val outgoingMessage = OutgoingMessage(
        recipient = toRecipient,
        body = body,
        timestamp = sent.timestamp!!,
        expiresIn = targetMessage.expiresIn,
        expireTimerVersion = targetMessage.expireTimerVersion,
        isSecure = true,
        bodyRanges = bodyRanges,
        messageToEdit = targetMessage.id
      )

      messageId = SignalDatabase.messages.insertMessageOutbox(outgoingMessage, threadId, false, GroupReceiptTable.STATUS_UNKNOWN, null).messageId
      updateGroupReceiptStatus(sent, messageId, toRecipient.requireGroupId())
    } else {
      val outgoingTextMessage = OutgoingMessage(
        threadRecipient = toRecipient,
        sentTimeMillis = sent.timestamp!!,
        body = body,
        expiresIn = targetMessage.expiresIn,
        expireTimerVersion = targetMessage.expireTimerVersion,
        isUrgent = true,
        isSecure = true,
        bodyRanges = bodyRanges,
        messageToEdit = targetMessage.id
      )
      messageId = SignalDatabase.messages.insertMessageOutbox(outgoingTextMessage, threadId, false, null).messageId
      SignalDatabase.messages.markUnidentified(messageId, sent.isUnidentified(toRecipient.serviceId.orNull()))
    }

    SignalDatabase.messages.markAsSent(messageId)
    if (targetMessage.expireStarted > 0) {
      SignalDatabase.messages.markExpireStarted(messageId, targetMessage.expireStarted)
      AppDependencies.expiringMessageManager.scheduleDeletion(messageId, true, targetMessage.expireStarted, targetMessage.expireStarted)
    }

    if (toRecipient.isSelf) {
      SignalDatabase.messages.incrementDeliveryReceiptCount(sent.timestamp!!, toRecipient.id, System.currentTimeMillis())
      SignalDatabase.messages.incrementReadReceiptCount(sent.timestamp!!, toRecipient.id, System.currentTimeMillis())
    }
  }

  private fun handleSynchronizeSentEditMediaMessage(
    targetMessage: MessageRecord,
    toRecipient: Recipient,
    sent: Sent,
    message: DataMessage,
    envelopeTimestamp: Long
  ) {
    log(envelopeTimestamp, "Synchronize sent edit media message for: ${targetMessage.id}")

    val targetQuote = (targetMessage as? MmsMessageRecord)?.quote
    val quote: QuoteModel? = if (targetQuote != null && message.quote != null) {
      QuoteModel(
        id = targetQuote.id,
        author = targetQuote.author,
        text = targetQuote.displayText.toString(),
        missingState = targetQuote.missingState,
        attachment = null,
        mentions = null,
        type = targetQuote.quoteType,
        bodyRanges = null,
        groupRecipientId = targetQuote.groupRecipientId
      )
    } else {
      null
    }

    val sharedContacts: List<Contact> = DataMessageProcessor.getContacts(message)
    val previews: List<LinkPreview> = DataMessageProcessor.getLinkPreviews(message.preview, message.body ?: "", false)
    val mentions: List<Mention> = DataMessageProcessor.getMentions(message.bodyRanges)
    val bodyRanges: BodyRangeList? = message.bodyRanges.toBodyRangeList()

    val syncAttachments = message.attachments.toPointersWithinLimit().filter {
      MediaUtil.SlideType.LONG_TEXT == MediaUtil.getSlideTypeFromContentType(it.contentType)
    }

    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(toRecipient)
    val mediaMessage = OutgoingMessage(
      recipient = toRecipient,
      body = message.body ?: "",
      attachments = syncAttachments.ifEmpty { (targetMessage as? MmsMessageRecord)?.slideDeck?.asAttachments() ?: emptyList() },
      timestamp = sent.timestamp!!,
      expiresIn = targetMessage.expiresIn,
      expireTimerVersion = targetMessage.expireTimerVersion,
      quote = quote,
      contacts = sharedContacts,
      previews = previews,
      mentions = mentions,
      bodyRanges = bodyRanges,
      isSecure = true,
      messageToEdit = targetMessage.id
    )

    val messageId: Long = SignalDatabase.messages.insertMessageOutbox(mediaMessage, threadId, false, GroupReceiptTable.STATUS_UNKNOWN, null).messageId

    if (toRecipient.isGroup) {
      updateGroupReceiptStatus(sent, messageId, toRecipient.requireGroupId())
    } else {
      SignalDatabase.messages.markUnidentified(messageId, sent.isUnidentified(toRecipient.serviceId.orNull()))
    }

    SignalDatabase.messages.markAsSent(messageId)

    val attachments: List<DatabaseAttachment> = SignalDatabase.attachments.getAttachmentsForMessage(messageId)

    if (targetMessage.expireStarted > 0) {
      SignalDatabase.messages.markExpireStarted(messageId, targetMessage.expireStarted)
      AppDependencies.expiringMessageManager.scheduleDeletion(messageId, true, targetMessage.expireStarted, targetMessage.expireStarted)
    }

    if (toRecipient.isSelf) {
      SignalDatabase.messages.incrementDeliveryReceiptCount(sent.timestamp!!, toRecipient.id, System.currentTimeMillis())
      SignalDatabase.messages.incrementReadReceiptCount(sent.timestamp!!, toRecipient.id, System.currentTimeMillis())
    }

    if (syncAttachments.isNotEmpty()) {
      SignalDatabase.runPostSuccessfulTransaction {
        val downloadJobs: List<AttachmentDownloadJob> = attachments.map { AttachmentDownloadJob(messageId = messageId, attachmentId = it.attachmentId, forceDownload = it.isSticker) }
        AppDependencies.jobManager.addAll(downloadJobs)
      }
    }
  }

  @Throws(MmsException::class)
  private fun handleSynchronizeSentStoryMessage(envelope: Envelope, sent: Sent) {
    log(envelope.clientTimestamp!!, "Synchronize sent story message for " + sent.timestamp)

    val manifest = SentStorySyncManifest.fromRecipientsSet(sent.storyMessageRecipients)

    if (sent.isRecipientUpdate == true) {
      log(envelope.clientTimestamp!!, "Processing recipient update for story message and exiting...")
      SignalDatabase.storySends.applySentStoryManifest(manifest, sent.timestamp!!)
      return
    }

    val storyMessage: StoryMessage = sent.storyMessage!!
    val distributionIds: Set<DistributionId> = manifest.getDistributionIdSet()
    val groupId: GroupId.V2? = storyMessage.group?.groupId
    val groupRecipient: Recipient? = groupId?.let { SignalDatabase.recipients.getByGroupId(groupId) }?.map { Recipient.resolved(it) }?.orElse(null)
    val textStoryBody: String? = StoryMessageProcessor.serializeTextAttachment(storyMessage)
    val bodyRanges: BodyRangeList? = storyMessage.bodyRanges.toBodyRangeList()
    val storyType: StoryType = storyMessage.type

    if (groupRecipient != null && !groupRecipient.isActiveGroup) {
      warn(envelope.clientTimestamp!!, "Group recipient is not active! Skipping story send sync")
      return
    }

    val linkPreviews: List<LinkPreview> = DataMessageProcessor.getLinkPreviews(
      previews = listOfNotNull(storyMessage.textAttachment?.preview),
      body = "",
      isStoryEmbed = true
    )

    val attachments: List<Attachment> = listOfNotNull(storyMessage.fileAttachment?.toPointer())

    for (distributionId in distributionIds) {
      val distributionRecipientId = SignalDatabase.distributionLists.getOrCreateByDistributionId(distributionId, manifest)
      val distributionListRecipient = Recipient.resolved(distributionRecipientId)
      insertSentStoryMessage(sent, distributionListRecipient, null, textStoryBody, attachments, sent.timestamp!!, storyType, linkPreviews, bodyRanges)
    }

    if (groupRecipient != null) {
      insertSentStoryMessage(sent, groupRecipient, groupId, textStoryBody, attachments, sent.timestamp!!, storyType, linkPreviews, bodyRanges)
    }

    SignalDatabase.storySends.applySentStoryManifest(manifest, sent.timestamp!!)
  }

  @Throws(MmsException::class)
  private fun insertSentStoryMessage(
    sent: Sent,
    recipient: Recipient,
    groupId: GroupId.V2?,
    textStoryBody: String?,
    pendingAttachments: List<Attachment>,
    sentAtTimestamp: Long,
    storyType: StoryType,
    linkPreviews: List<LinkPreview>,
    bodyRanges: BodyRangeList?
  ) {
    if (SignalDatabase.messages.isOutgoingStoryAlreadyInDatabase(recipient.id, sentAtTimestamp)) {
      warn(sentAtTimestamp, "Already inserted this story.")
      return
    }

    val mediaMessage = OutgoingMessage(
      recipient = recipient,
      body = textStoryBody,
      attachments = pendingAttachments,
      timestamp = sentAtTimestamp,
      storyType = storyType,
      previews = linkPreviews,
      bodyRanges = bodyRanges,
      isSecure = true
    )

    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(recipient)
    val messageId: Long = SignalDatabase.messages.insertMessageOutbox(mediaMessage, threadId, false, GroupReceiptTable.STATUS_UNDELIVERED, null).messageId

    if (groupId != null) {
      updateGroupReceiptStatus(sent, messageId, recipient.requireGroupId())
    } else if (recipient.distributionListId.isPresent) {
      updateGroupReceiptStatusForDistributionList(sent, messageId, recipient.distributionListId.get())
    } else {
      SignalDatabase.messages.markUnidentified(messageId, sent.isUnidentified(recipient.serviceId.orNull()))
    }

    SignalDatabase.messages.markAsSent(messageId)

    val allAttachments = SignalDatabase.attachments.getAttachmentsForMessage(messageId)
    val attachments: List<DatabaseAttachment> = allAttachments.filterNot { it.isSticker }

    if (recipient.isSelf) {
      SignalDatabase.messages.incrementDeliveryReceiptCount(sent.timestamp!!, recipient.id, System.currentTimeMillis())
      SignalDatabase.messages.incrementReadReceiptCount(sent.timestamp!!, recipient.id, System.currentTimeMillis())
    }

    SignalDatabase.runPostSuccessfulTransaction {
      val downloadJobs: List<AttachmentDownloadJob> = attachments.map { AttachmentDownloadJob(messageId = messageId, attachmentId = it.attachmentId, forceDownload = false) }
      AppDependencies.jobManager.addAll(downloadJobs)
    }
  }

  private fun handleGroupRecipientUpdate(sent: Sent, envelopeTimestamp: Long) {
    log(envelopeTimestamp, "Group recipient update.")

    val recipient = getSyncMessageDestination(sent)
    if (!recipient.isGroup) {
      warn("Got recipient update for a non-group message! Skipping.")
      return
    }

    val record = SignalDatabase.messages.getMessageFor(sent.timestamp!!, Recipient.self().id)
    if (record == null) {
      warn("Got recipient update for non-existing message! Skipping.")
      return
    }

    updateGroupReceiptStatus(sent, record.id, recipient.requireGroupId())
  }

  private fun updateGroupReceiptStatus(sent: Sent, messageId: Long, groupString: GroupId) {
    val messageRecipientIds: Map<RecipientId, Boolean> = sent.serviceIdsToUnidentifiedStatus.mapKeys { RecipientIds.from(it.key) }
    val members: List<RecipientId> = SignalDatabase.groups.getGroupMembers(groupString, GroupTable.MemberSet.FULL_MEMBERS_EXCLUDING_SELF).map { it.id }
    val localReceipts: Map<RecipientId, Int> = SignalDatabase.groupReceipts.getGroupReceiptInfo(messageId).associate { it.recipientId to it.status }

    for (messageRecipientId in messageRecipientIds.keys) {
      if ((localReceipts[messageRecipientId] ?: GroupReceiptTable.STATUS_UNKNOWN) < GroupReceiptTable.STATUS_UNDELIVERED) {
        SignalDatabase.groupReceipts.update(messageRecipientId, messageId, GroupReceiptTable.STATUS_UNDELIVERED, sent.timestamp!!)
      } else if (!localReceipts.containsKey(messageRecipientId)) {
        SignalDatabase.groupReceipts.insert(listOf(messageRecipientId), messageId, GroupReceiptTable.STATUS_UNDELIVERED, sent.timestamp!!)
      }
    }

    val unidentifiedStatus = members.map { Pair(it, messageRecipientIds[it] ?: false) }

    SignalDatabase.groupReceipts.setUnidentified(unidentifiedStatus, messageId)
  }

  private fun updateGroupReceiptStatusForDistributionList(sent: Sent, messageId: Long, distributionListId: DistributionListId) {
    val messageRecipientIds: Map<RecipientId, Boolean> = sent.serviceIdsToUnidentifiedStatus.mapKeys { RecipientIds.from(it.key) }
    val members: List<RecipientId> = SignalDatabase.distributionLists.getMembers(distributionListId)
    val localReceipts: Map<RecipientId, Int> = SignalDatabase.groupReceipts.getGroupReceiptInfo(messageId).associate { it.recipientId to it.status }

    for (messageRecipientId in messageRecipientIds.keys) {
      if ((localReceipts[messageRecipientId] ?: GroupReceiptTable.STATUS_UNKNOWN) < GroupReceiptTable.STATUS_UNDELIVERED) {
        SignalDatabase.groupReceipts.update(messageRecipientId, messageId, GroupReceiptTable.STATUS_UNDELIVERED, sent.timestamp!!)
      } else if (!localReceipts.containsKey(messageRecipientId)) {
        SignalDatabase.groupReceipts.insert(listOf(messageRecipientId), messageId, GroupReceiptTable.STATUS_UNDELIVERED, sent.timestamp!!)
      }
    }

    val unidentifiedStatus = members.map { Pair(it, messageRecipientIds[it] ?: false) }

    SignalDatabase.groupReceipts.setUnidentified(unidentifiedStatus, messageId)
  }

  @Throws(IOException::class, GroupChangeBusyException::class)
  private fun handleSynchronizeSentGv2Update(context: Context, envelope: Envelope, sent: Sent) {
    log(envelope.clientTimestamp!!, "Synchronize sent GV2 update for message with timestamp " + sent.timestamp!!)

    val dataMessage: DataMessage = sent.message!!
    val groupId: GroupId.V2? = dataMessage.groupV2?.groupId

    if (groupId == null) {
      warn(envelope.clientTimestamp!!, "GV2 update missing group id")
      return
    }

    if (MessageContentProcessor.updateGv2GroupFromServerOrP2PChange(context, envelope.clientTimestamp!!, dataMessage.groupV2!!, SignalDatabase.groups.getGroup(groupId), triggeringMessage = TriggeringMessage(serverGuid = null, receivedTime = null, sentBySelf = true, sender = SignalStore.account.requireAci(), deleteData = dataMessage.groupV2!!.deleteData)) == null) {
      log(envelope.clientTimestamp!!, "Ignoring GV2 message for group we are not currently in $groupId")
    }
  }

  @Throws(MmsException::class)
  private fun handleSynchronizeSentExpirationUpdate(sent: Sent, sideEffect: Boolean = false): Long {
    log(sent.timestamp!!, "Synchronize sent expiration update. sideEffect: $sideEffect")

    val groupId: GroupId? = getSyncMessageDestination(sent).groupId.orNull()

    if (groupId != null && groupId.isV2) {
      warn(sent.timestamp!!, "Expiration update received for GV2. Ignoring.")
      return -1
    }

    val recipient: Recipient = getSyncMessageDestination(sent)
    val threadId: Long = SignalDatabase.threads.getOrCreateThreadIdFor(recipient)
    val expirationUpdateMessage: OutgoingMessage = OutgoingMessage.expirationUpdateMessage(
      threadRecipient = recipient,
      sentTimeMillis = if (sideEffect) sent.timestamp!! - 1 else sent.timestamp!!,
      expiresIn = sent.message!!.expireTimerDuration.inWholeMilliseconds,
      expireTimerVersion = sent.message!!.expireTimerVersion ?: 1
    )

    if (sent.message?.expireTimerVersion == null) {
      // TODO [expireVersion] After unsupported builds expire, we can remove this branch
      SignalDatabase.recipients.setExpireMessagesWithoutIncrementingVersion(recipient.id, sent.message!!.expireTimerDuration.inWholeSeconds.toInt())
      val messageId: Long = SignalDatabase.messages.insertMessageOutbox(expirationUpdateMessage, threadId, false, null).messageId
      SignalDatabase.messages.markAsSent(messageId)
    } else if (sent.message!!.expireTimerVersion!! >= recipient.expireTimerVersion) {
      SignalDatabase.recipients.setExpireMessages(recipient.id, sent.message!!.expireTimerDuration.inWholeSeconds.toInt(), sent.message!!.expireTimerVersion!!)

      if (sent.message!!.expireTimerDuration != recipient.expiresInSeconds.seconds) {
        log(sent.timestamp!!, "Inserting update message as timer value changed")
        val messageId: Long = SignalDatabase.messages.insertMessageOutbox(expirationUpdateMessage, threadId, false, null).messageId
        SignalDatabase.messages.markAsSent(messageId)
      }
    } else {
      warn(sent.timestamp!!, "[SynchronizeExpiration] Ignoring expire timer update with old version. Received: ${sent.message!!.expireTimerVersion}, Current: ${recipient.expireTimerVersion}")
    }

    return threadId
  }

  @Throws(MmsException::class, BadGroupIdException::class)
  private fun handleSynchronizeSentStoryReply(sent: Sent, envelopeTimestamp: Long): Long {
    log(envelopeTimestamp, "Synchronize sent story reply for " + sent.timestamp!!)

    try {
      val dataMessage: DataMessage = sent.message!!
      val storyContext: DataMessage.StoryContext = dataMessage.storyContext!!

      val reaction: DataMessage.Reaction? = dataMessage.reaction
      val parentStoryId: ParentStoryId
      val authorServiceId: ServiceId = ACI.parseOrThrow(storyContext.authorAci, storyContext.authorAciBinary)
      val sentTimestamp: Long = storyContext.sentTimestamp!!
      val recipient: Recipient = getSyncMessageDestination(sent)
      var quoteModel: QuoteModel? = null
      var expiresInMillis = 0L
      val storyAuthorRecipient: RecipientId = RecipientIds.from(authorServiceId)
      val storyMessageId: Long = SignalDatabase.messages.getStoryId(storyAuthorRecipient, sentTimestamp).id
      val story: MmsMessageRecord = SignalDatabase.messages.getMessageRecord(storyMessageId).withAttachments() as MmsMessageRecord
      val threadRecipientId: RecipientId? = SignalDatabase.threads.getRecipientForThreadId(story.threadId)?.id
      val groupStory: Boolean = threadRecipientId != null && (SignalDatabase.groups.getGroup(threadRecipientId).orNull()?.isActive ?: false)
      var bodyRanges: BodyRangeList? = null

      val body: String? = if (EmojiUtil.isEmoji(reaction?.emoji)) {
        reaction!!.emoji
      } else if (dataMessage.body != null) {
        bodyRanges = dataMessage.bodyRanges.toBodyRangeList()
        dataMessage.body
      } else {
        null
      }

      if (dataMessage.hasGroupContext) {
        parentStoryId = GroupReply(storyMessageId)
      } else if (groupStory || story.storyType.isStoryWithReplies) {
        parentStoryId = DirectReply(storyMessageId)

        var quoteBody = ""
        var bodyBodyRanges: BodyRangeList? = null
        if (story.storyType.isTextStory) {
          quoteBody = story.body
          bodyBodyRanges = story.messageRanges
        }
        quoteModel = QuoteModel(sentTimestamp, storyAuthorRecipient, quoteBody, QuoteMissingState.None, story.slideDeck.asAttachments().firstOrNull(), emptyList(), QuoteModel.Type.NORMAL, bodyBodyRanges)
        expiresInMillis = dataMessage.expireTimerDuration.inWholeMilliseconds
      } else {
        warn(envelopeTimestamp, "Story has replies disabled. Dropping reply.")
        return -1L
      }

      val mediaMessage = OutgoingMessage(
        recipient = recipient,
        body = body,
        timestamp = sent.timestamp!!,
        expiresIn = expiresInMillis,
        parentStoryId = parentStoryId,
        isStoryReaction = reaction != null,
        quote = quoteModel,
        mentions = DataMessageProcessor.getMentions(dataMessage.bodyRanges),
        bodyRanges = bodyRanges,
        isSecure = true
      )

      if (recipient.expiresInSeconds != dataMessage.expireTimerDuration.inWholeSeconds.toInt() || ((dataMessage.expireTimerVersion ?: -1) > recipient.expireTimerVersion)) {
        handleSynchronizeSentExpirationUpdate(sent, sideEffect = true)
      }

      val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(recipient)
      val messageId: Long = SignalDatabase.messages.insertMessageOutbox(mediaMessage, threadId, false, GroupReceiptTable.STATUS_UNKNOWN, null).messageId

      if (recipient.isGroup) {
        updateGroupReceiptStatus(sent, messageId, recipient.requireGroupId())
      } else {
        SignalDatabase.messages.markUnidentified(messageId, sent.isUnidentified(recipient.serviceId.orNull()))
      }

      SignalDatabase.messages.markAsSent(messageId)
      if (dataMessage.expireTimerDuration > Duration.ZERO) {
        SignalDatabase.messages.markExpireStarted(messageId, sent.expirationStartTimestamp ?: 0)

        AppDependencies
          .expiringMessageManager
          .scheduleDeletion(messageId, true, sent.expirationStartTimestamp ?: 0, dataMessage.expireTimerDuration.inWholeMilliseconds)
      }
      if (recipient.isSelf) {
        SignalDatabase.messages.incrementDeliveryReceiptCount(sent.timestamp!!, recipient.id, System.currentTimeMillis())
        SignalDatabase.messages.incrementReadReceiptCount(sent.timestamp!!, recipient.id, System.currentTimeMillis())
      }

      return threadId
    } catch (e: NoSuchMessageException) {
      warn(envelopeTimestamp, "Couldn't find story for reply.", e)
      return -1L
    }
  }

  @Throws(MmsException::class, BadGroupIdException::class)
  private fun handleSynchronizeSentMediaMessage(context: Context, sent: Sent, envelopeTimestamp: Long, senderRecipient: Recipient): Long {
    log(envelopeTimestamp, "Synchronize sent media message for " + sent.timestamp!!)

    val syncDestinationRecipient: Recipient = getSyncMessageDestination(sent)
    val dataMessage: DataMessage = sent.message!!
    val quoteModel: QuoteModel? = DataMessageProcessor.getValidatedQuote(context, envelopeTimestamp, dataMessage, senderRecipient, syncDestinationRecipient)
    val sticker: Attachment? = DataMessageProcessor.getStickerAttachment(envelopeTimestamp, dataMessage)
    val sharedContacts: List<Contact> = DataMessageProcessor.getContacts(dataMessage)
    val previews: List<LinkPreview> = DataMessageProcessor.getLinkPreviews(dataMessage.preview, dataMessage.body ?: "", false)
    val mentions: List<Mention> = DataMessageProcessor.getMentions(dataMessage.bodyRanges)
    val giftBadge: GiftBadge? = if (dataMessage.giftBadge?.receiptCredentialPresentation != null) GiftBadge.Builder().redemptionToken(dataMessage.giftBadge!!.receiptCredentialPresentation!!).build() else null
    val viewOnce: Boolean = dataMessage.isViewOnce == true
    val bodyRanges: BodyRangeList? = dataMessage.bodyRanges.toBodyRangeList()
    val syncAttachments: List<Attachment> = listOfNotNull(sticker) + if (viewOnce) listOf<Attachment>(TombstoneAttachment.forNonQuote(MediaUtil.VIEW_ONCE)) else dataMessage.attachments.toPointersWithinLimit()

    val mediaMessage = OutgoingMessage(
      recipient = syncDestinationRecipient,
      body = dataMessage.body ?: "",
      attachments = syncAttachments,
      timestamp = sent.timestamp!!,
      expiresIn = dataMessage.expireTimerDuration.inWholeMilliseconds,
      viewOnce = viewOnce,
      quote = quoteModel,
      contacts = sharedContacts,
      previews = previews,
      mentions = mentions,
      giftBadge = giftBadge,
      bodyRanges = bodyRanges,
      isSecure = true
    )

    if (syncDestinationRecipient.expiresInSeconds != dataMessage.expireTimerDuration.inWholeSeconds.toInt() || ((dataMessage.expireTimerVersion ?: -1) > syncDestinationRecipient.expireTimerVersion)) {
      handleSynchronizeSentExpirationUpdate(sent, sideEffect = true)
    }

    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(syncDestinationRecipient)
    val insertResult = SignalDatabase.messages.insertMessageOutbox(mediaMessage, threadId, false, GroupReceiptTable.STATUS_UNKNOWN, null)
    val messageId = insertResult.messageId
    log(envelopeTimestamp, "Inserted sync message as messageId $messageId")

    if (syncDestinationRecipient.isGroup) {
      updateGroupReceiptStatus(sent, messageId, syncDestinationRecipient.requireGroupId())
    } else {
      SignalDatabase.messages.markUnidentified(messageId, sent.isUnidentified(syncDestinationRecipient.serviceId.orNull()))
    }

    SignalDatabase.messages.markAsSent(messageId)

    if (dataMessage.expireTimerDuration > Duration.ZERO) {
      SignalDatabase.messages.markExpireStarted(messageId, sent.expirationStartTimestamp ?: 0)

      AppDependencies.expiringMessageManager.scheduleDeletion(messageId, true, sent.expirationStartTimestamp ?: 0, dataMessage.expireTimerDuration.inWholeMilliseconds)
    }
    if (syncDestinationRecipient.isSelf) {
      SignalDatabase.messages.incrementDeliveryReceiptCount(sent.timestamp!!, syncDestinationRecipient.id, System.currentTimeMillis())
      SignalDatabase.messages.incrementReadReceiptCount(sent.timestamp!!, syncDestinationRecipient.id, System.currentTimeMillis())
    }

    SignalDatabase.runPostSuccessfulTransaction {
      if (insertResult.insertedAttachments != null) {
        val downloadJobs: List<AttachmentDownloadJob> = insertResult.insertedAttachments.mapNotNull { (attachment, attachmentId) ->
          if (attachment.isSticker) {
            if (attachment.transferState != AttachmentTable.TRANSFER_PROGRESS_DONE) {
              AttachmentDownloadJob(messageId = insertResult.messageId, attachmentId = attachmentId, forceDownload = true)
            } else {
              null
            }
          } else {
            AttachmentDownloadJob(messageId = insertResult.messageId, attachmentId = attachmentId, forceDownload = false)
          }
        }
        AppDependencies.jobManager.addAll(downloadJobs)
      }

      if (insertResult.quoteAttachmentId != null && SignalStore.backup.backsUpMedia) {
        SignalDatabase.attachments.createRemoteKeyIfNecessary(insertResult.quoteAttachmentId)
        AppDependencies.jobManager.add(UploadAttachmentToArchiveJob(insertResult.quoteAttachmentId))
      }
    }

    return threadId
  }

  @Throws(MmsException::class, BadGroupIdException::class)
  private fun handleSynchronizeSentTextMessage(sent: Sent, envelopeTimestamp: Long): Long {
    log(envelopeTimestamp, "Synchronize sent text message for " + sent.timestamp!!)

    val recipient = getSyncMessageDestination(sent)
    val dataMessage: DataMessage = sent.message!!
    val body = dataMessage.body ?: ""
    val expiresInMillis = dataMessage.expireTimerDuration.inWholeMilliseconds
    val bodyRanges = dataMessage.bodyRanges.filter { Utils.allAreNull(it.mentionAci, it.mentionAciBinary) }.toBodyRangeList()

    if (recipient.expiresInSeconds != dataMessage.expireTimerDuration.inWholeSeconds.toInt() || ((dataMessage.expireTimerVersion ?: -1) > recipient.expireTimerVersion)) {
      handleSynchronizeSentExpirationUpdate(sent, sideEffect = true)
    }

    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(recipient)
    val isGroup = recipient.isGroup
    val messageId: Long

    if (isGroup) {
      val outgoingMessage = OutgoingMessage(
        recipient = recipient,
        body = body,
        timestamp = sent.timestamp!!,
        expiresIn = expiresInMillis,
        isSecure = true,
        bodyRanges = bodyRanges
      )

      messageId = SignalDatabase.messages.insertMessageOutbox(outgoingMessage, threadId, false, GroupReceiptTable.STATUS_UNKNOWN, null).messageId
      updateGroupReceiptStatus(sent, messageId, recipient.requireGroupId())
    } else {
      val outgoingTextMessage = OutgoingMessage.text(threadRecipient = recipient, body = body, expiresIn = expiresInMillis, sentTimeMillis = sent.timestamp!!, bodyRanges = bodyRanges)
      messageId = SignalDatabase.messages.insertMessageOutbox(outgoingTextMessage, threadId, false, null).messageId
      SignalDatabase.messages.markUnidentified(messageId, sent.isUnidentified(recipient.serviceId.orNull()))
    }

    log(envelopeTimestamp, "Inserted sync message as messageId $messageId")

    SignalDatabase.messages.markAsSent(messageId)

    if (expiresInMillis > 0) {
      SignalDatabase.messages.markExpireStarted(messageId, sent.expirationStartTimestamp ?: 0)
      AppDependencies.expiringMessageManager.scheduleDeletion(messageId, isGroup, sent.expirationStartTimestamp ?: 0, expiresInMillis)
    }

    if (recipient.isSelf) {
      SignalDatabase.messages.incrementDeliveryReceiptCount(sent.timestamp!!, recipient.id, System.currentTimeMillis())
      SignalDatabase.messages.incrementReadReceiptCount(sent.timestamp!!, recipient.id, System.currentTimeMillis())
    }

    return threadId
  }

  private fun handleSynchronizeRequestMessage(message: Request, envelopeTimestamp: Long) {
    if (SignalStore.account.isPrimaryDevice) {
      log(envelopeTimestamp, "Synchronize request message.")
    } else {
      log(envelopeTimestamp, "Linked device ignoring synchronize request message.")
      return
    }

    when (message.type) {
      Request.Type.CONTACTS -> AppDependencies.jobManager.add(MultiDeviceContactUpdateJob(true))
      Request.Type.BLOCKED -> AppDependencies.jobManager.add(MultiDeviceBlockedUpdateJob())
      Request.Type.CONFIGURATION -> {
        AppDependencies.jobManager.add(
          MultiDeviceConfigurationUpdateJob(
            SignalStore.settings.isReadReceiptsEnabled,
            SignalStore.settings.isTypingIndicatorsEnabled,
            SignalStore.settings.isShowUnidentifiedDeliveryIndicatorsEnabled,
            SignalStore.settings.isLinkPreviewsEnabled
          )
        )
        AppDependencies.jobManager.add(MultiDeviceStickerPackSyncJob())
      }
      Request.Type.KEYS -> AppDependencies.jobManager.add(MultiDeviceKeysUpdateJob())
      else -> warn(envelopeTimestamp, "Unknown request type: ${message.type}")
    }
  }

  private fun handleSynchronizeReadMessage(
    context: Context,
    readMessages: List<Read>,
    envelopeTimestamp: Long,
    earlyMessageCacheEntry: EarlyMessageCacheEntry?,
    batchCache: BatchCache
  ) {
    log(envelopeTimestamp, "Synchronize read message. Count: ${readMessages.size}, Timestamps: ${readMessages.map { it.timestamp }}")

    val threadToLatestRead: MutableMap<Long, Long> = HashMap()
    val unhandled: Collection<MessageTable.SyncMessageId> = SignalDatabase.messages.setTimestampReadFromSyncMessage(readMessages, envelopeTimestamp, threadToLatestRead)
    val markedMessages: List<MarkedMessageInfo> = SignalDatabase.threads.setReadSince(threadToLatestRead)

    if (Util.hasItems(markedMessages)) {
      log("Updating past SignalDatabase.messages: " + markedMessages.size)
      MarkReadReceiver.process(markedMessages)
    }

    for (id in unhandled) {
      warn(envelopeTimestamp, "[handleSynchronizeReadMessage] Could not find matching message! timestamp: ${id.timetamp}  author: ${id.recipientId}")
      if (earlyMessageCacheEntry != null) {
        AppDependencies.earlyMessageCache.store(id.recipientId, id.timetamp, earlyMessageCacheEntry)
      }
    }

    if (unhandled.isNotEmpty() && earlyMessageCacheEntry != null) {
      batchCache.requiresEarlyMessageProcessing()
    }

    SignalStore.misc.lastSyncMessageSeenTimeMs = System.currentTimeMillis()

    AppDependencies
      .messageNotifier
      .apply {
        cancelDelayedNotifications()
        updateNotification(context)
      }
  }

  private fun handleSynchronizeViewedMessage(context: Context, viewedMessages: List<SyncMessage.Viewed>, envelopeTimestamp: Long) {
    log(envelopeTimestamp, "Synchronize view message. Count: ${viewedMessages.size}, Timestamps: ${viewedMessages.map { it.timestamp }}")

    val records = viewedMessages
      .mapNotNull { message ->
        val author = Recipient.externalPush(ACI.parseOrThrow(message.senderAci, message.senderAciBinary)).id
        if (message.timestamp != null) {
          SignalDatabase.messages.getMessageFor(message.timestamp!!, author)
        } else {
          warn(envelopeTimestamp, "Message timestamp null")
          null
        }
      }

    val toMarkViewed = records.map { it.id }

    val toEnqueueDownload = records
      .map { it as MmsMessageRecord }
      .filter { it.storyType.isStory && !it.storyType.isTextStory }

    for (mediaMmsMessageRecord in toEnqueueDownload) {
      Stories.enqueueAttachmentsFromStoryForDownloadSync(mediaMmsMessageRecord, false)
    }

    SignalDatabase.messages.setIncomingMessagesViewed(toMarkViewed)
    SignalDatabase.messages.setOutgoingGiftsRevealed(toMarkViewed)

    SignalStore.misc.lastSyncMessageSeenTimeMs = System.currentTimeMillis()

    AppDependencies.messageNotifier.apply {
      cancelDelayedNotifications()
      updateNotification(context)
    }
  }

  private fun handleSynchronizeViewOnceOpenMessage(context: Context, openMessage: ViewOnceOpen, envelopeTimestamp: Long, earlyMessageCacheEntry: EarlyMessageCacheEntry?, batchCache: BatchCache) {
    log(envelopeTimestamp, "Handling a view-once open for message: " + openMessage.timestamp)

    val author: RecipientId = Recipient.externalPush(ACI.parseOrThrow(openMessage.senderAci, openMessage.senderAciBinary)).id
    val timestamp: Long = if (openMessage.timestamp != null) {
      openMessage.timestamp!!
    } else {
      warn(envelopeTimestamp, "Open message missing timestamp")
      return
    }
    val record: MessageRecord? = SignalDatabase.messages.getMessageFor(timestamp, author)

    if (record != null) {
      SignalDatabase.attachments.deleteAttachmentFilesForViewOnceMessage(record.id)
    } else {
      warn(envelopeTimestamp.toString(), "Got a view-once open message for a message we don't have!")
      if (earlyMessageCacheEntry != null) {
        AppDependencies.earlyMessageCache.store(author, timestamp, earlyMessageCacheEntry)
        batchCache.requiresEarlyMessageProcessing()
      }
    }

    SignalStore.misc.lastSyncMessageSeenTimeMs = System.currentTimeMillis()

    AppDependencies.messageNotifier.apply {
      cancelDelayedNotifications()
      updateNotification(context)
    }
  }

  private fun handleSynchronizeVerifiedMessage(context: Context, verifiedMessage: Verified) {
    log("Synchronize verified message.")

    IdentityUtil.processVerifiedMessage(context, verifiedMessage)
  }

  private fun handleSynchronizeStickerPackOperation(stickerPackOperations: List<StickerPackOperation>, envelopeTimestamp: Long) {
    log(envelopeTimestamp, "Synchronize sticker pack operation.")

    val jobManager = AppDependencies.jobManager

    for (operation in stickerPackOperations) {
      if (operation.packId != null && operation.packKey != null && operation.type != null) {
        val packId = Hex.toStringCondensed(operation.packId!!.toByteArray())
        val packKey = Hex.toStringCondensed(operation.packKey!!.toByteArray())

        when (operation.type!!) {
          StickerPackOperation.Type.INSTALL -> jobManager.add(StickerPackDownloadJob.forInstall(packId, packKey, false))
          StickerPackOperation.Type.REMOVE -> SignalDatabase.stickers.uninstallPacks(setOf(StickerPackId(packId)))
        }
      } else {
        warn("Received incomplete sticker pack operation sync.")
      }
    }
  }

  private fun handleSynchronizeConfigurationMessage(configurationMessage: Configuration, envelopeTimestamp: Long) {
    log(envelopeTimestamp, "Synchronize configuration message.")

    if (configurationMessage.readReceipts != null) {
      SignalStore.settings.isReadReceiptsEnabled = configurationMessage.readReceipts!!
    }

    if (configurationMessage.unidentifiedDeliveryIndicators != null) {
      SignalStore.settings.isShowUnidentifiedDeliveryIndicatorsEnabled = configurationMessage.unidentifiedDeliveryIndicators!!
    }

    if (configurationMessage.typingIndicators != null) {
      SignalStore.settings.isTypingIndicatorsEnabled = configurationMessage.typingIndicators!!
    }

    if (configurationMessage.linkPreviews != null) {
      SignalStore.settings.isLinkPreviewsEnabled = configurationMessage.linkPreviews!!
    }
  }

  private fun handleSynchronizeBlockedListMessage(blockMessage: Blocked, envelopeTimestamp: Long) {
    val blockedAcis = if (blockMessage.blockedAcis.isNotEmpty()) {
      blockMessage.blockedAcis.mapNotNull { blockedAci -> ACI.parseOrNull(blockedAci.aciBinary)?.let { aci -> RecipientTable.BlockedAci(aci, blockedAci.timestamp ?: 0) } }
    } else if (blockMessage.acisBinary.isNotEmpty()) {
      blockMessage.acisBinary.mapNotNull { ACI.parseOrNull(it)?.let { aci -> RecipientTable.BlockedAci(aci) } }
    } else {
      emptyList()
    }

    val blockedE164s = if (blockMessage.blockedE164s.isNotEmpty()) {
      blockMessage.blockedE164s.mapNotNull { blockedE164 -> blockedE164.e164?.let { RecipientTable.BlockedE164(it, blockedE164.timestamp ?: 0) } }
    } else if (blockMessage.numbers.isNotEmpty()) {
      blockMessage.numbers.map { RecipientTable.BlockedE164(it) }
    } else {
      emptyList()
    }

    val blockedGroups = if (blockMessage.blockedGroups.isNotEmpty()) {
      blockMessage.blockedGroups.mapNotNull { group -> group.groupId?.toByteArray()?.let { RecipientTable.BlockedGroup(it, group.timestamp ?: 0) } }
    } else if (blockMessage.groupIds.isNotEmpty()) {
      blockMessage.groupIds.map { RecipientTable.BlockedGroup(it.toByteArray(), 0) }
    } else {
      emptyList()
    }

    log(envelopeTimestamp, "Synchronize block message. Counts: (ACI: ${blockedAcis.size}, E164: ${blockedE164s.size}, Group: ${blockedGroups.size})")

    SignalDatabase.recipients.applyBlockedUpdate(blockedE164s, blockedAcis, blockedGroups)
  }

  private fun handleSynchronizeFetchMessage(fetchType: FetchLatest.Type, envelopeTimestamp: Long) {
    log(envelopeTimestamp, "Received fetch request with type: $fetchType")
    when (fetchType) {
      FetchLatest.Type.LOCAL_PROFILE -> AppDependencies.jobManager.add(RefreshOwnProfileJob())
      FetchLatest.Type.STORAGE_MANIFEST -> AppDependencies.jobManager.add(StorageSyncJob.forRemoteChange())
      FetchLatest.Type.SUBSCRIPTION_STATUS -> RefreshDonationSubscriptionStatusJob.enqueue()
      else -> warn(envelopeTimestamp, "Received a fetch message for an unknown type.")
    }
  }

  @Throws(BadGroupIdException::class)
  private fun handleSynchronizeMessageRequestResponse(response: MessageRequestResponse, envelopeTimestamp: Long) {
    log(envelopeTimestamp, "Synchronize message request response.")

    val recipient: Recipient = if (Utils.anyNotNull(response.threadAci, response.threadAciBinary)) {
      Recipient.externalPush(ACI.parseOrThrow(response.threadAci, response.threadAciBinary))
    } else if (response.groupId != null) {
      val groupId: GroupId = GroupId.push(response.groupId!!)
      Recipient.externalPossiblyMigratedGroup(groupId)
    } else {
      warn("Message request response was missing a thread recipient! Skipping.")
      return
    }

    val threadId: Long = SignalDatabase.threads.getOrCreateThreadIdFor(recipient)

    when (response.type) {
      MessageRequestResponse.Type.ACCEPT -> {
        val wasBlocked = recipient.isBlocked
        SignalDatabase.recipients.setProfileSharing(recipient.id, true)
        SignalDatabase.recipients.setBlocked(recipient.id, false, 0)
        if (recipient.isPushV2Group) {
          log("Message request for a GV2 group was accepted on another device. Ensuring our profile key is up to date in the group.")
          AppDependencies.jobManager.add(GroupV2UpdateSelfProfileKeyJob.withoutLimits(recipient.requireGroupId().requireV2()))
        }
        if (wasBlocked) {
          SignalDatabase.messages.insertMessageOutbox(
            message = OutgoingMessage.unblockedMessage(recipient, System.currentTimeMillis(), TimeUnit.SECONDS.toMillis(recipient.expiresInSeconds.toLong())),
            threadId = threadId
          )
        } else {
          SignalDatabase.messages.insertMessageOutbox(
            message = OutgoingMessage.messageRequestAcceptMessage(recipient, System.currentTimeMillis(), TimeUnit.SECONDS.toMillis(recipient.expiresInSeconds.toLong())),
            threadId = threadId
          )
        }
      }
      MessageRequestResponse.Type.DELETE -> {
        SignalDatabase.recipients.setProfileSharing(recipient.id, false)
        if (threadId > 0) {
          SignalDatabase.threads.deleteConversation(threadId, syncThreadDelete = false)
        }
      }
      MessageRequestResponse.Type.BLOCK -> {
        SignalDatabase.recipients.setBlocked(recipient.id, true, envelopeTimestamp)
        RecipientUtil.updateProfileSharingAfterBlock(recipient, true)
        SignalDatabase.messages.insertMessageOutbox(
          message = OutgoingMessage.blockedMessage(recipient, System.currentTimeMillis(), TimeUnit.SECONDS.toMillis(recipient.expiresInSeconds.toLong())),
          threadId = threadId
        )
      }
      MessageRequestResponse.Type.BLOCK_AND_DELETE -> {
        SignalDatabase.recipients.setBlocked(recipient.id, true, envelopeTimestamp)
        RecipientUtil.updateProfileSharingAfterBlock(recipient, true)
        if (threadId > 0) {
          SignalDatabase.threads.deleteConversation(threadId, syncThreadDelete = false)
        }
      }
      MessageRequestResponse.Type.SPAM -> {
        SignalDatabase.messages.insertMessageOutbox(
          message = OutgoingMessage.reportSpamMessage(recipient, System.currentTimeMillis(), TimeUnit.SECONDS.toMillis(recipient.expiresInSeconds.toLong())),
          threadId = threadId
        )
      }
      MessageRequestResponse.Type.BLOCK_AND_SPAM -> {
        SignalDatabase.recipients.setBlocked(recipient.id, true, envelopeTimestamp)
        RecipientUtil.updateProfileSharingAfterBlock(recipient, true)
        SignalDatabase.messages.insertMessageOutbox(
          message = OutgoingMessage.reportSpamMessage(recipient, System.currentTimeMillis(), TimeUnit.SECONDS.toMillis(recipient.expiresInSeconds.toLong())),
          threadId = threadId
        )
        SignalDatabase.messages.insertMessageOutbox(
          message = OutgoingMessage.blockedMessage(recipient, System.currentTimeMillis(), TimeUnit.SECONDS.toMillis(recipient.expiresInSeconds.toLong())),
          threadId = threadId
        )
      }
      else -> warn("Got an unknown response type! Skipping")
    }
  }

  private fun handleSynchronizeOutgoingPayment(outgoingPayment: SyncMessage.OutgoingPayment, envelopeTimestamp: Long) {
    log(envelopeTimestamp, "Synchronize outgoing payment.")

    val mobileCoin = if (outgoingPayment.mobileCoin != null) {
      outgoingPayment.mobileCoin!!
    } else {
      log(envelopeTimestamp, "Unknown outgoing payment, ignoring.")
      return
    }

    var recipientId: RecipientId? = ServiceId.parseOrNull(outgoingPayment.recipientServiceId)?.let { RecipientIds.from(it) }

    var timestamp: Long = mobileCoin.ledgerBlockTimestamp ?: 0L
    if (timestamp == 0L) {
      timestamp = System.currentTimeMillis()
    }

    var address: MobileCoinPublicAddress? = if (mobileCoin.recipientAddress != null) {
      MobileCoinPublicAddress.fromBytes(mobileCoin.recipientAddress!!.toByteArray())
    } else {
      null
    }

    if (address == null && recipientId == null) {
      log(envelopeTimestamp, "Inserting defrag")
      address = AppDependencies.payments.wallet.mobileCoinPublicAddress
      recipientId = Recipient.self().id
    }

    val uuid = UUID.randomUUID()
    try {
      SignalDatabase.payments
        .createSuccessfulPayment(
          uuid,
          recipientId,
          address!!,
          timestamp,
          mobileCoin.ledgerBlockIndex!!,
          outgoingPayment.note ?: "",
          mobileCoin.amountPicoMob!!.toMobileCoinMoney(),
          mobileCoin.feePicoMob!!.toMobileCoinMoney(),
          mobileCoin.receipt!!.toByteArray(),
          PaymentMetaDataUtil.fromKeysAndImages(mobileCoin.outputPublicKeys, mobileCoin.spentKeyImages)
        )
    } catch (e: SerializationException) {
      warn(envelopeTimestamp, "Ignoring synchronized outgoing payment with bad data.", e)
    }

    log("Inserted synchronized payment $uuid")
  }

  private fun handleSynchronizeKeys(keys: SyncMessage.Keys, envelopeTimestamp: Long) {
    if (SignalStore.account.isLinkedDevice) {
      log(envelopeTimestamp, "Synchronize keys.")
    } else {
      log(envelopeTimestamp, "Primary device ignores synchronize keys.")
      return
    }

    if (keys.accountEntropyPool != null) {
      SignalStore.account.setAccountEntropyPoolFromPrimaryDevice(AccountEntropyPool(keys.accountEntropyPool!!))
    }

    if (keys.mediaRootBackupKey != null) {
      SignalStore.backup.mediaRootBackupKey = MediaRootBackupKey(keys.mediaRootBackupKey!!.toByteArray())
    }
  }

  @Throws(IOException::class)
  private fun handleSynchronizeContacts(contactsMessage: SyncMessage.Contacts, envelopeTimestamp: Long) {
    if (SignalStore.account.isLinkedDevice) {
      log(envelopeTimestamp, "Synchronize contacts.")
    } else {
      log(envelopeTimestamp, "Primary device ignores synchronize contacts.")
      return
    }

    if (contactsMessage.blob == null) {
      log(envelopeTimestamp, "Contact blob is null")
      return
    }

    val attachment: SignalServiceAttachmentPointer = contactsMessage.blob!!.toSignalServiceAttachmentPointer()

    AppDependencies.jobManager.add(MultiDeviceContactSyncJob(attachment))
  }

  private fun handleSynchronizeCallEvent(callEvent: SyncMessage.CallEvent, envelopeTimestamp: Long) {
    if (callEvent.callId == null) {
      log(envelopeTimestamp, "Synchronize call event missing call id, ignoring. type: ${callEvent.type}")
      return
    }

    if (callEvent.type == SyncMessage.CallEvent.Type.GROUP_CALL || callEvent.type == SyncMessage.CallEvent.Type.AD_HOC_CALL) {
      handleSynchronizeGroupOrAdHocCallEvent(callEvent, envelopeTimestamp)
    } else {
      handleSynchronizeOneToOneCallEvent(callEvent, envelopeTimestamp)
    }
  }

  private fun handleSynchronizeCallLogEvent(callLogEvent: CallLogEvent, envelopeTimestamp: Long) {
    val timestamp = callLogEvent.timestamp
    val callId = callLogEvent.callId?.let { CallId(it) }
    val peer: RecipientId? = callLogEvent.conversationId?.let { byteString ->
      ACI.parseOrNull(byteString)?.let { RecipientIds.from(it) }
        ?: GroupId.pushOrNull(byteString.toByteArray())?.let { SignalDatabase.recipients.getByGroupId(it).orNull() }
        ?: CallLinkRoomId.fromBytes(byteString.toByteArray()).let { SignalDatabase.recipients.getByCallLinkRoomId(it).orNull() }
    }

    if (callId != null && peer != null) {
      val call = SignalDatabase.calls.getCallById(callId.longValue(), peer)

      if (call != null) {
        log(envelopeTimestamp, "Synchronizing call log event with exact call data.")
        synchronizeCallLogEventViaTimestamp(envelopeTimestamp, callLogEvent.type, call.timestamp, peer)
        return
      }
    }

    if (timestamp != null) {
      warn(envelopeTimestamp, "Synchronize call log event using timestamp instead of exact values")
      synchronizeCallLogEventViaTimestamp(envelopeTimestamp, callLogEvent.type, timestamp, peer)
    } else {
      log(envelopeTimestamp, "Failed to synchronize call log event, not enough information.")
    }
  }

  private fun synchronizeCallLogEventViaTimestamp(envelopeTimestamp: Long, eventType: CallLogEvent.Type?, timestamp: Long, peer: RecipientId?) {
    when (eventType) {
      CallLogEvent.Type.CLEAR -> {
        SignalDatabase.calls.deleteNonAdHocCallEventsOnOrBefore(timestamp)
        SignalDatabase.callLinks.deleteNonAdminCallLinksOnOrBefore(timestamp)
      }

      CallLogEvent.Type.MARKED_AS_READ -> {
        SignalDatabase.calls.markAllCallEventsRead(timestamp, envelopeTimestamp)
      }

      CallLogEvent.Type.MARKED_AS_READ_IN_CONVERSATION -> {
        if (peer == null) {
          warn(envelopeTimestamp, "Cannot synchronize conversation calls, missing peer.")
          return
        }

        SignalDatabase.calls.markAllCallEventsWithPeerBeforeTimestampRead(peer, timestamp, envelopeTimestamp)
      }

      else -> log(envelopeTimestamp, "Synchronize call log event has an invalid type $eventType, ignoring.")
    }
  }

  private fun handleSynchronizeCallLink(callLinkUpdate: CallLinkUpdate, envelopeTimestamp: Long) {
    if (callLinkUpdate.rootKey == null) {
      log(envelopeTimestamp, "Synchronize call link missing root key, ignoring.")
      return
    }

    val callLinkRootKey = try {
      CallLinkRootKey(callLinkUpdate.rootKey!!.toByteArray())
    } catch (e: CallException) {
      log(envelopeTimestamp, "Synchronize call link has invalid root key, ignoring.")
      return
    }

    val roomId = CallLinkRoomId.fromCallLinkRootKey(callLinkRootKey)

    if (SignalDatabase.callLinks.callLinkExists(roomId)) {
      log(envelopeTimestamp, "Synchronize call link for a link we already know about. Updating credentials.")
      SignalDatabase.callLinks.updateCallLinkCredentials(
        roomId,
        CallLinkCredentials(
          callLinkUpdate.rootKey!!.toByteArray(),
          callLinkUpdate.adminPasskey?.toByteArray()
        )
      )
    } else {
      log(envelopeTimestamp, "Synchronize call link for a link we do not know about. Inserting.")
      SignalDatabase.callLinks.insertCallLink(
        CallLinkTable.CallLink(
          recipientId = RecipientId.UNKNOWN,
          roomId = roomId,
          credentials = CallLinkCredentials(
            linkKeyBytes = callLinkRootKey.keyBytes,
            adminPassBytes = callLinkUpdate.adminPasskey?.toByteArray()
          ),
          state = SignalCallLinkState(),
          deletionTimestamp = 0L
        )
      )

      AppDependencies.jobManager.add(StorageSyncJob.forRemoteChange())
    }

    AppDependencies.jobManager.add(RefreshCallLinkDetailsJob(callLinkUpdate))
  }

  private fun handleSynchronizeOneToOneCallEvent(callEvent: SyncMessage.CallEvent, envelopeTimestamp: Long) {
    val callId: Long = callEvent.callId!!
    val timestamp: Long = callEvent.timestamp ?: 0L
    val type: CallTable.Type? = CallTable.Type.from(callEvent.type)
    val direction: CallTable.Direction? = CallTable.Direction.from(callEvent.direction)
    val event: CallTable.Event? = CallTable.Event.from(callEvent.event)

    if (timestamp == 0L || type == null || direction == null || event == null || callEvent.conversationId == null) {
      warn(envelopeTimestamp, "Call event sync message is not valid, ignoring. timestamp: " + timestamp + " type: " + type + " direction: " + direction + " event: " + event + " hasPeer: " + (callEvent.conversationId != null))
      return
    }

    val aci = ACI.parseOrThrow(callEvent.conversationId!!)
    val recipientId = RecipientIds.from(aci)

    log(envelopeTimestamp, "Synchronize call event call: $callId")

    val call = SignalDatabase.calls.getCallById(callId, recipientId)
    if (call != null) {
      val typeMismatch = call.type != type
      val directionMismatch = call.direction != direction
      val peerMismatch = call.peer != recipientId

      if (typeMismatch || directionMismatch || peerMismatch) {
        warn(envelopeTimestamp, "Call event sync message is not valid for existing call record, ignoring. type: $type direction: $direction event: $event peerMismatch: $peerMismatch")
      } else if (event == CallTable.Event.DELETE) {
        SignalDatabase.calls.markCallDeletedFromSyncEvent(call)
      } else {
        SignalDatabase.calls.updateOneToOneCall(callId, event)
      }
    } else if (event == CallTable.Event.DELETE) {
      SignalDatabase.calls.insertDeletedCallFromSyncEvent(callId, recipientId, type, direction, timestamp)
    } else {
      SignalDatabase.calls.insertOneToOneCall(callId, timestamp, recipientId, type, direction, event, fromSync = true)
    }
  }

  @Throws(BadGroupIdException::class)
  private fun handleSynchronizeGroupOrAdHocCallEvent(callEvent: SyncMessage.CallEvent, envelopeTimestamp: Long) {
    val callId: Long = callEvent.callId!!
    val timestamp: Long = callEvent.timestamp ?: 0L
    val type: CallTable.Type? = CallTable.Type.from(callEvent.type)
    val direction: CallTable.Direction? = CallTable.Direction.from(callEvent.direction)
    val event: CallTable.Event? = CallTable.Event.from(callEvent.event)
    val hasConversationId: Boolean = callEvent.conversationId != null

    if (hasConversationId && type == CallTable.Type.AD_HOC_CALL && callEvent.event == SyncMessage.CallEvent.Event.OBSERVED && direction != null) {
      log(envelopeTimestamp, "Handling OBSERVED ad-hoc calling event")
      if (direction == CallTable.Direction.OUTGOING) {
        warn("Received an OBSERVED sync message for an outgoing event. Dropping.")
        return
      }

      val recipient = resolveCallLinkRecipient(callEvent)
      SignalDatabase.calls.insertOrUpdateAdHocCallFromRemoteObserveEvent(
        callRecipient = recipient,
        timestamp = callEvent.timestamp!!,
        callId = callId
      )

      return
    }

    if (timestamp == 0L || type == null || direction == null || event == null || !hasConversationId) {
      warn(envelopeTimestamp, "Group/Ad-hoc call event sync message is not valid, ignoring. timestamp: $timestamp type: $type direction: $direction event: $event hasPeer: $hasConversationId")
      return
    }

    val recipient: Recipient? = when (type) {
      CallTable.Type.AD_HOC_CALL -> {
        resolveCallLinkRecipient(callEvent)
      }
      CallTable.Type.GROUP_CALL -> {
        val groupId: GroupId = GroupId.push(callEvent.conversationId!!.toByteArray())
        Recipient.externalGroupExact(groupId)
      }
      else -> {
        warn(envelopeTimestamp, "Unexpected type $type. Ignoring.")
        null
      }
    }

    if (recipient == null) {
      warn(envelopeTimestamp, "Could not process conversation id.")
      return
    }

    val call = SignalDatabase.calls.getCallById(callId, recipient.id)

    if (call != null) {
      if (call.type !== type) {
        warn(envelopeTimestamp, "Group/Ad-hoc call event type mismatch, ignoring. timestamp: $timestamp type: $type direction: $direction event: $event hasPeer: $hasConversationId")
        return
      }
      when (event) {
        CallTable.Event.DELETE -> SignalDatabase.calls.markCallDeletedFromSyncEvent(call)
        CallTable.Event.ACCEPTED -> {
          if (call.timestamp > timestamp) {
            SignalDatabase.calls.setTimestamp(call.callId, recipient.id, timestamp)
          }
          if (direction == CallTable.Direction.INCOMING) {
            SignalDatabase.calls.acceptIncomingGroupCall(call)
          } else {
            SignalDatabase.calls.acceptOutgoingGroupCall(call)
          }
        }
        CallTable.Event.NOT_ACCEPTED -> {
          if (call.timestamp > timestamp) {
            SignalDatabase.calls.setTimestamp(call.callId, recipient.id, timestamp)
          }
          if (callEvent.direction == SyncMessage.CallEvent.Direction.INCOMING) {
            SignalDatabase.calls.declineIncomingGroupCall(call)
          } else {
            warn(envelopeTimestamp, "Invalid direction OUTGOING for event NOT_ACCEPTED")
          }
        }
        else -> warn("Unsupported event type $event. Ignoring. timestamp: $timestamp type: $type direction: $direction event: $event hasPeer: $hasConversationId")
      }
    } else {
      when (event) {
        CallTable.Event.DELETE -> SignalDatabase.calls.insertDeletedCallFromSyncEvent(callEvent.callId!!, recipient.id, type, direction, timestamp)
        CallTable.Event.ACCEPTED -> SignalDatabase.calls.insertAcceptedGroupCall(callEvent.callId!!, recipient.id, direction, timestamp)
        CallTable.Event.NOT_ACCEPTED -> {
          if (callEvent.direction == SyncMessage.CallEvent.Direction.INCOMING) {
            SignalDatabase.calls.insertDeclinedGroupCall(callEvent.callId!!, recipient.id, timestamp)
          } else {
            warn(envelopeTimestamp, "Invalid direction OUTGOING for event NOT_ACCEPTED for non-existing call")
          }
        }
        else -> warn("Unsupported event type $event. Ignoring. timestamp: $timestamp type: $type direction: $direction event: $event hasPeer: $hasConversationId call: null")
      }
    }
  }

  private fun resolveCallLinkRecipient(callEvent: SyncMessage.CallEvent): Recipient {
    val callLinkRoomId = CallLinkRoomId.fromBytes(callEvent.conversationId!!.toByteArray())
    val callLink = SignalDatabase.callLinks.getOrCreateCallLinkByRoomId(callLinkRoomId)
    return Recipient.resolved(callLink.recipientId)
  }

  private fun handleSynchronizeDeleteForMe(context: Context, deleteForMe: SyncMessage.DeleteForMe, envelopeTimestamp: Long, earlyMessageCacheEntry: EarlyMessageCacheEntry?, batchCache: BatchCache) {
    log(envelopeTimestamp, "Synchronize delete message messageDeletes=${deleteForMe.messageDeletes.size} conversationDeletes=${deleteForMe.conversationDeletes.size} localOnlyConversationDeletes=${deleteForMe.localOnlyConversationDeletes.size}")

    if (deleteForMe.messageDeletes.isNotEmpty()) {
      handleSynchronizeMessageDeletes(deleteForMe.messageDeletes, envelopeTimestamp, earlyMessageCacheEntry, batchCache)
    }

    if (deleteForMe.conversationDeletes.isNotEmpty()) {
      handleSynchronizeConversationDeletes(deleteForMe.conversationDeletes, envelopeTimestamp)
    }

    if (deleteForMe.localOnlyConversationDeletes.isNotEmpty()) {
      handleSynchronizeLocalOnlyConversationDeletes(deleteForMe.localOnlyConversationDeletes, envelopeTimestamp)
    }

    if (deleteForMe.attachmentDeletes.isNotEmpty()) {
      handleSynchronizeAttachmentDeletes(deleteForMe.attachmentDeletes, envelopeTimestamp, earlyMessageCacheEntry, batchCache)
    }

    AppDependencies.messageNotifier.updateNotification(context)
  }

  private fun handleSynchronizeMessageDeletes(messageDeletes: List<SyncMessage.DeleteForMe.MessageDeletes>, envelopeTimestamp: Long, earlyMessageCacheEntry: EarlyMessageCacheEntry?, batchCache: BatchCache) {
    val messagesToDelete: List<MessageTable.SyncMessageId> = messageDeletes
      .asSequence()
      .map { it.messages }
      .flatten()
      .mapNotNull { it.toSyncMessageId(envelopeTimestamp) }
      .toList()

    val unhandled: List<MessageTable.SyncMessageId> = SignalDatabase.messages.deleteMessages(messagesToDelete)

    for (syncMessage in unhandled) {
      warn(envelopeTimestamp, "[handleSynchronizeDeleteForMe] Could not find matching message! timestamp: ${syncMessage.timetamp}  author: ${syncMessage.recipientId}")
      if (earlyMessageCacheEntry != null) {
        AppDependencies.earlyMessageCache.store(syncMessage.recipientId, syncMessage.timetamp, earlyMessageCacheEntry)
      }
    }

    if (unhandled.isNotEmpty() && earlyMessageCacheEntry != null) {
      batchCache.requiresEarlyMessageProcessing()
    }
  }

  private fun handleSynchronizeConversationDeletes(conversationDeletes: List<SyncMessage.DeleteForMe.ConversationDelete>, envelopeTimestamp: Long) {
    for (delete in conversationDeletes) {
      val threadRecipientId: RecipientId? = delete.conversation?.toRecipientId()

      if (threadRecipientId == null) {
        warn(envelopeTimestamp, "[handleSynchronizeDeleteForMe] Could not find matching conversation recipient")
        continue
      }

      val threadId = SignalDatabase.threads.getThreadIdFor(threadRecipientId)
      if (threadId == null) {
        log(envelopeTimestamp, "[handleSynchronizeDeleteForMe] No thread for matching conversation for recipient: $threadRecipientId")
        continue
      }

      var latestReceivedAt = SignalDatabase.messages.getLatestReceivedAt(threadId, delete.mostRecentMessages.mapNotNull { it.toSyncMessageId(envelopeTimestamp) })

      if (latestReceivedAt == null && delete.mostRecentNonExpiringMessages.isNotEmpty()) {
        log(envelopeTimestamp, "[handleSynchronizeDeleteForMe] Using backup non-expiring messages")
        latestReceivedAt = SignalDatabase.messages.getLatestReceivedAt(threadId, delete.mostRecentNonExpiringMessages.mapNotNull { it.toSyncMessageId(envelopeTimestamp) })
      }

      if (latestReceivedAt != null) {
        SignalDatabase.threads.trimThread(threadId = threadId, syncThreadTrimDeletes = false, trimBeforeDate = latestReceivedAt, inclusive = true)

        if (delete.isFullDelete == true) {
          val deleted = SignalDatabase.threads.deleteConversationIfContainsOnlyLocal(threadId)

          if (deleted) {
            log(envelopeTimestamp, "[handleSynchronizeDeleteForMe] Deleted thread with only local remaining")
          }
        }
      } else {
        warn(envelopeTimestamp, "[handleSynchronizeDeleteForMe] Unable to find most recent received at timestamp for recipient: $threadRecipientId thread: $threadId")
      }
    }
  }

  private fun handleSynchronizeLocalOnlyConversationDeletes(conversationDeletes: List<SyncMessage.DeleteForMe.LocalOnlyConversationDelete>, envelopeTimestamp: Long) {
    for (delete in conversationDeletes) {
      val threadRecipientId: RecipientId? = delete.conversation?.toRecipientId()

      if (threadRecipientId == null) {
        warn(envelopeTimestamp, "[handleSynchronizeDeleteForMe] Could not find matching conversation recipient")
        continue
      }

      val threadId = SignalDatabase.threads.getThreadIdFor(threadRecipientId)
      if (threadId == null) {
        log(envelopeTimestamp, "[handleSynchronizeDeleteForMe] No thread for matching conversation for recipient: $threadRecipientId")
        continue
      }

      val deleted = SignalDatabase.threads.deleteConversationIfContainsOnlyLocal(threadId)
      if (!deleted) {
        log(envelopeTimestamp, "[handleSynchronizeDeleteForMe] Thread is not local only or already empty recipient: $threadRecipientId thread: $threadId")
      }
    }
  }

  private fun handleSynchronizeAttachmentDeletes(attachmentDeletes: List<SyncMessage.DeleteForMe.AttachmentDelete>, envelopeTimestamp: Long, earlyMessageCacheEntry: EarlyMessageCacheEntry?, batchCache: BatchCache) {
    val toDelete: List<AttachmentTable.SyncAttachmentId> = attachmentDeletes
      .mapNotNull { delete ->
        delete.toSyncAttachmentId(delete.targetMessage?.toSyncMessageId(envelopeTimestamp), envelopeTimestamp)
      }

    val unhandled: List<MessageTable.SyncMessageId> = SignalDatabase.attachments.deleteAttachments(toDelete)

    for (syncMessage in unhandled) {
      warn(envelopeTimestamp, "[handleSynchronizeDeleteForMe] Could not find matching message for attachment delete! timestamp: ${syncMessage.timetamp}  author: ${syncMessage.recipientId}")
      if (earlyMessageCacheEntry != null) {
        AppDependencies.earlyMessageCache.store(syncMessage.recipientId, syncMessage.timetamp, earlyMessageCacheEntry)
      }
    }

    if (unhandled.isNotEmpty() && earlyMessageCacheEntry != null) {
      batchCache.requiresEarlyMessageProcessing()
    }
  }

  private fun handleSynchronizeAttachmentBackfillRequest(request: SyncMessage.AttachmentBackfillRequest, timestamp: Long) {
    if (SignalStore.account.isLinkedDevice) {
      log(timestamp, "[AttachmentBackfillRequest] Linked device ignores attachment backfill request.")
      return
    }

    if (request.targetMessage == null || request.targetConversation == null) {
      warn(timestamp, "[AttachmentBackfillRequest] Target message or target conversation was unset! Can't formulate a response, ignoring.")
      return
    }

    val syncMessageId = request.targetMessage!!.toSyncMessageId(timestamp)
    if (syncMessageId == null) {
      warn(timestamp, "[AttachmentBackfillRequest] Invalid targetMessageId! Can't formulate a response, ignoring.")
      MultiDeviceAttachmentBackfillMissingJob.enqueue(request.targetMessage!!, request.targetConversation!!)
      return
    }

    val conversationRecipientId: RecipientId? = request.targetConversation!!.toRecipientId()
    if (conversationRecipientId == null) {
      warn(timestamp, "[AttachmentBackfillRequest] Failed to find the target conversation! Enqueuing a 'missing' response.")
      MultiDeviceAttachmentBackfillMissingJob.enqueue(request.targetMessage!!, request.targetConversation!!)
      return
    }

    val threadId = SignalDatabase.threads.getThreadIdFor(conversationRecipientId)
    if (threadId == null) {
      warn(timestamp, "[AttachmentBackfillRequest] No thread exists for the conversation! Enqueuing a 'missing' response.")
      MultiDeviceAttachmentBackfillMissingJob.enqueue(request.targetMessage!!, request.targetConversation!!)
      return
    }

    val messageId: Long? = SignalDatabase.messages.getMessageIdOrNull(syncMessageId, threadId)
    if (messageId == null) {
      warn(timestamp, "[AttachmentBackfillRequest] Unable to find message! Enqueuing a 'missing' response.")
      MultiDeviceAttachmentBackfillMissingJob.enqueue(request.targetMessage!!, request.targetConversation!!)
      return
    }

    val attachments: List<DatabaseAttachment> = AttachmentBackfill.backfillAttachmentsForMessage(messageId)
    if (attachments.isEmpty()) {
      warn(timestamp, "[AttachmentBackfillRequest] There were no attachments found for the message! Enqueuing a 'missing' response.")
      MultiDeviceAttachmentBackfillMissingJob.enqueue(request.targetMessage!!, request.targetConversation!!)
      return
    }

    val now = System.currentTimeMillis()
    val needsUpload = attachments.filter { it.hasData && now - it.uploadTimestamp > 3.days.inWholeMilliseconds }
    log(timestamp, "[AttachmentBackfillRequest] ${needsUpload.size}/${attachments.size} attachments need to be re-uploaded.")

    for (attachment in needsUpload) {
      AppDependencies.jobManager
        .startChain(AttachmentUploadJob(attachment.attachmentId))
        .then(MultiDeviceAttachmentBackfillUpdateJob(request.targetMessage!!, request.targetConversation!!, messageId))
        .enqueue()
    }

    // Enqueueing an update immediately to tell the requesting device that the primary is online.
    MultiDeviceAttachmentBackfillUpdateJob.enqueue(request.targetMessage!!, request.targetConversation!!, messageId)
  }

  private fun handleSynchronizeAttachmentBackfillResponse(response: AttachmentBackfillResponse, timestamp: Long) {
    if (SignalStore.account.isPrimaryDevice) {
      log(timestamp, "[AttachmentBackfillResponse] Primary device ignores attachment backfill response.")
      return
    }

    if (response.targetMessage == null || response.targetConversation == null) {
      warn(timestamp, "[AttachmentBackfillResponse] Missing targetMessage or targetConversation; dropping.")
      return
    }

    val syncMessageId = response.targetMessage!!.toSyncMessageId(timestamp)
    if (syncMessageId == null) {
      warn(timestamp, "[AttachmentBackfillResponse] Invalid targetMessage; dropping.")
      return
    }

    val conversationRecipientId = response.targetConversation!!.toRecipientId()
    if (conversationRecipientId == null) {
      warn(timestamp, "[AttachmentBackfillResponse] Unable to resolve targetConversation; dropping.")
      return
    }

    val threadId = SignalDatabase.threads.getThreadIdFor(conversationRecipientId)
    if (threadId == null) {
      warn(timestamp, "[AttachmentBackfillResponse] No thread for conversation; dropping.")
      return
    }

    val messageId = SignalDatabase.messages.getMessageIdOrNull(syncMessageId, threadId)
    if (messageId == null) {
      warn(timestamp, "[AttachmentBackfillResponse] Unable to find local message; dropping.")
      return
    }

    if (response.error == AttachmentBackfillResponse.Error.MESSAGE_NOT_FOUND) {
      log(timestamp, "[AttachmentBackfillResponse] Primary could not find message $messageId; marking attachments failed")
      val attachments = AttachmentBackfill.backfillAttachmentsForMessage(messageId)
        .filterNot { it.transferState == AttachmentTable.TRANSFER_PROGRESS_DONE }
      for (attachment in attachments) {
        SignalDatabase.attachments.setTransferProgressFailed(attachment.attachmentId, messageId)
      }
      AttachmentBackfill.onResponseMessageNotFound(messageId, threadId)
      return
    }

    val attachmentList = response.attachments
    if (attachmentList == null) {
      warn(timestamp, "[AttachmentBackfillResponse] Response has neither error nor attachments; dropping.")
      return
    }

    val contract = AttachmentBackfill.backfillContractForMessage(messageId)
    val localBody = contract.bodyAttachments
    val localLongText = contract.longTextAttachment

    var anyPending = false
    var pointersApplied = 0

    for ((index, remote) in attachmentList.attachments.withIndex()) {
      val local = localBody.getOrNull(index)
      if (local == null) {
        warn(timestamp, "[AttachmentBackfillResponse] Remote attachment $index has no local row; skipping.")
        continue
      }
      when (applyAttachmentData(local, remote, messageId)) {
        // UPDATED/PENDING keep awaiting; the re-download terminates them later.
        BackfillApplyResult.PENDING -> anyPending = true
        BackfillApplyResult.UPDATED -> pointersApplied++
        // Won't re-download, so stop awaiting now.
        BackfillApplyResult.SKIPPED,
        BackfillApplyResult.TERMINAL -> AttachmentBackfill.onAttachmentTerminal(local.attachmentId, messageId)
      }
    }

    if (localLongText != null) {
      if (attachmentList.longText != null) {
        when (applyAttachmentData(localLongText, attachmentList.longText!!, messageId)) {
          BackfillApplyResult.PENDING -> anyPending = true
          BackfillApplyResult.UPDATED -> pointersApplied++
          BackfillApplyResult.SKIPPED,
          BackfillApplyResult.TERMINAL -> AttachmentBackfill.onAttachmentTerminal(localLongText.attachmentId, messageId)
        }
      } else {
        AttachmentBackfill.onAttachmentTerminal(localLongText.attachmentId, messageId)
      }
    }

    log(timestamp, "[AttachmentBackfillResponse] Processed response for messageId=$messageId pointersApplied=$pointersApplied anyPending=$anyPending")

    AttachmentBackfill.onResponseProcessed(messageId, anyPending)
  }

  private fun handleSynchronizePniChangeNumber(envelope: Envelope, metadata: EnvelopeMetadata, pniChangeNumber: SyncMessage.PniChangeNumber) {
    val timestamp = envelope.clientTimestamp!!

    if (SignalStore.account.isPrimaryDevice) {
      warn(timestamp, "Received a PniChangeNumber sync message on the primary device. Bailing.")
      return
    }

    if (metadata.sourceDeviceId != SignalServiceAddress.DEFAULT_DEVICE_ID) {
      warn(timestamp, "Received a PniChangeNumber sync message from a non-primary device (${metadata.sourceDeviceId}). Bailing.")
      return
    }

    if (SignalStore.account.aci == null) {
      warn(timestamp, "Received a PniChangeNumber sync message but no local ACI is set. Bailing.")
      return
    }

    val envelopeServerTimestamp = envelope.serverTimestamp ?: 0L
    val lastAppliedServerTimestamp = SignalStore.misc.lastAppliedPniChangeServerTimestamp
    if (envelopeServerTimestamp <= lastAppliedServerTimestamp) {
      warn(timestamp, "PniChangeNumber sync serverTimestamp ($envelopeServerTimestamp) is not newer than the last applied ($lastAppliedServerTimestamp). Treating as a replay and bailing.")
      return
    }

    // updatedPniBinary is a raw 16-byte UUID per the proto contract instead of a 17-byte service-id array.
    val pni = if (envelope.updatedPniBinary != null) {
      val updatedPniUuid = UuidUtil.parseOrNull(envelope.updatedPniBinary!!.toByteArray())
      if (updatedPniUuid == null) {
        warn(timestamp, "Could not parse updatedPniBinary as a UUID. Bailing.")
        return
      }
      Pni(updatedPniUuid)
    } else if (envelope.updatedPni != null) {
      Pni.parseFromString(envelope.updatedPni)
    } else {
      warn(timestamp, "Neither updatedPni or updatedPniBinary were present on the envelope. Bailing.")
      return
    }

    val identityKeyPairBytes = pniChangeNumber.identityKeyPair
    val signedPreKeyBytes = pniChangeNumber.signedPreKey
    val registrationId = pniChangeNumber.registrationId
    val newE164 = pniChangeNumber.newE164

    if (identityKeyPairBytes == null || signedPreKeyBytes == null || registrationId == null || registrationId <= 0 || newE164.isNullOrEmpty() || !SignalE164Util.isPotentialE164(newE164)) {
      warn(timestamp, "PniChangeNumber sync message is missing or has an invalid required field. Bailing.")
      return
    }

    val pniIdentityKeyPair: IdentityKeyPair
    val pniSignedPreKey: SignedPreKeyRecord
    val pniLastResortKyberPreKey: KyberPreKeyRecord?
    try {
      pniIdentityKeyPair = IdentityKeyPair(identityKeyPairBytes.toByteArray())
      pniSignedPreKey = SignedPreKeyRecord(signedPreKeyBytes.toByteArray())
      pniLastResortKyberPreKey = pniChangeNumber.lastResortKyberPreKey?.let { KyberPreKeyRecord(it.toByteArray()) }
    } catch (e: Exception) {
      warn(timestamp, "Failed to deserialize PniChangeNumber sync message. Bailing.", e)
      return
    }

    log(timestamp, "Applying PniChangeNumber sync message.")

    ChangeNumberRepository().applyLocalNumberChange(
      e164 = newE164,
      pni = PNI(pni),
      pniIdentityKeyPair = pniIdentityKeyPair,
      pniSignedPreKey = pniSignedPreKey,
      pniLastResortKyberPreKey = pniLastResortKyberPreKey,
      pniRegistrationId = registrationId
    )

    // The primary already submitted these per-device prekeys to the server as part of the
    // change-number request, so they are registered server-side from this device's perspective.
    val pniMetadataStore = SignalStore.account.pniPreKeys
    pniMetadataStore.isSignedPreKeyRegistered = true
    if (pniLastResortKyberPreKey != null) {
      pniMetadataStore.lastResortKyberPreKeyId = pniLastResortKyberPreKey.id
    }

    // Rotate the primary-generated keys as soon as possible so we don't rely on them long-term.
    SignalStore.misc.forcePniSignedPreKeyRotation = true
    AppDependencies.jobManager.add(PreKeysSyncJob.create(forceRotationRequested = true))

    SignalDatabase.runPostSuccessfulTransaction {
      SignalStore.misc.lastAppliedPniChangeServerTimestamp = envelopeServerTimestamp
    }
  }

  private fun applyAttachmentData(
    local: DatabaseAttachment,
    remote: AttachmentBackfillResponse.AttachmentData,
    messageId: Long
  ): BackfillApplyResult {
    if (local.transferState == AttachmentTable.TRANSFER_PROGRESS_DONE) {
      return BackfillApplyResult.SKIPPED
    }

    if (remote.status == AttachmentBackfillResponse.AttachmentData.Status.PENDING) {
      return BackfillApplyResult.PENDING
    }

    if (remote.status == AttachmentBackfillResponse.AttachmentData.Status.TERMINAL_ERROR) {
      SignalDatabase.attachments.setTransferProgressPermanentFailure(local.attachmentId, messageId)
      return BackfillApplyResult.TERMINAL
    }

    val attachment = remote.attachment?.toPointer() ?: return BackfillApplyResult.SKIPPED

    val updated = SignalDatabase.attachments.updatePointerFromBackfill(local.attachmentId, attachment)
    if (!updated) {
      SignalDatabase.attachments.setTransferProgressPermanentFailure(local.attachmentId, messageId)
      return BackfillApplyResult.TERMINAL
    }

    SignalDatabase.runPostSuccessfulTransaction {
      AppDependencies.jobManager.add(
        AttachmentDownloadJob(
          messageId = messageId,
          attachmentId = local.attachmentId,
          forceDownload = true,
          requestSource = AttachmentDownloadJob.RequestSource.BACKFILL
        )
      )
    }

    return BackfillApplyResult.UPDATED
  }

  private fun handleSynchronizedPollCreate(
    envelope: Envelope,
    message: DataMessage,
    sent: Sent,
    senderRecipient: Recipient
  ): Long {
    log(envelope.clientTimestamp!!, "Synchronize sent poll creation message.")

    val recipient = getSyncMessageDestination(sent)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(recipient)

    val expiresInMillis = message.expireTimerDuration.inWholeMilliseconds
    if (recipient.expiresInSeconds != message.expireTimerDuration.inWholeSeconds.toInt() || ((message.expireTimerVersion ?: -1) > recipient.expireTimerVersion)) {
      handleSynchronizeSentExpirationUpdate(sent, sideEffect = true)
    }

    val poll: DataMessage.PollCreate = message.pollCreate!!
    val outgoingMessage = OutgoingMessage.pollMessage(
      threadRecipient = recipient,
      sentTimeMillis = sent.timestamp!!,
      expiresIn = recipient.expiresInSeconds.seconds.inWholeMilliseconds,
      poll = Poll(
        question = poll.question!!,
        allowMultipleVotes = poll.allowMultiple!!,
        pollOptions = poll.options,
        authorId = senderRecipient.id.toLong()
      ),
      question = poll.question!!
    )

    val receiptStatus = if (recipient.isGroup) GroupReceiptTable.STATUS_UNKNOWN else GroupReceiptTable.STATUS_UNDELIVERED
    val messageId = SignalDatabase.messages.insertMessageOutbox(outgoingMessage, threadId, false, receiptStatus, null).messageId

    if (recipient.isGroup) {
      updateGroupReceiptStatus(sent, messageId, recipient.requireGroupId())
    }

    log(envelope.clientTimestamp!!, "Inserted sync poll create message as messageId $messageId")

    SignalDatabase.messages.markAsSent(messageId)

    if (expiresInMillis > 0) {
      SignalDatabase.messages.markExpireStarted(messageId, sent.expirationStartTimestamp ?: sent.timestamp!!)
      AppDependencies.expiringMessageManager.scheduleDeletion(messageId, recipient.isGroup, sent.expirationStartTimestamp ?: sent.timestamp!!, expiresInMillis)
    }

    return threadId
  }

  private fun handleSynchronizedPollEnd(
    envelope: Envelope,
    message: DataMessage,
    sent: Sent,
    senderRecipient: Recipient,
    earlyMessageCacheEntry: EarlyMessageCacheEntry?,
    batchCache: BatchCache
  ): Long {
    log(envelope.clientTimestamp!!, "Synchronize sent poll terminate message")

    val recipient = getSyncMessageDestination(sent)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(recipient)

    val expiresInMillis = message.expireTimerDuration.inWholeMilliseconds
    if (recipient.expiresInSeconds != message.expireTimerDuration.inWholeSeconds.toInt() || ((message.expireTimerVersion ?: -1) > recipient.expireTimerVersion)) {
      handleSynchronizeSentExpirationUpdate(sent, sideEffect = true)
    }

    val pollTerminate = message.pollTerminate!!
    val targetMessage = SignalDatabase.messages.getMessageFor(pollTerminate.targetSentTimestamp!!, Recipient.self().id)
    if (targetMessage == null) {
      warn(envelope.clientTimestamp!!, "Unable to find target message for poll termination. Putting in early message cache.")
      if (earlyMessageCacheEntry != null) {
        AppDependencies.earlyMessageCache.store(senderRecipient.id, pollTerminate.targetSentTimestamp!!, earlyMessageCacheEntry)
        batchCache.requiresEarlyMessageProcessing()
      }
      return -1
    }

    val targetThreadId = SignalDatabase.threads.getRecipientIdForThreadId(targetMessage.threadId)
    if (threadId != targetMessage.threadId) {
      warn(envelope.clientTimestamp!!, "Target thread does not match. $threadId $targetThreadId")
      return -1
    }

    val poll = SignalDatabase.polls.getPoll(targetMessage.id)
    if (poll == null) {
      warn(envelope.clientTimestamp!!, "Unable to find poll for poll termination. Dropping.")
      return -1
    }

    val outgoingMessage = OutgoingMessage.pollTerminateMessage(
      threadRecipient = recipient,
      sentTimeMillis = sent.timestamp!!,
      expiresIn = recipient.expiresInSeconds.seconds.inWholeMilliseconds,
      messageExtras = MessageExtras(
        pollTerminate = PollTerminate(
          question = poll.question,
          messageId = poll.messageId,
          targetTimestamp = pollTerminate.targetSentTimestamp!!
        )
      )
    )

    val receiptStatus = if (recipient.isGroup) GroupReceiptTable.STATUS_UNKNOWN else GroupReceiptTable.STATUS_UNDELIVERED
    val messageId = SignalDatabase.messages.insertMessageOutbox(outgoingMessage, threadId, false, receiptStatus, null).messageId
    SignalDatabase.messages.markAsSent(messageId)

    log(envelope.clientTimestamp!!, "Inserted sync poll end message as messageId $messageId")

    if (expiresInMillis > 0) {
      SignalDatabase.messages.markExpireStarted(messageId, sent.expirationStartTimestamp ?: sent.timestamp!!)
      AppDependencies.expiringMessageManager.scheduleDeletion(messageId, recipient.isGroup, sent.expirationStartTimestamp ?: sent.timestamp!!, expiresInMillis)
    }

    return threadId
  }

  private fun handleSynchronizedPinMessage(
    envelope: Envelope,
    message: DataMessage,
    sent: Sent,
    senderRecipient: Recipient,
    earlyMessageCacheEntry: EarlyMessageCacheEntry?,
    batchCache: BatchCache
  ): Long {
    log(envelope.clientTimestamp!!, "Synchronize pinned message")

    val recipient = getSyncMessageDestination(sent)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(recipient)

    val expiresInMillis = message.expireTimerDuration.inWholeMilliseconds
    if (recipient.expiresInSeconds != message.expireTimerDuration.inWholeSeconds.toInt() || ((message.expireTimerVersion ?: -1) > recipient.expireTimerVersion)) {
      handleSynchronizeSentExpirationUpdate(sent, sideEffect = true)
    }

    val pinMessage = message.pinMessage!!
    val targetAuthorServiceId: ServiceId = ACI.parseOrThrow(pinMessage.targetAuthorAciBinary!!)
    if (targetAuthorServiceId.isUnknown) {
      warn(envelope.clientTimestamp!!, "Unknown author")
      return -1
    }

    val targetAuthor = Recipient.externalPush(targetAuthorServiceId)
    val targetMessage = SignalDatabase.messages.getMessageFor(pinMessage.targetSentTimestamp!!, targetAuthor.id)
    if (targetMessage == null) {
      warn(envelope.clientTimestamp!!, "Unable to find target message for sync message. Putting in early message cache.")
      if (earlyMessageCacheEntry != null) {
        AppDependencies.earlyMessageCache.store(senderRecipient.id, pinMessage.targetSentTimestamp!!, earlyMessageCacheEntry)
        batchCache.requiresEarlyMessageProcessing()
      }
      return -1
    }

    if (targetMessage.hasGiftBadge()) {
      warn(envelope.clientTimestamp!!, "Cannot pin gift badge")
      return -1
    }

    if (targetMessage.isRemoteDelete) {
      warn(envelope.clientTimestamp!!, "Cannot pin deleted message")
      return -1
    }

    val targetMessageId = (targetMessage as? MmsMessageRecord)?.latestRevisionId?.id ?: targetMessage.id
    val duration = if (pinMessage.pinDurationForever == true) MessageTable.PIN_FOREVER else pinMessage.pinDurationSeconds!!.toLong()
    val outgoingMessage = OutgoingMessage.pinMessage(
      threadRecipient = recipient,
      sentTimeMillis = sent.timestamp!!,
      expiresIn = recipient.expiresInSeconds.seconds.inWholeMilliseconds,
      messageExtras = MessageExtras(pinnedMessage = PinnedMessage(pinnedMessageId = targetMessageId, targetAuthorAci = pinMessage.targetAuthorAciBinary!!, targetTimestamp = pinMessage.targetSentTimestamp!!, pinDurationInSeconds = duration))
    )

    val messageId = SignalDatabase.messages.insertMessageOutbox(outgoingMessage, threadId, false, GroupReceiptTable.STATUS_UNKNOWN, null).messageId
    SignalDatabase.messages.markAsSent(messageId)

    log(envelope.clientTimestamp!!, "Inserted sync pin message as messageId $messageId")

    if (expiresInMillis > 0) {
      SignalDatabase.messages.markExpireStarted(messageId, sent.expirationStartTimestamp ?: sent.timestamp!!)
      AppDependencies.expiringMessageManager.scheduleDeletion(messageId, recipient.isGroup, sent.expirationStartTimestamp ?: sent.timestamp!!, expiresInMillis)
    }

    return threadId
  }

  private fun handleSynchronizeUsernameChange(timestamp: Long) {
    log(timestamp, "[handleSynchronizeUsernameChange] Synchronize username change. Resetting KT.")

    KeyTransparencyApi.reset(aci = SignalStore.account.requireAci().libSignalAci, field = KeyTransparency.AccountDataField.USERNAME_HASH, keyTransparencyStore = KeyTransparencyStore)
  }

  private fun handleSynchronizeDeleteContact(context: Context, deleteContact: DeleteContact, timestamp: Long) {
    if (!RemoteConfig.contactDelete) {
      warn(timestamp, "[handleSynchronizeDeleteContact] Contact delete is not enabled. Ignoring.")
      return
    }

    val serviceId = ServiceId.parseOrNull(deleteContact.serviceId)
    if (serviceId == null) {
      warn(timestamp, "[handleSynchronizeDeleteContact] Missing or invalid service ID. Ignoring.")
      return
    }

    val recipientId = SignalDatabase.recipients.getByServiceId(serviceId).getOrNull()
    if (recipientId == null) {
      log(timestamp, "[handleSynchronizeDeleteContact] No recipient for $serviceId. Nothing to delete.")
      return
    }

    log(timestamp, "[handleSynchronizeDeleteContact] Deleting $recipientId")

    val result = ContactsManagementRepository(context).beginContactDeleteFromSyncMessage(recipientId)
    if (result is DeleteResult.NotEligible) {
      warn(timestamp, "[handleSynchronizeDeleteContact] Could not delete $recipientId: ${result.reason.javaClass.simpleName}")
    }
  }

  private fun ConversationIdentifier.toRecipientId(): RecipientId? {
    val threadServiceId = ServiceId.parseOrNull(this.threadServiceId, this.threadServiceIdBinary)
    return when {
      threadGroupId != null -> {
        try {
          val groupId: GroupId = GroupId.push(threadGroupId!!)
          Recipient.externalPossiblyMigratedGroup(groupId).id
        } catch (e: BadGroupIdException) {
          null
        }
      }

      threadServiceId != null -> {
        SignalDatabase.recipients.getOrInsertFromServiceId(threadServiceId)
      }

      threadE164 != null -> {
        SignalE164Util.formatAsE164(threadE164!!)?.let {
          SignalDatabase.recipients.getOrInsertFromE164(threadE164!!)
        }
      }

      else -> null
    }
  }

  private fun AddressableMessage.toSyncMessageId(envelopeTimestamp: Long): MessageTable.SyncMessageId? {
    return if (this.sentTimestamp != null && (Utils.anyNotNull(this.authorServiceId, this.authorServiceIdBinary) || this.authorE164 != null)) {
      val serviceId = ServiceId.parseOrNull(this.authorServiceId, this.authorServiceIdBinary)
      val id = if (serviceId != null) {
        SignalDatabase.recipients.getOrInsertFromServiceId(serviceId)
      } else {
        SignalDatabase.recipients.getOrInsertFromE164(this.authorE164!!)
      }

      MessageTable.SyncMessageId(id, this.sentTimestamp!!)
    } else {
      warn(envelopeTimestamp, "[handleSynchronizeDeleteForMe] Invalid delete sync missing timestamp or author")
      null
    }
  }

  private fun SyncMessage.DeleteForMe.AttachmentDelete.toSyncAttachmentId(syncMessageId: MessageTable.SyncMessageId?, envelopeTimestamp: Long): AttachmentTable.SyncAttachmentId? {
    val uuid = UuidUtil.fromByteStringOrNull(clientUuid)
    val digest = fallbackDigest?.toByteArray()
    val plaintextHash = fallbackPlaintextHash?.let { Base64.encodeWithPadding(it.toByteArray()) }

    if (syncMessageId == null || (uuid == null && digest == null && plaintextHash == null)) {
      warn(envelopeTimestamp, "[handleSynchronizeDeleteForMe] Invalid delete sync attachment missing identifiers")
      return null
    } else {
      return AttachmentTable.SyncAttachmentId(syncMessageId, uuid, digest, plaintextHash)
    }
  }

  private enum class BackfillApplyResult { SKIPPED, PENDING, TERMINAL, UPDATED }
}
