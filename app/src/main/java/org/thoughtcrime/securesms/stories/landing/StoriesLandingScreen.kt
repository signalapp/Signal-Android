/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.stories.landing

import android.content.Context
import android.widget.ImageView
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import com.bumptech.glide.Glide
import com.google.android.material.imageview.ShapeableImageView
import com.google.android.material.shape.ShapeAppearanceModel
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.Dialogs
import org.signal.core.ui.compose.DropdownMenus
import org.signal.core.ui.compose.SignalPreviewWrapper
import org.signal.core.ui.compose.horizontalGutters
import org.signal.emoji.Emojifier
import org.signal.glide.decryptableuri.DecryptableUri
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.avatar.AvatarImage
import org.thoughtcrime.securesms.components.settings.app.subscription.BadgeImageMedium
import org.thoughtcrime.securesms.database.model.StoryViewState
import org.thoughtcrime.securesms.stories.landing.StoriesLandingState.StoryRow
import org.thoughtcrime.securesms.stories.landing.StoriesLandingState.Thumbnail
import org.thoughtcrime.securesms.util.DateUtils
import java.util.Locale
import org.signal.core.ui.R as CoreUiR

@VisibleForTesting
object StoriesLandingTestTags {
  const val SCROLLER = "stories-landing-scroller"
  const val ADD_STORY_ROW = "stories-landing-add-story-row"
  const val MY_STORY_AVATAR = "stories-landing-my-story-avatar"
  const val HIDDEN_STORIES_HEADER = "stories-landing-hidden-stories-header"
  const val EMPTY_NOTICE = "stories-landing-empty-notice"
  const val STORY_NAME = "stories-landing-story-name"
  const val MENU_HIDE = "stories-landing-menu-hide"
  const val MENU_UNHIDE = "stories-landing-menu-unhide"
  const val MENU_FORWARD = "stories-landing-menu-forward"
  const val MENU_SHARE = "stories-landing-menu-share"
  const val MENU_DELETE = "stories-landing-menu-delete"
  const val MENU_SAVE = "stories-landing-menu-save"
  const val MENU_GO_TO_CHAT = "stories-landing-menu-go-to-chat"
  const val MENU_INFO = "stories-landing-menu-info"

  private const val STORY_ROW_PREFIX = "stories-landing-story-row-"

  fun storyRow(recipientId: RecipientId): String = STORY_ROW_PREFIX + recipientId.toLong()
}

/**
 * The view tag carried by the thumbnail of [recipientId]'s row, which is the shared element the story viewer transitions
 * from. The host looks it up with `findViewWithTag` when it opens the viewer.
 */
fun storyPreviewViewTag(recipientId: RecipientId): String = "stories-landing-preview-${recipientId.toLong()}"

private const val SHARED_ELEMENT_TRANSITION_NAME = "story"
private const val HIDDEN_STORY_ALPHA = 0.5f

