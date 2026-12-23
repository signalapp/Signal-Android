package org.thoughtcrime.securesms.messages

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.squareup.wire.internal.toUnmodifiableList
import org.signal.core.models.ServiceId
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.PNI
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.LRUCache
import org.signal.core.util.PendingIntentFlags
import org.signal.core.util.UuidUtil
import org.signal.core.util.logging.Log
import org.signal.core.util.logging.logW
import org.signal.core.util.orNull
import org.signal.core.util.roundedString
import org.signal.libsignal.metadata.InvalidMetadataMessageException
import org.signal.libsignal.metadata.InvalidMetadataVersionException
import org.signal.libsignal.metadata.ProtocolDuplicateMessageException
import org.signal.libsignal.metadata.ProtocolException
import org.signal.libsignal.metadata.ProtocolInvalidKeyException
import org.signal.libsignal.metadata.ProtocolInvalidKeyIdException
import org.signal.libsignal.metadata.ProtocolInvalidMessageException
import org.signal.libsignal.metadata.ProtocolInvalidVersionException
import org.signal.libsignal.metadata.ProtocolLegacyMessageException
import org.signal.libsignal.metadata.ProtocolNoSessionException
import org.signal.libsignal.metadata.ProtocolUntrustedIdentityException
import org.signal.libsignal.metadata.SelfSendException
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.groups.GroupSessionBuilder
import org.signal.libsignal.protocol.groups.state.SenderKeyStore
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.DecryptionErrorMessage
import org.signal.libsignal.protocol.message.SenderKeyDistributionMessage
import org.signal.libsignal.zkgroup.InvalidInputException
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.crypto.ReentrantSessionLock
import org.thoughtcrime.securesms.crypto.SealedSenderAccessUtil
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.groups.BadGroupIdException
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.jobmanager.JobManager
import org.thoughtcrime.securesms.jobs.AutomaticSessionResetJob
import org.thoughtcrime.securesms.jobs.PreKeysSyncJob
import org.thoughtcrime.securesms.jobs.SendRetryReceiptJob
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.logsubmit.SubmitDebugLogActivity
import org.thoughtcrime.securesms.messages.SignalServiceProtoUtil.hasGroupContext
import org.thoughtcrime.securesms.messages.protocol.BufferedProtocolStore
import org.thoughtcrime.securesms.notifications.NotificationChannels
import org.thoughtcrime.securesms.notifications.NotificationIds
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.RecipientIds
import org.thoughtcrime.securesms.util.SignalTrace
import org.thoughtcrime.securesms.util.asChain
import org.whispersystems.signalservice.api.InvalidMessageStructureException
import org.whispersystems.signalservice.api.crypto.ContentHint
import org.whispersystems.signalservice.api.crypto.EnvelopeMetadata
import org.whispersystems.signalservice.api.crypto.SignalGroupSessionBuilder
import org.whispersystems.signalservice.api.crypto.SignalServiceCipher
import org.whispersystems.signalservice.api.crypto.SignalServiceCipherResult
import org.whispersystems.signalservice.api.messages.EnvelopeContentValidator
import org.whispersystems.signalservice.api.push.SignalServiceAddress
import org.whispersystems.signalservice.internal.push.Content
import org.whispersystems.signalservice.internal.push.Envelope
import org.whispersystems.signalservice.internal.push.PniSignatureMessage
import org.whispersystems.signalservice.internal.util.Util
import java.util.Optional
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.DurationUnit

/**
 * This class is designed to handle everything around the process of taking an [Envelope] and decrypting it into something
 * that you can use (or provide an appropriate error if something goes wrong). We'll also use this space to go over some
 * high-level concepts in message decryption.
 */
object MessageDecryptor {

  private val TAG = Log.tag(MessageDecryptor::class.java)

  private val decryptionErrorCounts: MutableMap<RecipientId, DecryptionErrorCount> = LRUCache(100)

