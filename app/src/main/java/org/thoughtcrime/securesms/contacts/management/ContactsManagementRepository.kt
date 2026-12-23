package org.thoughtcrime.securesms.contacts.management

import android.content.Context
import androidx.annotation.CheckResult
import androidx.annotation.WorkerThread
import com.bumptech.glide.Glide
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.schedulers.Schedulers
import kotlinx.coroutines.withContext
import org.signal.core.database.withinTransaction
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.Stopwatch
import org.signal.core.util.concurrent.SignalDispatchers
import org.signal.core.util.groups.GroupChangeException
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.contacts.sync.FuzzyPhoneNumberHelper
import org.thoughtcrime.securesms.crypto.ReentrantSessionLock
import org.thoughtcrime.securesms.database.RecipientIdentifiers
import org.thoughtcrime.securesms.database.RecipientTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.GroupRecord
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.groups.GroupManager
import org.thoughtcrime.securesms.jobs.ContactDeleteJob
import org.thoughtcrime.securesms.jobs.DeleteAbandonedAttachmentsJob
import org.thoughtcrime.securesms.jobs.MultiDeviceDeleteContactSyncJob
import org.thoughtcrime.securesms.jobs.OptimizeMessageSearchIndexJob
import org.thoughtcrime.securesms.jobs.RotateProfileKeyJob
import org.thoughtcrime.securesms.profiles.AvatarHelper
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.RecipientIds
import org.thoughtcrime.securesms.recipients.RecipientUtil
import org.thoughtcrime.securesms.storage.StorageSyncHelper
import org.thoughtcrime.securesms.util.ConversationUtil
import java.io.IOException
import kotlin.jvm.optionals.getOrNull

class ContactsManagementRepository(context: Context) {
  private val context = context.applicationContext

  @CheckResult
  fun blockContact(recipient: Recipient): Completable {
    return Completable.fromAction {
      if (recipient.isDistributionList) {
        error("Blocking a distribution list makes no sense")
      } else if (recipient.isGroup) {
        RecipientUtil.block(context, recipient)
      } else {
        RecipientUtil.blockNonGroup(context, recipient)
      }
    }.subscribeOn(Schedulers.io())
  }

  @CheckResult
  fun hideContact(recipient: Recipient): Completable {
    return Completable.fromAction {
      if (recipient.isGroup || recipient.isDistributionList || recipient.isSelf) {
        error("Cannot hide groups, self, or distribution lists.")
      }

      val rotateProfileKey = !recipient.hasGroupsInCommon
      SignalDatabase.recipients.markHidden(recipient.id, rotateProfileKey, false)
      if (rotateProfileKey) {
        AppDependencies.jobManager.add(RotateProfileKeyJob())
      }
    }.subscribeOn(Schedulers.io())
  }

  suspend fun getDisplayName(recipientId: RecipientId): String {
    return withContext(SignalDispatchers.Default) {
      Recipient.resolved(recipientId).getDisplayName(context)
    }
  }

  suspend fun getDeleteEligibility(recipientId: RecipientId): DeleteEligibility {
    return withContext(SignalDispatchers.Default) {
      getDeleteEligibilityBlocking(recipientId)
    }
  }

  /**
   * Leaves all of the specified groups. Will attempt to leave all of them, with some retries in the case of network errors.
   */
  suspend fun leaveGroups(groupRecipientIds: List<RecipientId>): LeaveGroupsResult {
    return withContext(SignalDispatchers.IO) {
      var allLeft = true

      for (groupRecipientId in groupRecipientIds) {
        val groupId = SignalDatabase.groups.getGroup(groupRecipientId).getOrNull()?.id ?: continue

        if (!leaveGroupBlocking(groupId.requirePush())) {
          allLeft = false
        }
      }

      if (allLeft) {
        LeaveGroupsResult.Success
      } else {
        LeaveGroupsResult.Failure
      }
    }
  }

  /**
   * Deleting a contact can be very expensive, and because we may have to do it in response to a sync message, we've got to be careful how we
   * split up the work. The naive approach of doing everything in one transaction could lock up the entire database for tens of seconds while we
   * delete a thread.
   *
   * Instead, we split contact deletion into two parts:
   *
   * (1) [beginContactDelete]: Clear out all the identifiers and metadata for a contact, and deactivate the thread so it doesn't show in the list.
   *     At this point, without any identifiers, it should be impossible for the thread to be found or resurrected. Quote authors for this contact
   *     will show as "Unknown". It also enqueues a job ([ContactDeleteJob]) that will do part (2).
   * (2) [finishContactDelete]: Delete all the remaining data. This includes the thread, as well as any references to identifiers that may be serialized in
   *     columns. Finally, it will remap the recipient to the shared "Deleted contact", which will make things like quote author references switch from
   *     "Unknown" -> "Deleted contact".
   */
  suspend fun beginContactDelete(recipientId: RecipientId): DeleteResult {
    return withContext(SignalDispatchers.Default) {
      beginContactDeleteBlocking(recipientId, fromSyncMessage = false)
    }
  }