@Composable
fun StoriesLandingScreen(
  state: StoriesLandingState,
  onEvent: (StoriesLandingEvent) -> Unit,
  modifier: Modifier = Modifier,
  listState: LazyListState = rememberLazyListState()
) {
  Box(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background)
  ) {
    LazyColumn(
      state = listState,
      modifier = Modifier
        .fillMaxSize()
        .testTag(StoriesLandingTestTags.SCROLLER)
    ) {
      if (state.displayMyStoryItem) {
        item(key = "add-story") {
          AddStoryRow(selfRecipientId = state.selfRecipientId, onEvent = onEvent)
        }
      }

      items(items = state.visibleStories, key = { "story-${it.recipientId.toLong()}" }) { row ->
        StoryRowItem(row = row, isMenuOpen = state.contextMenuRecipientId == row.recipientId, onEvent = onEvent)
      }

      val hiddenStories = state.hiddenStories
      if (hiddenStories.isNotEmpty()) {
        item(key = "hidden-header") {
          HiddenStoriesHeader(isExpanded = state.isHiddenContentVisible, onEvent = onEvent)
        }

        if (state.isHiddenContentVisible) {
          items(items = hiddenStories, key = { "story-${it.recipientId.toLong()}" }) { row ->
            StoryRowItem(row = row, isMenuOpen = state.contextMenuRecipientId == row.recipientId, onEvent = onEvent)
          }
        }
      }
    }

    if (state.hasNoStories) {
      Text(
        text = stringResource(R.string.StoriesLandingFragment__no_recent_updates_to_show_right_now),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.outline,
        textAlign = TextAlign.Center,
        modifier = Modifier
          .align(Alignment.Center)
          .padding(horizontal = 68.dp)
          .testTag(StoriesLandingTestTags.EMPTY_NOTICE)
      )
    }

    when (val dialog = state.dialog) {
      StoriesLandingState.Dialog.None -> Unit
      is StoriesLandingState.Dialog.ConfirmHide -> {
        Dialogs.SimpleAlertDialog(
          title = stringResource(R.string.StoriesLandingScreen__hide_story_title),
          body = stringResource(R.string.StoriesLandingScreen__hide_story_message, dialog.name),
          confirm = stringResource(R.string.StoriesLandingScreen__hide),
          dismiss = stringResource(android.R.string.cancel),
          onConfirm = { onEvent(StoriesLandingEvent.HideStoryConfirmed) },
          onDeny = { onEvent(StoriesLandingEvent.DialogDismissed) },
          onDismissRequest = { onEvent(StoriesLandingEvent.DialogDismissed) }
        )
      }
      is StoriesLandingState.Dialog.ConfirmResend -> {
        Dialogs.SimpleAlertDialog(
          title = Dialogs.NoTitle,
          body = stringResource(R.string.StoriesLandingScreen__story_could_not_be_sent),
          confirm = stringResource(R.string.StoriesLandingScreen__send),
          dismiss = stringResource(android.R.string.cancel),
          onConfirm = { onEvent(StoriesLandingEvent.ResendConfirmed) },
          onDeny = { onEvent(StoriesLandingEvent.DialogDismissed) },
          onDismissRequest = { onEvent(StoriesLandingEvent.DialogDismissed) }
        )
      }
    }
  }
}

@Composable
private fun AddStoryRow(
  selfRecipientId: RecipientId,
  onEvent: (StoriesLandingEvent) -> Unit
) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier
      .fillMaxWidth()
      .storyRowBackground(isSelected = false)
      .clickable { onEvent(StoriesLandingEvent.AddStoryClicked) }
      .storyRowContentPadding()
      .testTag(StoriesLandingTestTags.ADD_STORY_ROW)
  ) {
    Box(modifier = Modifier.size(48.dp)) {
      AvatarImage(recipientId = selfRecipientId, modifier = Modifier.fillMaxSize())
      AddStoryBadge()
    }

    Column(
      modifier = Modifier
        .weight(1f)
        .padding(horizontal = 20.dp)
    ) {
      Text(
        text = stringResource(R.string.StoriesLandingScreen__my_stories),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurface
      )
      Text(
        text = stringResource(R.string.StoriesLandingFragment__tap_to_add),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
      )
    }
  }
}

private val StoryRowHighlightInsetHorizontal = 12.dp

/** Content padding inside [storyRowBackground]; together they add up to the gutter at the sides and 5dp above and below. */
@Composable
private fun Modifier.storyRowContentPadding(): Modifier {
  return this
    .horizontalGutters(gutterSize = dimensionResource(CoreUiR.dimen.gutter) - StoryRowHighlightInsetHorizontal)
    .padding(vertical = 3.dp)
}

/**
 * The conversation list's row highlight: a rounded shape inset from the edges, filled while the row's menu is open.
 */