  /**
   * Decrypts an envelope and provides a [Result]. This method has side effects, but all of them are limited to [SignalDatabase].
   * That means that this operation should be atomic when performed within a transaction.
   * To keep that property, there may be [Result.followUpOperations] you have to perform after your transaction is committed.
   * These can vary from enqueueing jobs to inserting items into the [org.thoughtcrime.securesms.database.PendingRetryReceiptCache].
   */
  fun decrypt(
    context: Context,
    bufferedProtocolStore: BufferedProtocolStore,
    envelope: Envelope,
    serverDeliveredTimestamp: Long
  ): Result {
    val selfAci: ACI = SignalStore.account.requireAci()
    val selfPni: PNI? = SignalStore.account.pni

    val destination: ServiceId? = ServiceId.parseOrNull(envelope.destinationServiceId, envelope.destinationServiceIdBinary)

    if (destination == null) {
      Log.w(TAG, "${logPrefix(envelope)} Missing destination address! Invalid message, ignoring.")
      return Result.Ignore(envelope, serverDeliveredTimestamp, emptyList())
    }

    if (destination != selfAci && destination != selfPni) {
      Log.w(TAG, "${logPrefix(envelope)} Destination address does not match our ACI or PNI! Invalid message, ignoring.")
      return Result.Ignore(envelope, serverDeliveredTimestamp, emptyList())
    }

    if (destination == selfPni && Util.anyNotNull(envelope.sourceServiceId, envelope.sourceServiceIdBinary)) {
      Log.i(TAG, "${logPrefix(envelope)} Received a message at our PNI. Marking as needing a PNI signature.")

      val sourceServiceId = ServiceId.parseOrNull(envelope.sourceServiceId, envelope.sourceServiceIdBinary)

      if (sourceServiceId != null) {
        val sender = RecipientIds.from(sourceServiceId)
        SignalDatabase.recipients.markNeedsPniSignature(sender)
      } else {
        Log.w(TAG, "${logPrefix(envelope)} Could not mark sender as needing a PNI signature because the sender serviceId was invalid!")
      }
    }

    if (destination == selfPni && Util.allAreNull(envelope.sourceServiceId, envelope.sourceServiceIdBinary)) {
      Log.w(TAG, "${logPrefix(envelope)} Got a sealed sender message to our PNI? Invalid message, ignoring.")
      return Result.Ignore(envelope, serverDeliveredTimestamp, emptyList())
    }

    val sourceServiceId = ServiceId.parseOrNull(envelope.sourceServiceId, envelope.sourceServiceIdBinary)
    if (sourceServiceId is PNI && envelope.type != Envelope.Type.SERVER_DELIVERY_RECEIPT) {
      Log.w(TAG, "${logPrefix(envelope)} Got a message from a PNI that was not a SERVER_DELIVERY_RECEIPT.")
      return Result.Ignore(envelope, serverDeliveredTimestamp, emptyList())
    }

    val followUpOperations: MutableList<FollowUpOperation> = mutableListOf()

    if (envelope.type == Envelope.Type.PREKEY_MESSAGE) {
      Log.i(TAG, "${logPrefix(envelope)} Prekey message. Scheduling a prekey sync job.")
      followUpOperations += FollowUpOperation {
        PreKeysSyncJob.create().asChain()
      }
    }

    val bufferedStore = bufferedProtocolStore.get(destination)
    val localAddress = SignalServiceAddress(destination, SignalStore.account.e164)
    val cipher = SignalServiceCipher(localAddress, SignalStore.account.deviceId, bufferedStore, ReentrantSessionLock.INSTANCE, SealedSenderAccessUtil.getCertificateValidator())

    val startTimeNanos = System.nanoTime()
    SignalTrace.beginSection("MessageDecryptor#cipherDecrypt")

    val cipherResult: SignalServiceCipherResult? = try {
      cipher.decrypt(envelope, serverDeliveredTimestamp)
    } catch (e: Exception) {
      return buildResultForDecryptionFailure(context, envelope, serverDeliveredTimestamp, followUpOperations, e)
    } finally {
      SignalTrace.endSection()
    }

    val endTimeNanos = System.nanoTime()

    val hadSealedSenderSource = Util.allAreNull(envelope.sourceServiceId, envelope.sourceServiceIdBinary)

    @Suppress("NAME_SHADOWING")
    val envelope = if (cipherResult?.metadata?.sourceServiceId != null) {
      envelope.newBuilder()
        .sourceServiceIdBinary(cipherResult.metadata.sourceServiceId.toByteString())
        .sourceDeviceId(cipherResult.metadata.sourceDeviceId)
        .build()
    } else {
      envelope
    }

    if (cipherResult == null) {
      Log.w(TAG, "${logPrefix(envelope)} Decryption resulted in a null result!", true)
      return Result.Ignore(envelope, serverDeliveredTimestamp, followUpOperations.toUnmodifiableList())
    }

    if (cipherResult.metadata.sourceServiceId is PNI && hadSealedSenderSource) {
      Log.w(TAG, "${logPrefix(envelope)} Invalid message! Sealed sender used for a PNI.")
      return Result.Ignore(envelope, serverDeliveredTimestamp, followUpOperations.toUnmodifiableList())
    }

    Log.d(TAG, "${logPrefix(envelope, cipherResult)} Successfully decrypted the envelope in ${(endTimeNanos - startTimeNanos).nanoseconds.toDouble(DurationUnit.MILLISECONDS).roundedString(2)} ms  (GUID ${UuidUtil.getStringUUID(envelope.serverGuid, envelope.serverGuidBinary)}). Delivery latency: ${serverDeliveredTimestamp - envelope.serverTimestamp!!} ms, Urgent: ${envelope.urgent}")

    val validationResult: EnvelopeContentValidator.Result = EnvelopeContentValidator.validate(envelope, cipherResult.content, SignalStore.account.aci!!, cipherResult.metadata.ciphertextMessageType)

    if (validationResult is EnvelopeContentValidator.Result.Invalid) {
      Log.w(TAG, "${logPrefix(envelope, cipherResult)} Invalid content! ${validationResult.reason}", validationResult.throwable)

      if (RemoteConfig.internalUser) {
        postInvalidMessageNotification(context, validationResult.reason)
      }

      return Result.Ignore(envelope, serverDeliveredTimestamp, followUpOperations.toUnmodifiableList())
    }

    if (validationResult is EnvelopeContentValidator.Result.UnsupportedDataMessage) {
      Log.w(TAG, "${logPrefix(envelope, cipherResult)} Unsupported DataMessage! Our version: ${validationResult.ourVersion}, their version: ${validationResult.theirVersion}")
      return Result.UnsupportedDataMessage(envelope, serverDeliveredTimestamp, cipherResult.toErrorMetadata(), followUpOperations.toUnmodifiableList())
    }

    // Must handle SKDM's immediately, because subsequent decryptions could rely on it
    if (cipherResult.content.senderKeyDistributionMessage != null) {
      handleSenderKeyDistributionMessage(
        envelope,
        cipherResult.metadata.sourceServiceId,
        cipherResult.metadata.sourceDeviceId,
        SenderKeyDistributionMessage(cipherResult.content.senderKeyDistributionMessage!!.toByteArray()),
        bufferedProtocolStore.getAciStore()
      )
    }

    if (cipherResult.content.pniSignatureMessage != null) {
      if (cipherResult.metadata.sourceServiceId is ACI) {
        handlePniSignatureMessage(
          envelope,
          bufferedProtocolStore,
          cipherResult.metadata.sourceServiceId as ACI,
          cipherResult.metadata.sourceE164,
          cipherResult.metadata.sourceDeviceId,
          cipherResult.content.pniSignatureMessage!!
        )
      } else {
        Log.w(TAG, "${logPrefix(envelope)} Ignoring PNI signature because the sourceServiceId isn't an ACI!")
      }
    } else if (cipherResult.content.pniSignatureMessage != null) {
      Log.w(TAG, "${logPrefix(envelope)} Ignoring PNI signature because the feature flag is disabled!")
    }

    // TODO We can move this to the "message processing" stage once we give it access to the envelope. But for now it'll stay here.
    if (envelope.report_spam_token != null && envelope.report_spam_token!!.size > 0) {
      val sender = RecipientIds.from(cipherResult.metadata.sourceServiceId)
      SignalDatabase.recipients.setReportingToken(sender, envelope.report_spam_token!!.toByteArray())
    }

    return Result.Success(envelope, serverDeliveredTimestamp, cipherResult.content, cipherResult.metadata, followUpOperations.toUnmodifiableList())
  }

