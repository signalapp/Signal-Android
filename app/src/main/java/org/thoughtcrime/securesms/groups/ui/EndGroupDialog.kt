/*
 * Copyright 2025 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.groups.ui

import android.content.Context
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.signal.core.ui.util.SpanUtil
import org.signal.core.ui.view.dismissOnDestroy
import org.signal.core.util.groups.GroupChangeBusyException
import org.signal.core.util.groups.GroupChangeException
import org.signal.core.util.logging.Log
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.components.SignalProgressDialog
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.groups.GroupManager
import java.io.IOException
import org.signal.core.ui.R as CoreUiR

/**
 * Handles the end group flow for admins. Shows a two-step confirmation before terminating the group, optionally
 * asking every member to delete the group's data.
 */
object EndGroupDialog {

  private val TAG = Log.tag(EndGroupDialog::class.java)

  @JvmStatic
  fun show(fragment: Fragment, groupId: GroupId.V2, groupName: String) {
    val activity = fragment.requireActivity()
    val builder = MaterialAlertDialogBuilder(activity)
      .setTitle(activity.getString(R.string.EndGroupDialog__end_s, groupName))
      .setMessage(R.string.EndGroupDialog__members_will_no_longer_be_able_to_send_or_call)
      .setPositiveButton(activity.destructive(R.string.EndGroupDialog__end_group)) { _, _ ->
        showFinalConfirmation(fragment, groupId)
      }

    if (RemoteConfig.groupDeleteDataSend) {
      builder
        .setNegativeButton(activity.destructive(R.string.EndGroupDialog__end_group_and_delete_messages)) { _, _ ->
          showDeleteConfirmation(fragment, groupId, groupName)
        }
        .setNeutralButton(android.R.string.cancel, null)
    } else {
      builder.setNegativeButton(android.R.string.cancel, null)
    }

    builder.show().dismissOnDestroy(fragment.viewLifecycle)
  }

  private fun showFinalConfirmation(fragment: Fragment, groupId: GroupId.V2) {
    val activity = fragment.requireActivity()
    MaterialAlertDialogBuilder(activity)
      .setMessage(R.string.EndGroupDialog__this_will_end_the_group_permanently)
      .setNegativeButton(android.R.string.cancel, null)
      .setPositiveButton(R.string.EndGroupDialog__end_group) { _, _ ->
        performEndGroup(activity, groupId, deleteData = false)
      }
      .show()
      .dismissOnDestroy(fragment.viewLifecycle)
  }

  private fun checkDeleteCapability(fragment: Fragment, groupId: GroupId.V2) {
    fragment.viewLifecycleOwner.lifecycleScope.launch {
      val unsupportedMembers = withContext(Dispatchers.IO) { DeleteGroupDataRepository.getMembersUnableToDeleteData(groupId) }

      if (unsupportedMembers.isEmpty()) {
        performEndGroup(fragment.requireActivity(), groupId, deleteData = true)
      } else {
        Log.i(TAG, "${unsupportedMembers.size} members cannot delete group data")
        EndGroupDeleteUnavailableDialog.show(fragment.childFragmentManager, groupId, unsupportedMembers)
      }
    }
  }

  private fun showDeleteConfirmation(fragment: Fragment, groupId: GroupId.V2, groupName: String) {
    val activity = fragment.requireActivity()
    MaterialAlertDialogBuilder(activity)
      .setTitle(activity.getString(R.string.EndGroupDialog__end_s_and_delete_messages_for_everybody, groupName))
      .setMessage(R.string.EndGroupDialog__this_will_delete_the_groups_messages)
      .setPositiveButton(activity.destructive(R.string.EndGroupDialog__end_group_and_delete_messages)) { _, _ ->
        checkDeleteCapability(fragment, groupId)
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
      .dismissOnDestroy(fragment.viewLifecycle)
  }

  fun performEndGroup(activity: FragmentActivity, groupId: GroupId.V2, deleteData: Boolean) {
    val progressDialog = SignalProgressDialog.show(
      context = activity,
      message = activity.getString(R.string.EndGroupDialog__ending_group),
      indeterminate = true
    )

    activity.lifecycleScope.launch {
      val result = withContext(Dispatchers.IO) {
        try {
          GroupManager.terminateGroup(activity, groupId, deleteData)
          GroupChangeResult.SUCCESS
        } catch (e: GroupChangeException) {
          Log.w(TAG, "Failed to end group", e)
          GroupChangeResult.failure(GroupChangeFailureReason.fromException(e))
        } catch (e: GroupChangeBusyException) {
          Log.w(TAG, "Failed to end group", e)
          GroupChangeResult.failure(GroupChangeFailureReason.fromException(e))
        } catch (e: IOException) {
          Log.w(TAG, "Failed to end group", e)
          GroupChangeResult.failure(GroupChangeFailureReason.fromException(e))
        }
      }
      progressDialog.dismiss()
      if (!result.isSuccess) {
        showRetryDialog(activity, groupId, deleteData)
      }
    }
  }

  private fun showRetryDialog(activity: FragmentActivity, groupId: GroupId.V2, deleteData: Boolean) {
    MaterialAlertDialogBuilder(activity)
      .setMessage(R.string.EndGroupDialog__ending_the_group_failed)
      .setNegativeButton(android.R.string.cancel, null)
      .setPositiveButton(R.string.EndGroupDialog__try_again) { _, _ ->
        performEndGroup(activity, groupId, deleteData)
      }
      .show()
  }

  private val Fragment.viewLifecycle: Lifecycle
    get() = viewLifecycleOwner.lifecycle

  private fun Context.destructive(stringRes: Int): CharSequence {
    return SpanUtil.color(ContextCompat.getColor(this, CoreUiR.color.signal_colorError), getString(stringRes))
  }
}