@Composable
private fun Modifier.storyRowBackground(isSelected: Boolean): Modifier {
  val selectedColor = colorResource(R.color.conversation_list_selected_color)

  return this
    .padding(horizontal = StoryRowHighlightInsetHorizontal, vertical = 2.dp)
    .clip(RoundedCornerShape(18.dp))
    .then(if (isSelected) Modifier.background(selectedColor) else Modifier)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StoryRowItem(
  row: StoryRow,
  isMenuOpen: Boolean,
  onEvent: (StoriesLandingEvent) -> Unit
) {
  val haptics = LocalHapticFeedback.current

  Box {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier
        .fillMaxWidth()
        .storyRowBackground(isSelected = isMenuOpen)
        .combinedClickable(
          onClick = { onEvent(StoriesLandingEvent.StoryClicked(row.recipientId)) },
          onLongClick = if (row.canShowContextMenu) {
            {
              haptics.performHapticFeedback(HapticFeedbackType.LongPress)
              onEvent(StoriesLandingEvent.StoryLongClicked(row.recipientId))
            }
          } else {
            null
          }
        )
        .storyRowContentPadding()
        .testTag(StoriesLandingTestTags.storyRow(row.recipientId))
    ) {
      val contentAlpha = if (row.isHidden) HIDDEN_STORY_ALPHA else 1f

      StoryAvatar(row = row, onEvent = onEvent, modifier = Modifier.alpha(contentAlpha))

      Column(
        modifier = Modifier
          .weight(1f)
          .padding(horizontal = 20.dp)
      ) {
        StoryName(row = row, modifier = Modifier.alpha(contentAlpha))
        StoryStatus(status = row.status, contentAlpha = contentAlpha)
        if (row.showReplyIcon) {
          Icon(
            imageVector = ImageVector.vectorResource(if (row.hasReplies) R.drawable.ic_messages_solid_20 else R.drawable.symbol_reply_fill_24),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
              .size(20.dp)
              .alpha(contentAlpha)
          )
        }
      }

      StoryThumbnails(row = row, modifier = Modifier.alpha(contentAlpha))
    }

    StoryContextMenu(row = row, isMenuOpen = isMenuOpen, onEvent = onEvent)
  }
}

@Composable
private fun StoryAvatar(
  row: StoryRow,
  onEvent: (StoriesLandingEvent) -> Unit,
  modifier: Modifier = Modifier
) {
  val isMyStory = row.kind == StoryRow.Kind.MY_STORY

  Box(
    modifier = modifier
      .size(48.dp)
      .then(
        if (isMyStory) {
          Modifier
            .clickable { onEvent(StoriesLandingEvent.AddStoryClicked) }
            .testTag(StoriesLandingTestTags.MY_STORY_AVATAR)
        } else {
          Modifier
        }
      )
  ) {
    val ring: Pair<Dp, Color>? = when (row.viewState) {
      StoryViewState.NONE -> null
      StoryViewState.UNVIEWED -> 2.5.dp to MaterialTheme.colorScheme.primary
      StoryViewState.VIEWED -> 1.5.dp to colorResource(R.color.signal_inverse_transparent_25)
    }

    AvatarImage(
      recipientId = row.avatarRecipientId,
      modifier = Modifier
        .fillMaxSize()
        .then(if (ring != null) Modifier.scale(0.8f) else Modifier)
    )

    if (ring != null) {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .border(width = ring.first, color = ring.second, shape = CircleShape)
      )
    }

    if (isMyStory) {
      AddStoryBadge()
    } else if (row.badge != null) {
      BadgeImageMedium(
        badge = row.badge,
        modifier = Modifier
          .offset(x = 24.dp, y = 28.dp)
          .size(24.dp)
      )
    }
  }
}

@Composable
private fun AddStoryBadge() {
  Box(
    contentAlignment = Alignment.Center,
    modifier = Modifier
      .offset(x = 24.dp, y = 28.dp)
      .size(24.dp)
      .background(MaterialTheme.colorScheme.primary, CircleShape)
      .border(3.dp, MaterialTheme.colorScheme.onPrimary, CircleShape)
  ) {
    Icon(
      imageVector = ImageVector.vectorResource(R.drawable.symbol_plus_compact_16),
      contentDescription = null,
      tint = MaterialTheme.colorScheme.background,
      modifier = Modifier.size(14.dp)
    )
  }
}

