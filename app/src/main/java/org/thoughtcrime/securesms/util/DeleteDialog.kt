package org.thoughtcrime.securesms.util

import android.content.Context
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.core.SingleEmitter
import org.signal.core.util.concurrent.SignalExecutors
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.jobs.MultiDeviceDeleteSyncJob
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.ratelimit.RateLimitUtil
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.sms.MessageSender
import org.thoughtcrime.securesms.storage.StorageSyncHelper
import org.thoughtcrime.securesms.util.task.ProgressDialogAsyncTask

object DeleteDialog {

  /**
   * Displays a deletion dialog for the given set of message records.
   *
   * @param context           Android Context
   * @param messageRecords    The message records to delete
   * @param title             The dialog title
   * @param message           The dialog message, or null
   * @param forceRemoteDelete Allow remote deletion, even if it would normally be disallowed
   *
   * @return a Single with the [DeleteResult] of the user's choice.
   */
  fun show(
    context: Context,
    messageRecords: Set<MessageRecord>,
    title: CharSequence? = null,
    message: CharSequence = context.resources.getQuantityString(R.plurals.ConversationFragment_delete_selected_messages, messageRecords.size, messageRecords.size),
    forceRemoteDelete: Boolean = false,
    isAdmin: Boolean = false
  ): Single<DeleteResult> = Single.create { emitter ->
    val builder = MaterialAlertDialogBuilder(context)
    val isNoteToSelfDelete = isNoteToSelfDelete(messageRecords)

    builder.setTitle(title)
    if (!isNoteToSelfDelete) {
      builder.setMessage(message)
    }
    builder.setCancelable(true)

    if (forceRemoteDelete) {
      builder.setPositiveButton(R.string.ConversationFragment_delete_for_everyone) { _, _ -> deleteForEveryone(messageRecords = messageRecords, emitter = emitter) }
    } else {
      val positiveButton = if (isNoteToSelfDelete) {
        R.string.ConversationFragment_delete
      } else {
        R.string.ConversationFragment_delete_for_me
      }

      builder.setPositiveButton(positiveButton) { _, _ ->
        DeleteProgressDialogAsyncTask(context, messageRecords) {
          emitter.onSuccess(DeleteResult.DeletedForMe(threadDeleted = it))
        }.executeOnExecutor(SignalExecutors.BOUNDED)
      }

      if (MessageConstraintsUtil.isValidRemoteDeleteSend(messageRecords, System.currentTimeMillis()) && !isNoteToSelfDelete) {
        builder.setNeutralButton(R.string.ConversationFragment_delete_for_everyone) { _, _ -> handleDeleteForEveryone(context = context, messageRecords = messageRecords, emitter = emitter) }
      } else if (MessageConstraintsUtil.isValidAdminDeleteSend(messageRecords, System.currentTimeMillis(), isAdmin) && !isNoteToSelfDelete) {
        builder.setNeutralButton(R.string.ConversationFragment_delete_for_everyone) { _, _ -> handleAdminDeleteForEveryone(context, messageRecords, emitter) }
      }
    }

    builder.setNegativeButton(android.R.string.cancel) { _, _ -> emitter.onSuccess(DeleteResult.Cancelled) }
    builder.setOnCancelListener { emitter.onSuccess(DeleteResult.Cancelled) }
    builder.show()
  }

  private fun isNoteToSelfDelete(messageRecords: Set<MessageRecord>): Boolean {
    return messageRecords.all { messageRecord: MessageRecord -> messageRecord.isOutgoing && messageRecord.toRecipient.isSelf }
  }

  private fun handleAdminDeleteForEveryone(context: Context, messageRecords: Set<MessageRecord>, emitter: SingleEmitter<DeleteResult>) {
    if (SignalStore.uiHints.hasSeenAdminDeleteEducationDialog()) {
      handleDeleteForEveryone(context = context, messageRecords = messageRecords, emitter = emitter)
    } else {
      MaterialAlertDialogBuilder(context)
        .setTitle(context.getString(R.string.ConversationFragment_delete_for_everyone_title))
        .setMessage(context.resources.getQuantityString(R.plurals.ConversationFragment_delete_for_everyone_body, messageRecords.size, messageRecords.size))
        .setPositiveButton(R.string.ConversationFragment_delete_for_everyone) { _, _ ->
          SignalStore.uiHints.setHasSeenAdminDeleteEducationDialog()
          SignalExecutors.BOUNDED.execute {
            SignalDatabase.recipients.markNeedsSync(Recipient.self().id)
            StorageSyncHelper.scheduleSyncForDataChange()
          }
          handleDeleteForEveryone(context = context, messageRecords = messageRecords, emitter = emitter)
        }
        .setNegativeButton(android.R.string.cancel) { _, _ -> emitter.onSuccess(DeleteResult.Cancelled) }
        .setOnCancelListener { emitter.onSuccess(DeleteResult.Cancelled) }
        .show()
    }
  }

  private fun handleDeleteForEveryone(context: Context, messageRecords: Set<MessageRecord>, emitter: SingleEmitter<DeleteResult>) {
    if (SignalStore.uiHints.hasConfirmedDeleteForEveryoneOnce()) {
      deleteForEveryone(messageRecords, emitter)
    } else {
      MaterialAlertDialogBuilder(context)
        .setMessage(R.string.ConversationFragment_this_message_will_be_deleted_for_everyone_in_the_conversation)
        .setPositiveButton(R.string.ConversationFragment_delete_for_everyone) { _, _ ->
          SignalStore.uiHints.markHasConfirmedDeleteForEveryoneOnce()
          deleteForEveryone(messageRecords, emitter)
        }
        .setNegativeButton(android.R.string.cancel) { _, _ -> emitter.onSuccess(DeleteResult.Cancelled) }
        .setOnCancelListener { emitter.onSuccess(DeleteResult.Cancelled) }
        .show()
    }
  }

  private fun deleteForEveryone(messageRecords: Set<MessageRecord>, emitter: SingleEmitter<DeleteResult>) {
    SignalExecutors.BOUNDED.execute {
      messageRecords.forEach { message ->
        if (MessageConstraintsUtil.isValidRemoteDeleteSend(message, System.currentTimeMillis())) {
          MessageSender.sendRemoteDelete(message.id)
        } else {
          MessageSender.sendAdminDelete(message.id)
        }
      }

      emitter.onSuccess(DeleteResult.DeletedForEveryone)
    }
  }

  sealed interface DeleteResult {
    data object Cancelled : DeleteResult
    data class DeletedForMe(val threadDeleted: Boolean) : DeleteResult
    data object DeletedForEveryone : DeleteResult
  }

  private class DeleteProgressDialogAsyncTask(
    context: Context,
    private val messageRecords: Set<MessageRecord>,
    private val onDeletionCompleted: ((Boolean) -> Unit)
  ) : ProgressDialogAsyncTask<Void, Void, Boolean>(
    context,
    R.string.ConversationFragment_deleting,
    R.string.ConversationFragment_deleting_messages
  ) {
    override fun doInBackground(vararg params: Void?): Boolean {
      var threadDeleted = false

      messageRecords.forEach { record ->
        if (SignalDatabase.messages.deleteMessage(record.id)) {
          threadDeleted = true
        }
      }

      MultiDeviceDeleteSyncJob.enqueueMessageDeletes(messageRecords)

      if (messageRecords.any { it.isOutgoing && it.isPending }) {
        RateLimitUtil.unblockSendJobsForDeletedMessages()
      }

      return threadDeleted
    }

    override fun onPostExecute(result: Boolean?) {
      super.onPostExecute(result)
      onDeletionCompleted(result == true)
    }
  }
}