  private fun buildResultForDecryptionFailure(
    context: Context,
    envelope: Envelope,
    serverDeliveredTimestamp: Long,
    followUpOperations: MutableList<FollowUpOperation>,
    e: Exception
  ): Result {
    return when (e) {
      is ProtocolInvalidKeyIdException,
      is ProtocolInvalidKeyException,
      is ProtocolUntrustedIdentityException,
      is ProtocolNoSessionException,
      is ProtocolInvalidMessageException -> {
        Log.w(TAG, "${logPrefix(envelope, e)} Decryption error!", e, true)

        if (RemoteConfig.internalUser) {
          postDecryptionErrorNotification(context)
        }

        if (RemoteConfig.retryReceipts) {
          buildResultForDecryptionError(context, envelope, serverDeliveredTimestamp, followUpOperations, e)
        } else {
          Log.w(TAG, "${logPrefix(envelope, e)} Retry receipts disabled! Enqueuing a session reset job, which will also insert an error message.", e, true)

          followUpOperations += FollowUpOperation {
            Recipient.external(e.sender)?.takeUnless { it.isUnknown }?.let {
              AutomaticSessionResetJob(it.id, e.senderDevice, envelope.clientTimestamp!!).asChain()
            } ?: null.logW(TAG, "${logPrefix(envelope, e)} Failed to create a recipient with the provided identifier!")
          }

          Result.Ignore(envelope, serverDeliveredTimestamp, followUpOperations.toUnmodifiableList())
        }
      }

      is ProtocolDuplicateMessageException -> {
        Log.w(TAG, "${logPrefix(envelope, e)} Duplicate message!", e)
        Result.Ignore(envelope, serverDeliveredTimestamp, followUpOperations.toUnmodifiableList())
      }

      is InvalidMetadataVersionException,
      is InvalidMetadataMessageException,
      is InvalidMessageStructureException -> {
        Log.w(TAG, "${logPrefix(envelope)} Invalid message structure!", e, true)
        Result.Ignore(envelope, serverDeliveredTimestamp, followUpOperations.toUnmodifiableList())
      }

      is SelfSendException -> {
        Log.i(TAG, "[${envelope.clientTimestamp}] Dropping sealed sender message from self!", e)
        Result.Ignore(envelope, serverDeliveredTimestamp, followUpOperations.toUnmodifiableList())
      }

      is ProtocolInvalidVersionException -> {
        Log.w(TAG, "${logPrefix(envelope, e)} Invalid version!", e, true)
        Result.InvalidVersion(envelope, serverDeliveredTimestamp, e.toErrorMetadata(), followUpOperations.toUnmodifiableList())
      }

      is ProtocolLegacyMessageException -> {
        Log.w(TAG, "${logPrefix(envelope, e)} Legacy message!", e, true)
        Result.LegacyMessage(envelope, serverDeliveredTimestamp, e.toErrorMetadata(), followUpOperations)
      }

      else -> {
        Log.w(TAG, "${logPrefix(envelope)} Encountered an unexpected exception! Dropping the envelope so we don't block the queue.", e, true)

        if (RemoteConfig.internalUser) {
          postInvalidMessageNotification(context, "Unexpected exception: ${e.javaClass.simpleName}")
        }

        Result.Ignore(envelope, serverDeliveredTimestamp, followUpOperations.toUnmodifiableList())
      }
    }
  }