@Composable
private fun StoryName(row: StoryRow, modifier: Modifier = Modifier) {
  val name = if (row.kind == StoryRow.Kind.MY_STORY) stringResource(R.string.StoriesLandingScreen__my_stories) else row.name

  Box(modifier = modifier.testTag(StoriesLandingTestTags.STORY_NAME)) {
    Emojifier(text = name) { annotatedText, inlineContent ->
      if (row.kind == StoryRow.Kind.RELEASE_NOTES) {
        val officialIcon = InlineTextContent(Placeholder(20.sp, 20.sp, PlaceholderVerticalAlign.Center)) {
          Icon(
            imageVector = ImageVector.vectorResource(R.drawable.ic_official_20),
            contentDescription = null,
            tint = Color.Unspecified
          )
        }

        Text(
          text = buildAnnotatedString {
            append(annotatedText)
            append(" ")
            appendInlineContent("official")
          },
          inlineContent = inlineContent + ("official" to officialIcon),
          style = MaterialTheme.typography.bodyLarge,
          color = MaterialTheme.colorScheme.onSurface
        )
      } else {
        Text(
          text = annotatedText,
          inlineContent = inlineContent,
          style = MaterialTheme.typography.bodyLarge,
          color = MaterialTheme.colorScheme.onSurface
        )
      }
    }
  }
}

@Composable
private fun StoryStatus(status: StoriesLandingState.Status, contentAlpha: Float) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    val showErrorIndicator = when (status) {
      is StoriesLandingState.Status.Sending -> status.hasFailures
      is StoriesLandingState.Status.Failed -> true
      is StoriesLandingState.Status.Sent -> false
    }

    if (showErrorIndicator) {
      Icon(
        imageVector = ImageVector.vectorResource(R.drawable.ic_error_outline_24),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.error,
        modifier = Modifier
          .padding(end = 7.dp)
          .size(14.dp)
      )
    }

    when (status) {
      is StoriesLandingState.Status.Sending -> {
        Text(
          text = if (status.count > 1) {
            stringResource(R.string.StoriesLandingItem__sending_d, status.count.toInt())
          } else {
            stringResource(R.string.StoriesLandingScreen__sending)
          },
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.alpha(contentAlpha)
        )
      }
      is StoriesLandingState.Status.Failed -> {
        Text(
          text = stringResource(if (status.isPartial) R.string.StoriesLandingScreen__partially_sent else R.string.StoriesLandingScreen__send_failed),
          style = MaterialTheme.typography.bodyMedium,
          color = colorResource(R.color.signal_alert_primary),
          modifier = Modifier.alpha(contentAlpha)
        )
      }
      is StoriesLandingState.Status.Sent -> {
        val (date, dateDescription) = DateUtils.getBriefRelativeTimeSpanString(LocalContext.current, Locale.getDefault(), status.dateSent)
        Text(
          text = date,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier
            .alpha(contentAlpha)
            .semantics { contentDescription = dateDescription }
        )
      }
    }
  }
}

/**
 * The story's thumbnail, with the user's second-newest story fanned out behind it for My Stories.
 */
@Composable
private fun StoryThumbnails(row: StoryRow, modifier: Modifier = Modifier) {
  Box(
    modifier = modifier
      .padding(vertical = 10.dp)
      .size(width = 52.dp, height = 76.dp)
  ) {
    if (row.secondaryThumbnail != null) {
      StoryThumbnail(
        thumbnail = row.secondaryThumbnail,
        transitionTag = null,
        modifier = Modifier
          .offset(y = 2.dp)
          .size(width = 36.dp, height = 64.dp)
          .rotate(-10.89f)
      )
      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(colorResource(R.color.signal_background_primary), RoundedCornerShape(10.dp))
      )
    }

    StoryThumbnail(
      thumbnail = row.primaryStory.thumbnail,
      transitionTag = storyPreviewViewTag(row.recipientId),
      modifier = Modifier
        .align(Alignment.Center)
        .size(width = 48.dp, height = 72.dp)
    )
  }
}

/**
 * A real [ImageView] rather than a composable image: the story viewer is a separate activity, and its shared element
 * transition needs a view to animate from. [transitionTag] marks the one the host should hand it.
 */
@Composable
private fun StoryThumbnail(
  thumbnail: Thumbnail?,
  transitionTag: String?,
  modifier: Modifier = Modifier
) {
  val cornerRadius = with(LocalDensity.current) { 10.dp.toPx() }

  AndroidView(
    factory = { context -> StoryThumbnailView(context, cornerRadius, isSharedElement = transitionTag != null) },
    update = { view ->
      view.tag = transitionTag
      view.bind(thumbnail)
    },
    onReset = { view ->
      view.tag = null
      view.unbind()
    },
    modifier = modifier
  )
}

