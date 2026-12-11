/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import org.signal.core.ui.util.ThemeUtil
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.conversation.ConversationItemDisplayMode
import org.thoughtcrime.securesms.conversation.ConversationMessage
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.util.DateUtils
import org.thoughtcrime.securesms.util.StickyHeaderDecoration
import java.util.Calendar
import java.util.Locale
import org.signal.core.ui.R as CoreUiR

/**
 * Inline date headers for a [ConversationAdapterV2] shown outside of the conversation screen, for use with [StickyHeaderDecoration].
 */
class ConversationDateHeaderAdapter(
  private val adapter: ConversationAdapterV2,
  private val hasWallpaper: Boolean
) : StickyHeaderDecoration.StickyHeaderAdapter<ConversationDateHeaderAdapter.DateHeaderViewHolder> {

  companion object {
    fun createDecoration(adapter: ConversationAdapterV2, hasWallpaper: Boolean): StickyHeaderDecoration {
      return StickyHeaderDecoration(ConversationDateHeaderAdapter(adapter, hasWallpaper), false, false, 0)
    }
  }

  private val calendar: Calendar = Calendar.getInstance()
  private val locale: Locale = Locale.getDefault()

  override fun getHeaderId(position: Int): Long {
    if (position !in 0 until adapter.itemCount) {
      return StickyHeaderDecoration.StickyHeaderAdapter.NO_HEADER_ID
    }

    val message = adapter.getConversationMessage(position) ?: return StickyHeaderDecoration.StickyHeaderAdapter.NO_HEADER_ID
    calendar.timeInMillis = message.headerTimestamp()
    return calendar.get(Calendar.YEAR) * 1000L + calendar.get(Calendar.DAY_OF_YEAR)
  }

  override fun onCreateHeaderViewHolder(parent: ViewGroup, position: Int, type: Int): DateHeaderViewHolder {
    return DateHeaderViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.conversation_item_header, parent, false))
  }

  override fun onBindHeaderViewHolder(viewHolder: DateHeaderViewHolder, position: Int, type: Int) {
    val context = viewHolder.itemView.context
    val message = requireNotNull(adapter.getConversationMessage(position))
    val timestamp = message.headerTimestamp()

    viewHolder.text.text = if (adapter.displayMode.messageMode == ConversationItemDisplayMode.MessageMode.SCHEDULED) {
      DateUtils.getScheduledMessagesDateHeaderString(context, locale, timestamp)
    } else {
      DateUtils.getConversationDateHeaderString(context, locale, timestamp)
    }

    if (hasWallpaper) {
      viewHolder.text.setBackgroundResource(R.drawable.wallpaper_bubble_background_18)
    } else {
      viewHolder.text.background = null
    }

    val textColor = if (hasWallpaper && ThemeUtil.isDarkTheme(context)) CoreUiR.color.signal_colorNeutralInverse else CoreUiR.color.signal_colorOnSurfaceVariant
    viewHolder.text.setTextColor(ContextCompat.getColor(context, textColor))
  }

  override fun getItemCount(): Int = adapter.itemCount

  private fun ConversationMessage.headerTimestamp(): Long {
    return when {
      adapter.displayMode.messageMode == ConversationItemDisplayMode.MessageMode.SCHEDULED -> (messageRecord as MmsMessageRecord).scheduledDate
      adapter.displayMode == ConversationItemDisplayMode.EditHistory -> messageRecord.dateSent
      else -> conversationTimestamp
    }
  }

  class DateHeaderViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
    val text: TextView = itemView.findViewById(R.id.text)
  }
}