  private fun buildResultForDecryptionError(
    context: Context,
    envelope: Envelope,
    serverDeliveredTimestamp: Long,
    followUpOperations: MutableList<FollowUpOperation>,
    protocolException: ProtocolException
  ): Result {
    if (ServiceId.parseOrNull(envelope.destinationServiceId, envelope.destinationServiceIdBinary) == SignalStore.account.pni) {
      Log.w(TAG, "${logPrefix(envelope)} Decryption error for message sent to our PNI! Ignoring.")

      if (envelope.type == Envelope.Type.PREKEY_MESSAGE) {
        Log.w(TAG, "${logPrefix(envelope)} Decryption error was on a prekey message. Forcing a prekey rotation.", true)
        followUpOperations += FollowUpOperation {
          PreKeysSyncJob.create(forceRotationRequested = true).asChain()
        }
      }

      return Result.Ignore(envelope, serverDeliveredTimestamp, followUpOperations.toUnmodifiableList())
    }

    val contentHint: ContentHint = ContentHint.fromType(protocolException.contentHint)
    val senderDevice: Int = protocolException.senderDevice
    val receivedTimestamp: Long = System.currentTimeMillis()
    val sender: Recipient = Recipient.external(protocolException.sender)?.takeUnless { it.isUnknown } ?: return Result.Ignore(envelope, serverDeliveredTimestamp, followUpOperations)
    val senderServiceId: ServiceId? = ServiceId.parseOrNull(protocolException.sender)

    if (sender.isSelf) {
      Log.w(TAG, "${logPrefix(envelope)} Decryption error for a sync message! Enqueuing a session reset job.", true)

      followUpOperations += FollowUpOperation {
        AutomaticSessionResetJob(sender.id, senderDevice, envelope.clientTimestamp!!).asChain()
      }

      return Result.Ignore(envelope, serverDeliveredTimestamp, followUpOperations)
    }

    val errorCount: DecryptionErrorCount = decryptionErrorCounts.getOrPut(sender.id) { DecryptionErrorCount(count = 0, lastReceivedTime = 0) }
    val timeSinceLastError = receivedTimestamp - errorCount.lastReceivedTime
    if (timeSinceLastError > RemoteConfig.retryReceiptMaxCountResetAge && errorCount.count > 0) {
      Log.i(TAG, "${logPrefix(envelope, senderServiceId)} Resetting decryption error count for ${sender.id} because it has been $timeSinceLastError ms since the last error.", true)
      errorCount.count = 0
    }

    errorCount.count++
    errorCount.lastReceivedTime = receivedTimestamp

    if (errorCount.count > RemoteConfig.retryReceiptMaxCount) {
      Log.w(TAG, "${logPrefix(envelope, senderServiceId)} This is error number ${errorCount.count} from ${sender.id}, which is greater than the maximum of ${RemoteConfig.retryReceiptMaxCount}. Ignoring.", true)

      if (contentHint == ContentHint.IMPLICIT) {
        Log.w(TAG, "${logPrefix(envelope, senderServiceId)} The content hint is $contentHint, so no error message is needed.", true)
        return Result.Ignore(envelope, serverDeliveredTimestamp, followUpOperations)
      } else {
        Log.w(TAG, "${logPrefix(envelope, senderServiceId)} The content hint is $contentHint, so we need to insert an error right away.", true)
        return Result.DecryptionError(envelope, serverDeliveredTimestamp, protocolException.toErrorMetadata(), followUpOperations.toUnmodifiableList())
      }
    } else {
      Log.w(TAG, "${logPrefix(envelope, senderServiceId)} This is error number ${errorCount.count} from ${sender.id}.${if (errorCount.count > 1) " It has been $timeSinceLastError ms since the last error." else "" }", true)
    }

    followUpOperations += FollowUpOperation {
      val retryJob = buildSendRetryReceiptJob(envelope, protocolException, sender) ?: return@FollowUpOperation null

      // Note: if the message is sealed sender, it's envelope type will be UNIDENTIFIED_SENDER. The only way we can currently check if the error is
      // prekey-related in that situation is using a string match.
      if (envelope.type == Envelope.Type.PREKEY_MESSAGE || protocolException.message?.lowercase()?.contains("prekey") == true) {
        Log.w(TAG, "${logPrefix(envelope, senderServiceId)} Got a decryption error on a prekey message. Forcing a prekey rotation before requesting the retry.", true)
        PreKeysSyncJob.create(forceRotationRequested = true).asChain().then(retryJob)
      } else {
        retryJob.asChain()
      }
    }

    return when (contentHint) {
      ContentHint.DEFAULT -> {
        Log.w(TAG, "${logPrefix(envelope, senderServiceId)} The content hint is $contentHint, so we need to insert an error right away.", true)
        Result.DecryptionError(envelope, serverDeliveredTimestamp, protocolException.toErrorMetadata(), followUpOperations.toUnmodifiableList())
      }

      ContentHint.RESENDABLE -> {
        Log.w(TAG, "${logPrefix(envelope, senderServiceId)} The content hint is $contentHint, so we can try to resend the message.", true)

        followUpOperations += FollowUpOperation {
          val groupId: GroupId? = protocolException.parseGroupId(envelope)

          val threadId: Long? = if (groupId != null) {
            if (!SignalDatabase.groups.groupExists(groupId)) {
              Log.w(TAG, "${logPrefix(envelope, senderServiceId)} No group found for $groupId! Not inserting a retry receipt.")
              return@FollowUpOperation null
            }

            val groupRecipient: Recipient = Recipient.externalPossiblyMigratedGroup(groupId)
            SignalDatabase.threads.getThreadIdFor(groupRecipient.id)
          } else {
            SignalDatabase.threads.getThreadIdFor(sender.id)
          }

          if (threadId == null) {
            Log.w(TAG, "${logPrefix(envelope, senderServiceId)} Thread does not already exist for sender ${sender.id}! We will not create one just to show a retry receipt.")
            return@FollowUpOperation null
          }

          AppDependencies.pendingRetryReceiptCache.insert(sender.id, senderDevice, envelope.clientTimestamp!!, receivedTimestamp, threadId)
          AppDependencies.pendingRetryReceiptManager.scheduleIfNecessary()
          null
        }

        Result.Ignore(envelope, serverDeliveredTimestamp, followUpOperations)
      }

      ContentHint.IMPLICIT -> {
        Log.w(TAG, "${logPrefix(envelope, senderServiceId)} The content hint is $contentHint, so no error message is needed.", true)
        Result.Ignore(envelope, serverDeliveredTimestamp, followUpOperations)
      }
    }
  }

