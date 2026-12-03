/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.groups.ui

import android.content.Context
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.signal.core.ui.util.SpanUtil
import org.signal.core.ui.view.dismissOnDestroy
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.util.CommunicationActions
import org.signal.core.ui.R as CoreUiR

/**
 * Confirmation flow for an admin removing a member from a group, optionally asking the member's
 * devices to delete their copy of the group's data.
 */
object RemoveFromGroupDialog {

  @JvmStatic
  fun show(
    context: Context,
    lifecycle: Lifecycle,
    memberName: String,
    groupTitle: String,
    isLinkActive: Boolean,
    canDeleteData: Boolean,
    onRemove: (deleteData: Boolean) -> Unit
  ) {
    val body = if (isLinkActive) {
      R.string.RemoveFromGroupDialog__they_will_be_notified_and_not_able_to_rejoin
    } else {
      R.string.RemoveFromGroupDialog__they_will_be_notified
    }

    val builder = MaterialAlertDialogBuilder(context)
      .setTitle(context.getString(R.string.RemoveFromGroupDialog__remove_s_from_the_group, memberName))
      .setMessage(body)
      .setPositiveButton(context.destructive(R.string.RemoveFromGroupDialog__remove)) { _, _ -> onRemove(false) }

    if (RemoteConfig.groupDeleteDataSend) {
      builder
        .setNegativeButton(context.destructive(R.string.RemoveFromGroupDialog__remove_and_delete_messages)) { _, _ ->
          if (canDeleteData || RemoteConfig.groupDeleteDataSkipCapabilityCheck) {
            showDeleteConfirmation(context, lifecycle, memberName, groupTitle, onRemove)
          } else {
            showDeleteNotAvailable(context, lifecycle, onRemove)
          }
        }
        .setNeutralButton(android.R.string.cancel, null)
    } else {
      builder.setNegativeButton(android.R.string.cancel, null)
    }

    builder.show().dismissOnDestroy(lifecycle)
  }

  private fun showDeleteConfirmation(context: Context, lifecycle: Lifecycle, memberName: String, groupTitle: String, onRemove: (deleteData: Boolean) -> Unit) {
    MaterialAlertDialogBuilder(context)
      .setTitle(context.getString(R.string.RemoveFromGroupDialog__remove_s_and_delete_group_messages, memberName))
      .setMessage(context.getString(R.string.RemoveFromGroupDialog__this_will_delete_all_messages, groupTitle))
      .setPositiveButton(context.destructive(R.string.RemoveFromGroupDialog__remove_and_delete_messages)) { _, _ -> onRemove(true) }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
      .dismissOnDestroy(lifecycle)
  }

  private fun showDeleteNotAvailable(context: Context, lifecycle: Lifecycle, onRemove: (deleteData: Boolean) -> Unit) {
    MaterialAlertDialogBuilder(context)
      .setMessage(R.string.RemoveFromGroupDialog__delete_messages_is_not_available)
      .setPositiveButton(context.destructive(R.string.RemoveFromGroupDialog__remove_anyway)) { _, _ -> onRemove(false) }
      .setNegativeButton(android.R.string.cancel, null)
      .setNeutralButton(R.string.RemoveFromGroupDialog__learn_more) { _, _ ->
        CommunicationActions.openBrowserLink(context, "https://support.signal.org/hc/articles/360050427692#admin_remove")
      }
      .show()
      .dismissOnDestroy(lifecycle)
  }

  private fun Context.destructive(stringRes: Int): CharSequence {
    return SpanUtil.color(ContextCompat.getColor(this, CoreUiR.color.signal_colorError), getString(stringRes))
  }
}
