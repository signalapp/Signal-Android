package org.thoughtcrime.securesms.conversationlist

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.animation.doOnEnd
import androidx.core.content.ContextCompat
import androidx.core.view.marginStart
import androidx.core.view.updateLayoutParams
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderContextMenu
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderRecord
import org.thoughtcrime.securesms.util.adapter.mapping.LayoutFactory
import org.thoughtcrime.securesms.util.adapter.mapping.MappingAdapter
import org.thoughtcrime.securesms.util.adapter.mapping.MappingViewHolder
import org.thoughtcrime.securesms.util.visible
import kotlin.math.roundToInt
import org.signal.core.ui.R as CoreUiR

/**
* RecyclerView adapter for the chat folders displayed on conversation list
*/
class ChatFolderAdapter(val callbacks: Callbacks) : MappingAdapter() {

  init {
    registerFactory(ChatFolderMappingModel::class.java, LayoutFactory({ v -> ViewHolder(v, callbacks) }, R.layout.chat_folder_item))
  }

  class ViewHolder(itemView: View, private val callbacks: Callbacks) : MappingViewHolder<ChatFolderMappingModel>(itemView) {

    private val name: TextView = findViewById(R.id.name)
    private val unreadCount: TextView = findViewById(R.id.unread_count)
    private val unreadCountMarginStart: Int = unreadCount.marginStart
    private var unreadCountAnimator: ValueAnimator? = null

    override fun bind(model: ChatFolderMappingModel) {
      itemView.isSelected = model.isSelected

      val folder = model.chatFolder
      name.text = getName(itemView.context, folder)
      unreadCount.text = if (model.unreadCount > 99) itemView.context.getString(R.string.ChatFolderAdapter__99p) else model.unreadCount.toString()

      val showUnreadCount = model.unreadCount > 0
      if (showUnreadCount && !unreadCount.visible && payload.contains(ChatFolderMappingModel.UNREAD_COUNT_CHANGED)) {
        animateInUnreadCount()
      } else {
        unreadCountAnimator?.cancel()
        unreadCount.visible = showUnreadCount
      }

      itemView.setOnClickListener {
        callbacks.onChatFolderClicked(model.chatFolder)
      }
      itemView.setOnLongClickListener { view ->
        ChatFolderContextMenu.show(
          context = itemView.context,
          anchorView = view,
          folderType = model.chatFolder.folderType,
          unreadCount = model.unreadCount,
          isEmpty = model.isEmpty,
          isMuted = model.isMuted,
          onEdit = { callbacks.onEdit(model.chatFolder) },
          onMuteAll = { callbacks.onMuteAll(model.chatFolder) },
          onUnmuteAll = { callbacks.onUnmuteAll(model.chatFolder) },
          onReadAll = { callbacks.onReadAll(model.chatFolder) },
          onFolderSettings = { callbacks.onFolderSettings() }
        )
        true
      }
      if (model.isSelected) {
        itemView.backgroundTintList = if (callbacks.isScrolled()) {
          ColorStateList.valueOf(ContextCompat.getColor(itemView.context, CoreUiR.color.signal_colorBackground))
        } else {
          ColorStateList.valueOf(ContextCompat.getColor(itemView.context, CoreUiR.color.signal_colorSurface2))
        }
        name.setTextColor(ContextCompat.getColor(itemView.context, CoreUiR.color.signal_colorOnSurface))
      } else {
        itemView.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(itemView.context, R.color.transparent))
        name.setTextColor(ContextCompat.getColor(itemView.context, CoreUiR.color.signal_colorOnSurfaceVariant))
      }
    }

    /**
     * Grows the unread count in from nothing, so the chips beside it slide over rather than jump.
     */
    private fun animateInUnreadCount() {
      unreadCount.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
      val targetWidth = unreadCount.measuredWidth

      unreadCount.visible = true
      setUnreadCountProgress(0f, targetWidth)

      unreadCountAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = UNREAD_COUNT_ANIMATION_DURATION
        interpolator = FastOutSlowInInterpolator()
        addUpdateListener { setUnreadCountProgress(it.animatedValue as Float, targetWidth) }
        doOnEnd {
          unreadCountAnimator = null
          unreadCount.alpha = 1f
          unreadCount.scaleX = 1f
          unreadCount.scaleY = 1f
          unreadCount.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            width = ViewGroup.LayoutParams.WRAP_CONTENT
            marginStart = unreadCountMarginStart
          }
        }
        start()
      }
    }

    private fun setUnreadCountProgress(progress: Float, targetWidth: Int) {
      val fadeProgress = ((progress - 0.3f) / 0.7f).coerceIn(0f, 1f)
      val scale = 0.6f + 0.4f * fadeProgress

      unreadCount.alpha = fadeProgress
      unreadCount.scaleX = scale
      unreadCount.scaleY = scale
      unreadCount.updateLayoutParams<ViewGroup.MarginLayoutParams> {
        width = (targetWidth * progress).roundToInt()
        marginStart = (unreadCountMarginStart * progress).roundToInt()
      }
    }

    private fun getName(context: Context, folder: ChatFolderRecord): String {
      return if (folder.folderType == ChatFolderRecord.FolderType.ALL) {
        context.getString(R.string.ChatFoldersFragment__all_chats)
      } else {
        folder.name
      }
    }
  }

  companion object {
    private const val UNREAD_COUNT_ANIMATION_DURATION = 250L
  }

  interface Callbacks {
    fun onChatFolderClicked(chatFolder: ChatFolderRecord)
    fun onEdit(chatFolder: ChatFolderRecord)
    fun onMuteAll(chatFolder: ChatFolderRecord)
    fun onUnmuteAll(chatFolder: ChatFolderRecord)
    fun onReadAll(chatFolder: ChatFolderRecord)
    fun onFolderSettings()
    fun isScrolled(): Boolean
  }
}