  private fun handleSenderKeyDistributionMessage(envelope: Envelope, serviceId: ServiceId, deviceId: Int, message: SenderKeyDistributionMessage, senderKeyStore: SenderKeyStore) {
    Log.i(TAG, "${logPrefix(envelope, serviceId)} Processing SenderKeyDistributionMessage for distributionId ${message.distributionId}")

    val sender = SignalProtocolAddress(serviceId.toString(), deviceId)
    SignalGroupSessionBuilder(ReentrantSessionLock.INSTANCE, GroupSessionBuilder(senderKeyStore)).process(sender, message)
  }

  private fun handlePniSignatureMessage(envelope: Envelope, protocolStore: BufferedProtocolStore, aci: ACI, e164: String?, deviceId: Int, pniSignatureMessage: PniSignatureMessage) {
    Log.i(TAG, "${logPrefix(envelope, aci)} Processing PniSignatureMessage")

    val pni: PNI = PNI.parseOrThrow(pniSignatureMessage.pni!!.toByteArray())

    if (SignalDatabase.recipients.isAssociated(aci, pni)) {
      Log.i(TAG, "${logPrefix(envelope, aci)}[handlePniSignatureMessage] ACI ($aci) and PNI ($pni) are already associated.")
      return
    }

    val aciAddress = SignalProtocolAddress(aci.toString(), deviceId)
    val pniAddress = SignalProtocolAddress(pni.toString(), deviceId)
    val aciIdentity = protocolStore.getAciStore().getIdentity(aciAddress)
    var pniIdentity = protocolStore.getAciStore().getIdentity(pniAddress)

    if (aciIdentity == null) {
      Log.w(TAG, "${logPrefix(envelope, aci)}[validatePniSignature] No identity found for ACI address $aciAddress")
      return
    }

    if (pniIdentity == null) {
      Log.w(TAG, "${logPrefix(envelope, aci)}[validatePniSignature] No identity found for PNI address $pniAddress")
      if (deviceId != SignalServiceAddress.DEFAULT_DEVICE_ID) {
        pniIdentity = protocolStore.getAciStore().getIdentity(SignalProtocolAddress(pni.toString(), SignalServiceAddress.DEFAULT_DEVICE_ID))

        if (pniIdentity != null) {
          Log.w(TAG, "${logPrefix(envelope, aci)}[validatePniSignature] Found PNI identity when looking up device 1. Using that.")
        } else {
          Log.w(TAG, "${logPrefix(envelope, aci)}[validatePniSignature] No PNI identity when looking up device 1 either.")
          return
        }
      } else {
        return
      }
    }

    if (pniIdentity.verifyAlternateIdentity(aciIdentity, pniSignatureMessage.signature!!.toByteArray())) {
      Log.i(TAG, "${logPrefix(envelope, aci)}[validatePniSignature] PNI signature is valid. Associating ACI ($aci) with PNI ($pni)")
      SignalDatabase.recipients.getAndPossiblyMergePnpVerified(aci, pni, e164)
    } else {
      Log.w(TAG, "${logPrefix(envelope, aci)}[validatePniSignature] Invalid PNI signature! Cannot associate ACI ($aci) with PNI ($pni)")
    }
  }