  /**
   * Same functionality as [beginContactDelete], but we don't send the sync message, and we run it blocking rather than in a suspend function.
   * We also loosen eligibility requirements.
   */
  @WorkerThread
  fun beginContactDeleteFromSyncMessage(recipientId: RecipientId): DeleteResult {
    return beginContactDeleteBlocking(recipientId, fromSyncMessage = true)
  }

  /**
   * See [beginContactDelete] for more context.
   *
   * This finishes the delete, including deleting the actual thread, which is done in batches under the hood to avoid holding a transaction for too long.
   *
   * @param identifiers Who they were before their row was blanked, used to find references to them in serialized data.
   * @param maxMessageId The newest message that existed when the delete began. The batched deletes and scrubs don't go past it.
   */
  @WorkerThread
  fun finishContactDelete(recipientId: RecipientId, identifiers: RecipientIdentifiers, maxMessageId: Long) {
    // We're basically using the database as the locking layer, since this is called from a job that is enqueued before [beginContactDeletion] finishes.
    // Acquiring the lock here just keeps the proper sequencing for the two halves of the delete.
    val isPending = SignalDatabase.writableDatabase.withinTransaction {
      SignalDatabase.recipients.isClearedContact(recipientId)
    }

    if (!isPending) {
      Log.w(TAG, "$recipientId is not waiting to be deleted. Either we already finished, or the delete was rolled back.")
      return
    }

    val stopwatch = Stopwatch("finish-contact-delete")

    SignalDatabase.messages.deleteStoriesForRecipient(recipientId, maxMessageId)
    stopwatch.split("stories")

    val threadId = SignalDatabase.threads.getThreadIdFor(recipientId)
    if (threadId != null) {
      SignalDatabase.messages.deleteMessagesInThreadUpToId(threadId, maxMessageId)
    }
    stopwatch.split("1:1-chat")

    val affectedThreadIds = SignalDatabase.messages.deleteMessagesFromRecipient(recipientId, maxMessageId)
    stopwatch.split("group-messages")

    val scrubbedThreadIds = SignalDatabase.messages.scrubSerializedReferences(identifiers, maxMessageId)
    stopwatch.split("serialized-messages")

    SignalDatabase.groups.scrubFromInactiveGroups(identifiers)
    stopwatch.split("serialized-groups")

    SignalDatabase.drafts.scrubMentions(identifiers)
    stopwatch.split("serialized-drafts")

    SignalDatabase.writableDatabase.withinTransaction {
      SignalDatabase.threads.deleteThread(recipientId)
      val snippetThreadIds = SignalDatabase.threads.scrubSnippetsReferencing(recipientId)
      SignalDatabase.recipients.remapToDeletedContact(recipientId)

      for (threadId in affectedThreadIds + scrubbedThreadIds + snippetThreadIds) {
        SignalDatabase.threads.update(threadId, unarchive = false, allowDeletion = false, syncThreadDelete = false)
      }
    }
    stopwatch.split("recipient")
    stopwatch.stop(TAG)

    Log.i(TAG, "Finished deleting $recipientId")

    AppDependencies.recipientCache.clear()
    RecipientIds.clearCache()
    Glide.get(context).clearDiskCache()

    DeleteAbandonedAttachmentsJob.enqueue()
    OptimizeMessageSearchIndexJob.enqueue()

    AppDependencies.databaseObserver.notifyRecipientChanged(recipientId)
    AppDependencies.databaseObserver.notifyConversationListListeners()
  }

  /**
   * @return Whether we left the group. Network errors are retried, up to [LEAVE_GROUP_ATTEMPTS] attempts in total.
   */
  @WorkerThread
  private fun leaveGroupBlocking(groupId: GroupId.Push): Boolean {
    for (attempt in 1..LEAVE_GROUP_ATTEMPTS) {
      try {
        GroupManager.leaveGroup(context, groupId, true)
        return true
      } catch (e: IOException) {
        Log.w(TAG, "Failed to leave group on attempt $attempt of $LEAVE_GROUP_ATTEMPTS.", e)
      } catch (e: GroupChangeException) {
        Log.w(TAG, "Failed to leave group.", e)
        return false
      }
    }

    return false
  }

