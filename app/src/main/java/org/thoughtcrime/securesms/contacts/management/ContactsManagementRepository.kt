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
import org.thoughtcrime.securesms.jobs.DeleteAbandonedAttachmentsJob
import org.thoughtcrime.securesms.jobs.OptimizeMessageSearchIndexJob
import org.thoughtcrime.securesms.jobs.RotateProfileKeyJob
import org.thoughtcrime.securesms.profiles.AvatarHelper
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.RecipientIds
import org.thoughtcrime.securesms.recipients.RecipientUtil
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
   * Fully removes a contact from disk to the best of our ability. Most content related to the user will be deleted, and in situations
   * where we can't/don't-want-to delete the content (like a quote), authorship will be remapped to a "Deleted contact" placeholder.
   */
  suspend fun deleteContactFromDisk(recipientId: RecipientId): DeleteResult {
    return withContext(SignalDispatchers.Default) {
      deleteContactFromDiskBlocking(recipientId)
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
  private fun deleteContactFromDiskBlocking(recipientId: RecipientId): DeleteResult {
    val stopwatch = Stopwatch("delete-contact")
    ReentrantSessionLock.INSTANCE.acquire().use {
      val result = SignalDatabase.writableDatabase.withinTransaction {
        val eligibility = getDeleteEligibilityBlocking(recipientId)
        if (eligibility != DeleteEligibility.Eligible) {
          Log.w(TAG, "Not deleting $recipientId: ${eligibility.javaClass.simpleName}")
          return@withinTransaction DeleteResult.NotEligible(eligibility)
        }
        stopwatch.split("eligibility")

        Log.i(TAG, "Deleting $recipientId")
        val recipientRecord = SignalDatabase.recipients.getRecord(recipientId)

        SignalDatabase.messages.deleteStoriesForRecipient(recipientId)
        stopwatch.split("stories")

        SignalDatabase.threads.getThreadIdFor(recipientId)?.let { threadId ->
          SignalDatabase.threads.deleteConversation(threadId, syncThreadDelete = false)
        }
        SignalDatabase.threads.deleteThread(recipientId)
        stopwatch.split("1:1-chat")

        val affectedThreadIds = SignalDatabase.messages.deleteMessagesFromRecipient(recipientId)
        stopwatch.split("group-messages")

        val e164s: Set<String> = recipientRecord.e164?.let { FuzzyPhoneNumberHelper.getVariants(it) + it }.orEmpty()
        val identifiers = RecipientIdentifiers(recipientRecord.aci, recipientRecord.pni, e164s)
        val scrubbedThreadIds = SignalDatabase.messages.scrubSerializedReferences(identifiers)
        stopwatch.split("serialized-messages")

        SignalDatabase.groups.scrubFromInactiveGroups(identifiers)
        stopwatch.split("serialized-groups")

        SignalDatabase.drafts.scrubMentions(identifiers)
        stopwatch.split("serialized-drafts")

        SignalDatabase.recipients.setWallpaper(recipientId, chatWallpaper = null, notifyDeselected = true)
        stopwatch.split("wallpaper")

        SignalDatabase.senderKeyShared.deleteAllFor(recipientId)
        for (addressName in listOfNotNull(recipientRecord.aci?.toString(), recipientRecord.pni?.toString()) + e164s) {
          SignalDatabase.sessions.deleteAllFor(addressName)
          SignalDatabase.senderKeys.deleteAllFor(addressName)
          AppDependencies.protocolStore.aci().identities().delete(addressName)
        }
        stopwatch.split("protocol")

        e164s.forEach { SignalDatabase.cds.delete(it) }
        stopwatch.split("cds")

        val snippetThreadIds = SignalDatabase.threads.scrubSnippetsReferencing(recipientId)
        stopwatch.split("snippets")

        SignalDatabase.recipients.remapToDeletedContact(recipientId)
        stopwatch.split("recipient")

        for (threadId in affectedThreadIds + scrubbedThreadIds + snippetThreadIds) {
          SignalDatabase.threads.update(threadId, unarchive = false, allowDeletion = false, syncThreadDelete = false)
        }
        stopwatch.split("thread-update")

        DeleteResult.Success
      }

      if (result is DeleteResult.NotEligible) {
        return result
      }
    }
    stopwatch.stop(TAG)

    AppDependencies.recipientCache.clear()
    RecipientIds.clearCache()
    AvatarHelper.delete(context, recipientId)
    Glide.get(context).clearDiskCache()
    ConversationUtil.removeLongLivedShortcuts(context, listOf(recipientId))

    DeleteAbandonedAttachmentsJob.enqueue()
    OptimizeMessageSearchIndexJob.enqueue()
    AppDependencies.jobManager.add(RotateProfileKeyJob())

    AppDependencies.databaseObserver.notifyRecipientChanged(recipientId)
    AppDependencies.databaseObserver.notifyConversationListListeners()

    Log.i(TAG, "Deleted $recipientId")
    return DeleteResult.Success
  }

  sealed interface DeleteEligibility {
    data object Eligible : DeleteEligibility

    /** Only people can be deleted, and never ourselves. */
    data object NotAContact : DeleteEligibility

    /** They're in the system address book, which would just sync them straight back. */
    data object SystemContact : DeleteEligibility

    /** We're still in [groups] with them, where we would keep learning about them. */
    data class SharedGroups(val groups: List<GroupRecord>) : DeleteEligibility
  }

  sealed interface DeleteResult {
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