  private fun postDecryptionErrorNotification(context: Context) {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
      Log.w(TAG, "postDecryptionErrorNotification: Notification permission is not granted.")
      return
    }

    val notification: Notification = NotificationCompat.Builder(context, NotificationChannels.getInstance().FAILURES)
      .setSmallIcon(R.drawable.ic_notification)
      .setContentTitle("[Internal-only] Failed to decrypt a message!")
      .setContentText("Tap to send a debug log")
      .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, SubmitDebugLogActivity::class.java), PendingIntentFlags.mutable()))
      .build()

    NotificationManagerCompat.from(context).notify(NotificationIds.INTERNAL_ERROR, notification)
  }

  private fun postInvalidMessageNotification(context: Context, message: String) {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
      Log.w(TAG, "postInvalidMessageNotification: Notification permission is not granted.")
      return
    }

    val notification: Notification = NotificationCompat.Builder(context, NotificationChannels.getInstance().FAILURES)
      .setSmallIcon(R.drawable.ic_notification)
      .setContentTitle("[Internal-only] Received an invalid message!")
      .setContentText("$message Tap to send a debug log.")
      .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, SubmitDebugLogActivity::class.java), PendingIntentFlags.mutable()))
      .build()

    NotificationManagerCompat.from(context).notify(NotificationIds.INTERNAL_ERROR, notification)
  }

  private fun logPrefix(envelope: Envelope): String {
    return logPrefix(envelope.clientTimestamp!!, ServiceId.parseOrNull(envelope.sourceServiceId, envelope.sourceServiceIdBinary)?.logString() ?: "<sealed>", envelope.sourceDeviceId)
  }

  private fun logPrefix(envelope: Envelope, sender: ServiceId?): String {
    return logPrefix(envelope.clientTimestamp!!, sender?.logString() ?: "?", envelope.sourceDeviceId)
  }

  private fun logPrefix(envelope: Envelope, sender: String): String {
    return logPrefix(envelope.clientTimestamp!!, ServiceId.parseOrNull(sender)?.logString() ?: "?", envelope.sourceDeviceId)
  }

  private fun logPrefix(envelope: Envelope, cipherResult: SignalServiceCipherResult): String {
    return logPrefix(envelope.clientTimestamp!!, cipherResult.metadata.sourceServiceId.logString(), cipherResult.metadata.sourceDeviceId)
  }

  private fun logPrefix(envelope: Envelope, exception: ProtocolException): String {
    return if (exception.sender != null) {
      logPrefix(envelope.clientTimestamp!!, ServiceId.parseOrNull(exception.sender)?.logString() ?: "?", exception.senderDevice)
    } else {
      logPrefix(envelope.clientTimestamp!!, ServiceId.parseOrNull(envelope.sourceServiceId, envelope.sourceServiceIdBinary).toString(), envelope.sourceDeviceId)
    }
  }

  private fun logPrefix(timestamp: Long, sender: String?, deviceId: Int?): String {
    val senderString = sender ?: "null"
    return "[$timestamp] $senderString:${deviceId ?: 0} |"
  }

  /**
   * Returns null if the original message is too malformed to build a [DecryptionErrorMessage] from, in which case the sender couldn't act on a retry
   * receipt anyway.
   */
  private fun buildSendRetryReceiptJob(envelope: Envelope, protocolException: ProtocolException, sender: Recipient): SendRetryReceiptJob? {
    val originalContent: ByteArray
    val envelopeType: Int

    if (protocolException.unidentifiedSenderMessageContent.isPresent) {
      originalContent = protocolException.unidentifiedSenderMessageContent.get().content
      envelopeType = protocolException.unidentifiedSenderMessageContent.get().type
    } else {
      originalContent = envelope.content!!.toByteArray()
      envelopeType = envelope.type!!.value.toCiphertextMessageType()
    }

    val decryptionErrorMessage: DecryptionErrorMessage = try {
      DecryptionErrorMessage.forOriginalMessage(originalContent, envelopeType, envelope.clientTimestamp!!, protocolException.senderDevice)
    } catch (e: Exception) {
      Log.w(TAG, "${logPrefix(envelope, protocolException)} Unable to build a decryption error message from the original content. Skipping the retry receipt.", e, true)
      return null
    } catch (e: AssertionError) {
      Log.w(TAG, "${logPrefix(envelope, protocolException)} Unable to build a decryption error message from the original content. Skipping the retry receipt.", e, true)
      return null
    }
    val groupId: GroupId? = protocolException.parseGroupId(envelope)
    return SendRetryReceiptJob(sender.id, Optional.ofNullable(groupId), decryptionErrorMessage)
  }

  private fun ProtocolException.parseGroupId(envelope: Envelope): GroupId? {
    return if (this.groupId.isPresent) {
      try {
        GroupId.push(this.groupId.get())
      } catch (e: BadGroupIdException) {
        Log.w(TAG, "[${envelope.clientTimestamp}] Bad groupId!", true)
        null
      }
    } else {
      null
    }
  }

  private fun Int.toCiphertextMessageType(): Int {
    return when (this) {
      Envelope.Type.DOUBLE_RATCHET.value -> CiphertextMessage.WHISPER_TYPE
      Envelope.Type.PREKEY_MESSAGE.value -> CiphertextMessage.PREKEY_TYPE
      Envelope.Type.UNIDENTIFIED_SENDER.value -> CiphertextMessage.SENDERKEY_TYPE
      Envelope.Type.PLAINTEXT_CONTENT.value -> CiphertextMessage.PLAINTEXT_CONTENT_TYPE
      else -> CiphertextMessage.WHISPER_TYPE
    }
  }

  private fun ProtocolException.toErrorMetadata(): ErrorMetadata {
    return ErrorMetadata(
      sender = this.sender,
      senderDevice = this.senderDevice,
      groupMasterKey = this.groupId.map { it.toGroupMasterKeyOrNull() }.orNull()
    )
  }

  private fun SignalServiceCipherResult.toErrorMetadata(): ErrorMetadata {
    val groupMasterKey = if (this.content.dataMessage.hasGroupContext) {
      this.content.dataMessage!!.groupV2!!.masterKey!!.toByteArray().toGroupMasterKeyOrNull()
    } else {
      null
    }
    return ErrorMetadata(
      sender = this.metadata.sourceServiceId.toString(),
      senderDevice = this.metadata.sourceDeviceId,
      groupMasterKey = groupMasterKey
    )
  }

  private fun ByteArray.toGroupMasterKeyOrNull(): GroupMasterKey? {
    return try {
      GroupMasterKey(this)
    } catch (e: InvalidInputException) {
      Log.w(TAG, "Malformed group master key while building error metadata. Dropping the group association.", e)
      null
    }
  }

  sealed interface Result {
    val envelope: Envelope
    val serverDeliveredTimestamp: Long
    val followUpOperations: List<FollowUpOperation>

    /** Successfully decrypted the envelope content. The plaintext [Content] is available. */
    data class Success(
      override val envelope: Envelope,
      override val serverDeliveredTimestamp: Long,
      val content: Content,
      val metadata: EnvelopeMetadata,
      override val followUpOperations: List<FollowUpOperation>
    ) : Result

    /** We could not decrypt the message, and an error should be inserted into the user's chat history. */
    class DecryptionError(
      override val envelope: Envelope,
      override val serverDeliveredTimestamp: Long,
      override val errorMetadata: ErrorMetadata,
      override val followUpOperations: List<FollowUpOperation>
    ) : Result, Error

    /** The envelope used an invalid version of the Signal protocol. */
    class InvalidVersion(
      override val envelope: Envelope,
      override val serverDeliveredTimestamp: Long,
      override val errorMetadata: ErrorMetadata,
      override val followUpOperations: List<FollowUpOperation>
    ) : Result, Error

    /** The envelope used an old format that hasn't been used since 2015. This shouldn't be happening. */
    class LegacyMessage(
      override val envelope: Envelope,
      override val serverDeliveredTimestamp: Long,
      override val errorMetadata: ErrorMetadata,
      override val followUpOperations: List<FollowUpOperation>
    ) : Result, Error

    /**
     * Indicates the that the [org.whispersystems.signalservice.internal.push.SignalServiceProtos.DataMessage.getRequiredProtocolVersion]
     * is higher than we support.
     */
    class UnsupportedDataMessage(
      override val envelope: Envelope,
      override val serverDeliveredTimestamp: Long,
      override val errorMetadata: ErrorMetadata,
      override val followUpOperations: List<FollowUpOperation>
    ) : Result, Error

    /** There are no further results from this envelope that need to be processed. There may still be [followUpOperations]. */
    class Ignore(
      override val envelope: Envelope,
      override val serverDeliveredTimestamp: Long,
      override val followUpOperations: List<FollowUpOperation>
    ) : Result

    interface Error {
      val errorMetadata: ErrorMetadata
    }
  }

  data class ErrorMetadata(
    val sender: String,
    val senderDevice: Int,
    val groupMasterKey: GroupMasterKey?
  ) {
    val groupId: GroupId.V2? by lazy { groupMasterKey?.let { GroupId.v2(it) } }
  }

  data class DecryptionErrorCount(
    var count: Int,
    var lastReceivedTime: Long
  )

  fun interface FollowUpOperation {
    fun run(): JobManager.Chain?
  }
}