  @WorkerThread
  private fun getDeleteEligibilityBlocking(recipientId: RecipientId): DeleteEligibility {
    val record = SignalDatabase.recipients.getRecord(recipientId)

    if (record.recipientType != RecipientTable.RecipientType.INDIVIDUAL || recipientId == Recipient.self().id) {
      return DeleteEligibility.NotAContact
    }

    if (record.aci == null && record.pni == null) {
      return DeleteEligibility.NoServiceId
    }

    if (record.systemContactUri != null) {
      return DeleteEligibility.SystemContact
    }

    val sharedGroups = SignalDatabase.groups.getPushGroupsContainingMember(recipientId).filter { it.isActive && it.isV2Group }
    if (sharedGroups.isNotEmpty()) {
      return DeleteEligibility.SharedGroups(sharedGroups)
    }

    return DeleteEligibility.Eligible
  }

  @WorkerThread
  private fun beginContactDeleteBlocking(recipientId: RecipientId, fromSyncMessage: Boolean): DeleteResult {
    return ReentrantSessionLock.INSTANCE.acquire().use {
      SignalDatabase.writableDatabase.withinTransaction {
        val eligibility = getDeleteEligibilityBlocking(recipientId)
        val canDelete = eligibility == DeleteEligibility.Eligible || (fromSyncMessage && (eligibility is DeleteEligibility.SharedGroups || eligibility == DeleteEligibility.SystemContact))
        if (!canDelete) {
          Log.w(TAG, "Not deleting $recipientId: ${eligibility.javaClass.simpleName}")
          return@withinTransaction DeleteResult.NotEligible(eligibility)
        }

        Log.i(TAG, "Deleting $recipientId")
        val recipientRecord = SignalDatabase.recipients.getRecord(recipientId)

        ContactDeleteJob.enqueue(
          recipientId = recipientId,
          aci = recipientRecord.aci,
          pni = recipientRecord.pni,
          e164 = recipientRecord.e164,
          maxMessageId = SignalDatabase.messages.getMaxId()
        )

        SignalDatabase.threads.getThreadIdFor(recipientId)?.let { threadId ->
          SignalDatabase.threads.deactivateThread(threadId)
        }

        SignalDatabase.recipients.setWallpaper(recipientId, chatWallpaper = null, notifyDeselected = true)

        SignalDatabase.senderKeyShared.deleteAllFor(recipientId)
        val e164s: Set<String> = recipientRecord.e164?.let { FuzzyPhoneNumberHelper.getVariants(it) + it }.orEmpty()
        for (addressName in listOfNotNull(recipientRecord.aci?.toString(), recipientRecord.pni?.toString()) + e164s) {
          SignalDatabase.sessions.deleteAllFor(addressName)
          SignalDatabase.senderKeys.deleteAllFor(addressName)
          AppDependencies.protocolStore.aci().identities().delete(addressName)
        }

        e164s.forEach { SignalDatabase.cds.delete(it) }

        SignalDatabase.recipients.clearContactRecipient(recipientId)
        SignalDatabase.recipients.markNeedsSync(Recipient.self().id)

        SignalDatabase.runPostSuccessfulTransaction {
          AppDependencies.recipientCache.clear()
          RecipientIds.clearCache()
          StorageSyncHelper.scheduleSyncForDataChange()
          AvatarHelper.delete(context, recipientId)
          ConversationUtil.removeLongLivedShortcuts(context, listOf(recipientId))

          AppDependencies.jobManager.add(RotateProfileKeyJob())

          if (!fromSyncMessage) {
            MultiDeviceDeleteContactSyncJob.enqueue(recipientRecord.aci ?: recipientRecord.pni)
          }

          AppDependencies.databaseObserver.notifyRecipientChanged(recipientId)
          AppDependencies.databaseObserver.notifyConversationListListeners()
        }

        DeleteResult.Success
      }
    }
  }

  sealed interface DeleteEligibility {
    data object Eligible : DeleteEligibility

    /** Only people can be deleted, and never ourselves. */
    data object NotAContact : DeleteEligibility

    /** We only know their phone number, which isn't enough to tell linked devices who to delete. */
    data object NoServiceId : DeleteEligibility

    /** They're in the system address book, which would just sync them straight back. */
    data object SystemContact : DeleteEligibility

    /** We're still in [groups] with them, where we would keep learning about them. */
    data class SharedGroups(val groups: List<GroupRecord>) : DeleteEligibility
  }

  sealed interface DeleteResult {
    /** The contact can no longer be found. A [ContactDeleteJob] will finish the longer part of the delete. */
    data object Success : DeleteResult
    data class NotEligible(val reason: DeleteEligibility) : DeleteResult
  }

  sealed interface LeaveGroupsResult {
    data object Success : LeaveGroupsResult
    data object Failure : LeaveGroupsResult
  }

  companion object {
    private val TAG = Log.tag(ContactsManagementRepository::class)

    private const val LEAVE_GROUP_ATTEMPTS = 3
  }
}