private class StoryThumbnailView(
  context: Context,
  cornerRadius: Float,
  isSharedElement: Boolean
) : ShapeableImageView(context) {

  private var boundThumbnail: Thumbnail? = null
  private var hasGlideRequest = false

  init {
    scaleType = ScaleType.CENTER_CROP
    shapeAppearanceModel = ShapeAppearanceModel.builder().setAllCornerSizes(cornerRadius).build()
    setBackgroundColor(ContextCompat.getColor(context, R.color.signal_background_primary))
    if (isSharedElement) {
      ViewCompat.setTransitionName(this, SHARED_ELEMENT_TRANSITION_NAME)
    }
  }

  fun bind(thumbnail: Thumbnail?) {
    if (thumbnail == boundThumbnail) {
      return
    }

    boundThumbnail = thumbnail

    when (thumbnail) {
      null -> clear()
      is Thumbnail.Text -> {
        hasGlideRequest = true
        Glide.with(this)
          .load(thumbnail.model)
          .placeholder(thumbnail.model.getPlaceholder())
          .centerCrop()
          .dontAnimate()
          .into(this)
      }
      is Thumbnail.Media -> {
        val blurRequest = thumbnail.blur?.let { Glide.with(this).load(it).centerCrop() }
        when {
          thumbnail.uri != null -> {
            hasGlideRequest = true
            Glide.with(this)
              .load(DecryptableUri(thumbnail.uri))
              .thumbnail(blurRequest)
              .centerCrop()
              .dontAnimate()
              .into(this)
          }
          blurRequest != null -> {
            hasGlideRequest = true
            blurRequest.dontAnimate().into(this)
          }
          else -> clear()
        }
      }
    }
  }

  fun unbind() {
    boundThumbnail = null
    clear()
  }

  private fun clear() {
    if (hasGlideRequest) {
      Glide.with(this).clear(this)
      hasGlideRequest = false
    }
    setImageDrawable(null)
  }
}

@Composable
private fun StoryContextMenu(
  row: StoryRow,
  isMenuOpen: Boolean,
  onEvent: (StoriesLandingEvent) -> Unit
) {
  DropdownMenus.Menu(
    expanded = isMenuOpen,
    onDismissRequest = { onEvent(StoriesLandingEvent.ContextMenuDismissed) },
    offsetY = 12.dp
  ) {
    if (row.canToggleHidden) {
      if (row.isHidden) {
        MenuItem(CoreUiR.drawable.symbol_check_circle_24, R.string.StoriesLandingScreen__unhide_story, StoriesLandingTestTags.MENU_UNHIDE) {
          onEvent(StoriesLandingEvent.UnhideStoryClicked(row.recipientId))
        }
      } else {
        MenuItem(R.drawable.symbol_x_circle_24, R.string.StoriesLandingScreen__hide_story, StoriesLandingTestTags.MENU_HIDE) {
          onEvent(StoriesLandingEvent.HideStoryClicked(row.recipientId))
        }
      }
    }

    if (row.canManageOwnStory) {
      MenuItem(CoreUiR.drawable.symbol_forward_24, R.string.StoriesLandingScreen__forward, StoriesLandingTestTags.MENU_FORWARD) {
        onEvent(StoriesLandingEvent.ForwardStoryClicked(row.recipientId))
      }
      MenuItem(CoreUiR.drawable.symbol_share_android_24, R.string.StoriesLandingScreen__share, StoriesLandingTestTags.MENU_SHARE) {
        onEvent(StoriesLandingEvent.ShareStoryClicked(row.recipientId))
      }
      MenuItem(CoreUiR.drawable.symbol_trash_24, R.string.StoriesLandingScreen__delete, StoriesLandingTestTags.MENU_DELETE) {
        onEvent(StoriesLandingEvent.DeleteStoryClicked(row.recipientId))
      }
      MenuItem(CoreUiR.drawable.symbol_save_android_24, R.string.StoriesLandingScreen__save, StoriesLandingTestTags.MENU_SAVE) {
        onEvent(StoriesLandingEvent.SaveStoryClicked(row.recipientId))
      }
    }

    if (row.canGoToChat) {
      MenuItem(CoreUiR.drawable.symbol_open_24, R.string.StoriesLandingScreen__go_to_chat, StoriesLandingTestTags.MENU_GO_TO_CHAT) {
        onEvent(StoriesLandingEvent.GoToChatClicked(row.recipientId))
      }
    }

    MenuItem(CoreUiR.drawable.symbol_info_24, R.string.StoriesLandingScreen__info, StoriesLandingTestTags.MENU_INFO) {
      onEvent(StoriesLandingEvent.InfoClicked(row.recipientId))
    }
  }
}

@Composable
private fun MenuItem(iconRes: Int, textRes: Int, testTag: String, onClick: () -> Unit) {
  DropdownMenus.Item(
    leadingIconResId = iconRes,
    leadingIconSpacing = 8.dp,
    text = { Text(text = stringResource(textRes)) },
    onClick = onClick,
    modifier = Modifier.testTag(testTag)
  )
}

@Composable
private fun HiddenStoriesHeader(
  isExpanded: Boolean,
  onEvent: (StoriesLandingEvent) -> Unit
) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = 48.dp)
      .clickable { onEvent(StoriesLandingEvent.HiddenStoriesHeaderClicked) }
      .horizontalGutters()
      .padding(top = 16.dp, bottom = 12.dp)
      .testTag(StoriesLandingTestTags.HIDDEN_STORIES_HEADER)
  ) {
    Text(
      text = stringResource(R.string.StoriesLandingFragment__hidden_stories),
      style = MaterialTheme.typography.titleSmall,
      color = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier
        .weight(1f)
        .padding(end = 16.dp)
    )
    Icon(
      imageVector = ImageVector.vectorResource(if (isExpanded) R.drawable.ic_chevron_up_24 else R.drawable.ic_chevron_down_24),
      contentDescription = null,
      tint = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.size(24.dp)
    )
  }
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun StoriesLandingScreenPreview() {
  StoriesLandingScreen(
    state = StoriesLandingState(
      isLoaded = true,
      isHiddenContentVisible = true,
      stories = listOf(
        previewRow(id = 1, name = "My Stories", kind = StoryRow.Kind.MY_STORY, sendingCount = 2),
        previewRow(id = 2, name = "Signal", kind = StoryRow.Kind.RELEASE_NOTES, viewState = StoryViewState.UNVIEWED),
        previewRow(id = 3, name = "Weekend hiking crew", kind = StoryRow.Kind.GROUP, hasReplies = true),
        previewRow(id = 4, name = "Alex Rivera", isHidden = true)
      )
    ),
    onEvent = {}
  )
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun StoriesLandingScreenEmptyPreview() {
  StoriesLandingScreen(state = StoriesLandingState(isLoaded = true), onEvent = {})
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun StoriesLandingScreenHideDialogPreview() {
  StoriesLandingScreen(
    state = StoriesLandingState(
      isLoaded = true,
      stories = listOf(previewRow(id = 4, name = "Alex Rivera")),
      dialog = StoriesLandingState.Dialog.ConfirmHide(RecipientId.from(4), "Alex")
    ),
    onEvent = {}
  )
}

private fun previewRow(
  id: Long,
  name: String,
  kind: StoryRow.Kind = StoryRow.Kind.INDIVIDUAL,
  viewState: StoryViewState = StoryViewState.VIEWED,
  isHidden: Boolean = false,
  hasReplies: Boolean = false,
  sendingCount: Long = 0
): StoryRow {
  return StoryRow(
    recipientId = RecipientId.from(id),
    avatarRecipientId = RecipientId.from(id),
    name = name,
    shortName = name,
    senderName = name,
    badge = null,
    kind = kind,
    viewState = viewState,
    isHidden = isHidden,
    hasReplies = hasReplies,
    hasRepliesFromSelf = false,
    sendingCount = sendingCount,
    failureCount = 0,
    primaryStory = StoriesLandingState.Story(
      messageId = id,
      dateSent = System.currentTimeMillis() - 60_000,
      thumbnail = null,
      isOutgoing = kind == StoryRow.Kind.MY_STORY,
      isPending = false,
      isFailed = false,
      isIdentityMismatchFailure = false
    ),
    secondaryThumbnail = null
  )
}
