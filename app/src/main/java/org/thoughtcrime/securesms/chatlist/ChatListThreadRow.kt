/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.DropdownMenus
import org.signal.core.ui.compose.SignalPreviewWrapper
import org.signal.core.ui.compose.horizontalGutters
import org.signal.core.ui.fonts.SignalSymbols
import org.signal.core.ui.util.ThemeUtil
import org.signal.emoji.EmojiText
import org.signal.glide.compose.GlideImage
import org.signal.glide.compose.GlideImageScaleType
import org.signal.glide.decryptableuri.DecryptableUri
import org.signal.uicomponents.styledtext.StyleRange
import org.signal.uicomponents.styledtext.StyledString
import org.signal.uicomponents.styledtext.StyledText
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.avatar.AvatarImage
import org.thoughtcrime.securesms.components.settings.app.subscription.BadgeImageMedium
import org.thoughtcrime.securesms.util.DateUtils
import java.util.Locale
import org.signal.core.ui.R as CoreUiR

private val RowHighlightInsetHorizontal = 12.dp
private val RowHighlightInsetVertical = 2.dp
private val RowPaddingVertical = 10.dp
private val AvatarPaddingTop = 4.dp

/** Keeps the markers under the date from crowding out the snippet beside them. */
private val StatusMaxWidth = 120.dp
private val AvatarSize = 48.dp
private val RowHighlightShape = RoundedCornerShape(18.dp)
private val UnreadPillShape = RoundedCornerShape(12.5.dp)

private const val SELECTION_ANIMATION_MS = 150

/** Dims the media thumbnail a touch, so that a light image still reads against a light background. */
private val ThumbnailOverlay = Color.Black.copy(alpha = 0.08f)

private const val THUMBNAIL_INLINE_ID = "thumbnail"
private const val TYPING_CYCLE_MS = 1500f
private const val TYPING_DOT_MS = 600f
private const val TYPING_DOT_STAGGER_MS = 150f
private const val TYPING_MIN_ALPHA = 0.4f
private const val TYPING_MIN_SCALE = 0.75f

/**
 * A chat's row in the list: who it is with, a summary of its newest message, and markers for what state it is in.
 *
 * @param isActive Whether this is the chat open beside the list.
 * @param isTyping Whether someone is typing in the chat, which takes the place of the summary.
 * @param timestampTick Changes when the relative date should be worked out again.
 * @param isSelecting Whether chats are being selected, which gives every row a checkbox.
 * @param isSelected Whether this chat is one of those selected.
 * @param menuActions What this chat's long-press menu offers. Null unless the menu is open.
 */
@Composable
internal fun ChatListThreadRow(
  row: ChatListRow.Thread,
  isTyping: Boolean,
  timestampTick: Int,
  onEvent: (ChatListEvent) -> Unit,
  modifier: Modifier = Modifier,
  isActive: Boolean = false,
  isSelecting: Boolean = false,
  isSelected: Boolean = false,
  menuActions: List<ChatListMenuAction>? = null
) {
  Box(modifier = modifier.fillMaxWidth()) {
    ThreadRowContent(
      row = row,
      isTyping = isTyping,
      timestampTick = timestampTick,
      isActive = isActive,
      isSelecting = isSelecting,
      isSelected = isSelected,
      isHighlighted = isSelected || menuActions != null,
      onEvent = onEvent
    )

    if (!isSelecting) {
      val avatarInteractions = remember { MutableInteractionSource() }
      val isAvatarPressed by avatarInteractions.collectIsPressedAsState()
      val avatarDescription = stringResource(R.string.conversation_list_item_view__contact_photo_image)

      Box(modifier = Modifier.matchParentSize()) {
        Box(
          contentAlignment = Alignment.TopEnd,
          modifier = Modifier
            .width(dimensionResource(CoreUiR.dimen.gutter) + AvatarSize)
            .fillMaxHeight()
            .semantics { contentDescription = avatarDescription }
            .clickable(
              interactionSource = avatarInteractions,
              indication = null,
              onClick = { onEvent(ChatListEvent.AvatarClicked(row.threadId)) }
            )
            .testTag(ChatListTestTags.avatar(row.threadId))
        ) {
          if (isAvatarPressed) {
            Box(
              modifier = Modifier
                .padding(top = RowPaddingVertical + AvatarPaddingTop)
                .size(AvatarSize)
                .background(color = colorResource(R.color.touch_highlight), shape = CircleShape)
            )
          }
        }
      }
    }

    var lastMenuActions by remember { mutableStateOf(emptyList<ChatListMenuAction>()) }
    if (menuActions != null) {
      lastMenuActions = menuActions
    }

    if (lastMenuActions.isNotEmpty()) {
      DropdownMenus.Menu(
        expanded = menuActions != null,
        onDismissRequest = { onEvent(ChatListEvent.ContextMenuDismissed) },
        offsetX = 12.dp,
        offsetY = 12.dp
      ) {
        lastMenuActions.forEach { action ->
          DropdownMenus.Item(
            leadingIconResId = action.iconRes,
            leadingIconSpacing = 8.dp,
            text = { Text(text = action.label(count = 1)) },
            onClick = { onEvent(ChatListEvent.ContextMenuActionClicked(row.threadId, action)) },
            modifier = Modifier.testTag(ChatListTestTags.menuAction(action))
          )
        }
      }
    }
  }
}

/**
 * The row itself. Taps on it open the chat, apart from those the avatar's own tap target takes first: that reaches
 * from the leading edge of the row to the far side of the avatar, for the full height of the row.
 */
@Composable
private fun ThreadRowContent(
  row: ChatListRow.Thread,
  isTyping: Boolean,
  timestampTick: Int,
  isActive: Boolean,
  isSelecting: Boolean,
  isSelected: Boolean,
  isHighlighted: Boolean,
  onEvent: (ChatListEvent) -> Unit
) {
  val haptics = LocalHapticFeedback.current

  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = RowHighlightInsetHorizontal)
      .then(
        if (isActive) {
          Modifier.background(color = MaterialTheme.colorScheme.secondaryContainer, shape = RowHighlightShape)
        } else {
          Modifier
        }
      )
      .padding(vertical = RowHighlightInsetVertical)
      .clip(RowHighlightShape)
      .then(if (isHighlighted && !isActive) Modifier.background(colorResource(R.color.conversation_list_selected_color)) else Modifier)
      .combinedClickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = ripple(color = colorResource(R.color.conversation_list_selected_color)),
        onClick = { onEvent(ChatListEvent.ThreadClicked(row.threadId)) },
        onLongClick = {
          haptics.performHapticFeedback(HapticFeedbackType.LongPress)
          onEvent(ChatListEvent.ThreadLongClicked(row.threadId))
        }
      )
      .then(if (isActive || isSelected) Modifier.semantics { selected = true } else Modifier)
      .horizontalGutters(gutterSize = dimensionResource(CoreUiR.dimen.gutter) - RowHighlightInsetHorizontal)
      .padding(vertical = RowPaddingVertical - RowHighlightInsetVertical)
      .heightIn(min = 64.dp)
      .testTag(ChatListTestTags.thread(row.threadId))
  ) {
    val selectionMark = remember { MutableTransitionState(isSelecting) }
    selectionMark.targetState = isSelecting

    if (selectionMark.currentState || selectionMark.targetState) {
      AnimatedVisibility(
        visibleState = selectionMark,
        enter = expandHorizontally(tween(SELECTION_ANIMATION_MS)) + fadeIn(tween(SELECTION_ANIMATION_MS)),
        exit = shrinkHorizontally(tween(SELECTION_ANIMATION_MS)) + fadeOut(tween(SELECTION_ANIMATION_MS)),
        modifier = Modifier.align(Alignment.CenterVertically)
      ) {
        SelectionMark(isSelected = isSelected, modifier = Modifier.padding(end = 24.dp))
      }
    }

    Box(modifier = Modifier.padding(top = AvatarPaddingTop)) {
      AvatarImage(recipientId = row.recipientId, useProfile = false, modifier = Modifier.size(AvatarSize))

      if (row.badge != null) {
        BadgeImageMedium(
          badge = row.badge,
          modifier = Modifier
            .padding(start = 28.dp, top = 30.dp)
            .size(24.dp)
        )
      }
    }

    Column(
      modifier = Modifier
        .weight(1f)
        .padding(start = 20.dp)
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        ThreadTitle(
          row = row,
          modifier = Modifier
            .weight(1f)
            .padding(end = 12.dp)
        )

        if (row.date > 0) {
          ThreadDate(date = row.date, isRead = row.isRead, timestampTick = timestampTick)
        }
      }

      Row {
        if (row.hasFailedAlert) {
          Icon(
            imageVector = ImageVector.vectorResource(R.drawable.symbol_error_circle_compact_16),
            contentDescription = stringResource(R.string.conversation_item_sent__send_failed_indicator_description),
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier
              .padding(top = 2.dp, end = 2.dp)
              .size(16.dp)
              .testTag(ChatListTestTags.FAILED_ALERT)
          )
        }

        Box(
          modifier = Modifier
            .weight(1f)
            .padding(end = 12.dp)
        ) {
          ThreadSnippet(
            snippet = row.snippet,
            modifier = if (isTyping) {
              Modifier
                .alpha(0f)
                .clearAndSetSemantics { }
            } else {
              Modifier
            }
          )

          if (isTyping) {
            TypingIndicator(
              modifier = Modifier
                .padding(top = 4.dp)
                .testTag(ChatListTestTags.TYPING_INDICATOR)
            )
          }
        }

        ThreadStatus(
          row = row,
          modifier = Modifier
            .padding(top = 6.dp)
            .widthIn(max = StatusMaxWidth)
        )
      }
    }
  }
}

/**
 * The ring every row gets while chats are being selected, filled in with a check on the ones that are.
 */
@Composable
private fun SelectionMark(isSelected: Boolean, modifier: Modifier = Modifier) {
  Box(
    contentAlignment = Alignment.Center,
    modifier = modifier
      .size(24.dp)
      .testTag(if (isSelected) ChatListTestTags.SELECTED_MARK else ChatListTestTags.UNSELECTED_MARK)
  ) {
    if (isSelected) {
      Icon(
        painter = painterResource(R.drawable.ic_check_circle_solid_24),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier
          .padding(2.dp)
          .background(color = MaterialTheme.colorScheme.onPrimary, shape = CircleShape)
          .size(24.dp)
      )
    } else {
      Box(
        modifier = Modifier
          .size(24.dp)
          .border(width = 1.5.dp, color = MaterialTheme.colorScheme.outline, shape = CircleShape)
      )
    }
  }
}

/**
 * Who the chat is with, along with the markers for a pinned, verified or muted chat.
 */
@Composable
private fun ThreadTitle(row: ChatListRow.Thread, modifier: Modifier = Modifier) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = modifier
  ) {
    if (row.showPin) {
      Icon(
        imageVector = ImageVector.vectorResource(R.drawable.symbol_pin_16),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
          .padding(end = 5.dp)
          .size(16.dp)
          .testTag(ChatListTestTags.PIN)
      )
    }

    EmojiText(
      text = if (row.isSelf) stringResource(R.string.note_to_self) else row.title,
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurface,
      maxLines = 1,
      modifier = Modifier
        .weight(1f, fill = false)
        .testTag(ChatListTestTags.THREAD_TITLE)
    )

    if (row.isVerified) {
      Image(
        painter = painterResource(R.drawable.ic_official_20),
        contentDescription = null,
        modifier = Modifier
          .padding(start = 4.dp)
          .size(20.dp)
          .testTag(ChatListTestTags.VERIFIED)
      )
    }

    if (row.isMuted) {
      Icon(
        painter = painterResource(R.drawable.ic_bell_disabled_16),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
          .padding(start = 4.dp)
          .size(16.dp)
          .testTag(ChatListTestTags.MUTED)
      )
    }
  }
}

@Composable
private fun ThreadDate(date: Long, isRead: Boolean, timestampTick: Int) {
  val context = LocalContext.current
  val (text, description) = remember(date, timestampTick, context) {
    DateUtils.getBriefRelativeTimeSpanString(context, Locale.getDefault(), date)
  }

  Text(
    text = text,
    style = MaterialTheme.typography.bodyMedium,
    fontWeight = if (isRead) FontWeight.Normal else FontWeight.Medium,
    color = if (isRead) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
    maxLines = 1,
    modifier = Modifier.semantics { contentDescription = description }
  )
}

/**
 * The summary of the chat's newest message, always two lines tall so that rows line up.
 */
@Composable
private fun ThreadSnippet(snippet: ChatListSnippet, modifier: Modifier = Modifier) {
  val thumbnailUri = snippet.thumbnailUri
  var isThumbnailLoaded by remember(thumbnailUri) { mutableStateOf(false) }
  var hasThumbnailFailed by remember(thumbnailUri) { mutableStateOf(false) }
  val showThumbnail = thumbnailUri != null && isThumbnailLoaded && !hasThumbnailFailed && snippet.thumbnailText != null

  if (thumbnailUri != null && !isThumbnailLoaded) {
    GlideImage(
      model = DecryptableUri(thumbnailUri),
      scaleType = GlideImageScaleType.CENTER_CROP,
      onLoadCompleted = { isThumbnailLoaded = true },
      onLoadFailed = { hasThumbnailFailed = true },
      modifier = Modifier
        .size(1.dp)
        .alpha(0f)
    )
  }

  val inlineContent = remember(thumbnailUri, showThumbnail) {
    if (thumbnailUri == null || !showThumbnail) {
      emptyMap()
    } else {
      mapOf(
        THUMBNAIL_INLINE_ID to InlineTextContent(Placeholder(width = 16.sp, height = 16.sp, placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter)) {
          GlideImage(
            model = DecryptableUri(thumbnailUri),
            scaleType = GlideImageScaleType.CENTER_CROP,
            modifier = Modifier
              .fillMaxSize()
              .clip(RoundedCornerShape(2.dp))
              .drawWithContent {
                drawContent()
                drawRect(ThumbnailOverlay)
              }
          )
        }
      )
    }
  }

  val prefix = if (snippet.glyph == null && snippet.sender == null && !showThumbnail) {
    null
  } else {
    SignalSymbols.buildSignalSymbolAnnotatedString(glyphStart = snippet.glyph) {
      if (snippet.sender != null) {
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
          append(snippet.sender)
          append(": ")
        }
      }

      if (showThumbnail) {
        appendInlineContent(THUMBNAIL_INLINE_ID, "\uFFFD")
      }
    }
  }

  val tint = if (ThemeUtil.isDarkTheme(LocalContext.current)) snippet.darkTint else snippet.lightTint

  StyledText(
    text = if (showThumbnail) snippet.thumbnailText ?: snippet.text else snippet.text,
    style = MaterialTheme.typography.bodyMedium,
    color = if (tint != 0) Color(tint) else MaterialTheme.colorScheme.onSurfaceVariant,
    minLines = 2,
    maxLines = 2,
    overflow = TextOverflow.Ellipsis,
    prefix = prefix,
    inlineContent = inlineContent,
    revealSpoilersOnTap = false,
    modifier = modifier.testTag(ChatListTestTags.THREAD_SNIPPET)
  )
}

/**
 * What sits under the date: how far an outgoing message has got, and what is unread.
 */
@Composable
private fun ThreadStatus(row: ChatListRow.Thread, modifier: Modifier = Modifier) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = modifier
  ) {
    DeliveryStatusIcon(status = row.deliveryStatus)

    if (row.showUnreadMention) {
      Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
          .padding(start = 12.dp)
          .background(color = MaterialTheme.colorScheme.primary, shape = UnreadPillShape)
          .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
          .padding(3.dp)
          .testTag(ChatListTestTags.UNREAD_MENTION)
      ) {
        Icon(
          imageVector = ImageVector.vectorResource(R.drawable.ic_at_12),
          contentDescription = stringResource(R.string.ChatListScreen__unread_mention),
          tint = MaterialTheme.colorScheme.onPrimary,
          modifier = Modifier.size(12.dp)
        )
      }
    }

    if (row.showUnreadCount) {
      UnreadIndicator(unreadCount = row.unreadCount, modifier = Modifier.padding(start = 6.dp))
    }

    if (row.isArchived) {
      Text(
        text = stringResource(R.string.conversation_list_item_view__archived),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.surface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
          .weight(1f, fill = false)
          .padding(start = 12.dp)
          .background(color = MaterialTheme.colorScheme.onSurfaceVariant, shape = RoundedCornerShape(10.dp))
          .padding(horizontal = 8.dp, vertical = 1.dp)
          .testTag(ChatListTestTags.ARCHIVED_CHIP)
      )
    }
  }
}

@Composable
private fun DeliveryStatusIcon(status: ChatListRow.DeliveryStatus) {
  val (icon, description) = when (status) {
    ChatListRow.DeliveryStatus.NONE -> return
    ChatListRow.DeliveryStatus.PENDING -> R.drawable.symbol_messagestatus_sending_24 to R.string.ChatListScreen__pending
    ChatListRow.DeliveryStatus.SENT -> R.drawable.symbol_messagestatus_sent_24 to R.string.ChatListScreen__sent
    ChatListRow.DeliveryStatus.DELIVERED -> R.drawable.symbol_messagestatus_delivered_24 to R.string.conversation_item_sent__delivered_description
    ChatListRow.DeliveryStatus.READ -> R.drawable.symbol_messagestatus_read_24 to R.string.conversation_item_sent__message_read
  }

  val rotation = if (status == ChatListRow.DeliveryStatus.PENDING) {
    val transition = rememberInfiniteTransition(label = "sending")
    transition.animateFloat(
      initialValue = 0f,
      targetValue = 360f,
      animationSpec = infiniteRepeatable(tween(durationMillis = 1500, easing = LinearEasing)),
      label = "sending-rotation"
    )
  } else {
    null
  }

  Icon(
    imageVector = ImageVector.vectorResource(icon),
    contentDescription = stringResource(description),
    tint = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier
      .graphicsLayer { rotationZ = rotation?.value ?: 0f }
      .testTag(ChatListTestTags.DELIVERY_STATUS)
  )
}

/**
 * The number of unread messages, or an empty marker when the chat was marked unread by hand.
 */
@Composable
private fun UnreadIndicator(unreadCount: Int, modifier: Modifier = Modifier) {
  Box(
    contentAlignment = Alignment.Center,
    modifier = modifier
      .background(color = MaterialTheme.colorScheme.primary, shape = UnreadPillShape)
      .defaultMinSize(minWidth = 18.dp)
      .padding(horizontal = 6.dp, vertical = 2.dp)
      .testTag(ChatListTestTags.UNREAD_COUNT)
  ) {
    Text(
      text = if (unreadCount > 0) unreadCount.toString() else " ",
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.background,
      maxLines = 1
    )
  }
}

/**
 * Three dots that swell and fade one after another while someone is typing.
 */
@Composable
private fun TypingIndicator(modifier: Modifier = Modifier) {
  val transition = rememberInfiniteTransition(label = "typing")
  val timeInCycle = transition.animateFloat(
    initialValue = 0f,
    targetValue = TYPING_CYCLE_MS,
    animationSpec = infiniteRepeatable(tween(durationMillis = TYPING_CYCLE_MS.toInt(), easing = LinearEasing)),
    label = "typing-cycle"
  )
  val color = MaterialTheme.colorScheme.onSurfaceVariant

  Row(modifier = modifier) {
    repeat(3) { dot ->
      Box(
        modifier = Modifier
          .padding(2.dp)
          .size(10.dp)
          .graphicsLayer {
            val emphasis = typingDotEmphasis(timeInCycle.value, startMs = dot * TYPING_DOT_STAGGER_MS)
            alpha = TYPING_MIN_ALPHA + (1 - TYPING_MIN_ALPHA) * emphasis
            scaleX = TYPING_MIN_SCALE + (1 - TYPING_MIN_SCALE) * emphasis
            scaleY = scaleX
          }
          .background(color = color, shape = CircleShape)
      )
    }
  }
}

/** How far through its swell a typing dot is, from 0 at rest to 1 at its peak. */
private fun typingDotEmphasis(timeInCycleMs: Float, startMs: Float): Float {
  val half = TYPING_DOT_MS / 2
  val elapsed = timeInCycleMs - startMs
  return when {
    elapsed < 0 || elapsed > TYPING_DOT_MS -> 0f
    elapsed < half -> elapsed / half
    else -> 1 - (elapsed - half) / half
  }
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun ReadPreview() {
  RowPreview(previewRow())
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun UnreadPreview() {
  RowPreview(previewRow(isRead = false, unreadCount = 3, showUnreadCount = true))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun ManyUnreadPreview() {
  RowPreview(previewRow(isRead = false, unreadCount = 1234, showUnreadCount = true))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun MarkedUnreadPreview() {
  RowPreview(previewRow(isRead = false, showUnreadCount = true))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun UnreadMentionPreview() {
  RowPreview(
    previewRow(
      title = "Parker Family",
      snippet = ChatListSnippet(text = StyledString("@Peter are you bringing dessert?"), sender = "May"),
      isRead = false,
      unreadCount = 4,
      showUnreadCount = true,
      showUnreadMention = true
    )
  )
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun OnlyUnreadMentionPreview() {
  RowPreview(
    previewRow(
      title = "Parker Family",
      snippet = ChatListSnippet(text = StyledString("@Peter are you bringing dessert?"), sender = "May"),
      isRead = false,
      unreadCount = 1,
      showUnreadMention = true
    )
  )
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun GroupMessagePreview() {
  RowPreview(previewRow(title = "Parker Family", snippet = ChatListSnippet(text = StyledString("Dinner on Sunday? I can bring dessert."), sender = "May")))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun OwnGroupMessagePreview() {
  RowPreview(
    previewRow(
      title = "Parker Family",
      snippet = ChatListSnippet(text = StyledString("I'll be there"), sender = "You"),
      deliveryStatus = ChatListRow.DeliveryStatus.DELIVERED
    )
  )
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun StyledMessagePreview() {
  RowPreview(
    previewRow(
      snippet = ChatListSnippet(
        text = StyledString(
          text = "Bold, italic, struck, mono and a secret that stays hidden.",
          styles = listOf(
            StyleRange(0, 4, StyleRange.Style.BOLD),
            StyleRange(6, 12, StyleRange.Style.ITALIC),
            StyleRange(14, 20, StyleRange.Style.STRIKETHROUGH),
            StyleRange(22, 26, StyleRange.Style.MONOSPACE),
            StyleRange(33, 39, StyleRange.Style.SPOILER)
          )
        )
      )
    )
  )
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun MediaPreview() {
  RowPreview(previewRow(snippet = ChatListSnippet(text = StyledString("\uD83D\uDCF7 Photo"), thumbnailUri = Uri.EMPTY, thumbnailText = StyledString(" Photo"))))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun TintedUpdatePreview() {
  RowPreview(
    previewRow(
      title = "Parker Family",
      snippet = previewUpdate("Missed video call", SignalSymbols.Glyph.VIDEO_CAMERA).copy(lightTint = 0xFFC13215.toInt(), darkTint = 0xFFFF6E5C.toInt())
    )
  )
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun MissedCallPreview() {
  RowPreview(previewRow(snippet = previewUpdate("Missed voice call", SignalSymbols.Glyph.PHONE), isRead = false, unreadCount = 1, showUnreadCount = true))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun GroupUpdatePreview() {
  RowPreview(previewRow(title = "Parker Family", snippet = previewUpdate("May added Miles Morales and 2 others to the group.", SignalSymbols.Glyph.GROUP)))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun DraftPreview() {
  RowPreview(previewRow(snippet = previewUpdate("Draft: I was thinking we could")))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun MessageRequestPreview() {
  RowPreview(previewRow(snippet = previewUpdate("Message request"), isRead = false, unreadCount = 1, showUnreadCount = true))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun NoSnippetPreview() {
  RowPreview(previewRow(snippet = ChatListSnippet()))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun NoteToSelfPreview() {
  RowPreview(previewRow(isSelf = true, isVerified = true, snippet = ChatListSnippet(text = StyledString("Groceries: eggs, flour, butter")), deliveryStatus = ChatListRow.DeliveryStatus.READ))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun SendingPreview() {
  RowPreview(previewRow(deliveryStatus = ChatListRow.DeliveryStatus.PENDING))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun SentPreview() {
  RowPreview(previewRow(deliveryStatus = ChatListRow.DeliveryStatus.SENT))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun DeliveredPreview() {
  RowPreview(previewRow(deliveryStatus = ChatListRow.DeliveryStatus.DELIVERED))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun ReadByRecipientPreview() {
  RowPreview(previewRow(deliveryStatus = ChatListRow.DeliveryStatus.READ))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun SendFailedPreview() {
  RowPreview(previewRow(hasFailedAlert = true))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun SelectingPreview() {
  RowPreview(previewRow(), isSelecting = true)
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun SelectedPreview() {
  RowPreview(previewRow(), isSelecting = true, isSelected = true)
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun MenuOpenPreview() {
  RowPreview(previewRow(), menuActions = ChatListMenus.contextMenu(previewRow(), isAllChatsFolder = true, isIncognitoEnabled = false))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun ActivePreview() {
  RowPreview(previewRow(), isActive = true)
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun TypingPreview() {
  RowPreview(previewRow(), isTyping = true)
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun PinnedPreview() {
  RowPreview(previewRow(showPin = true))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun MutedPreview() {
  RowPreview(previewRow(isMuted = true))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun VerifiedPreview() {
  RowPreview(previewRow(title = "Signal", isVerified = true, snippet = ChatListSnippet(text = StyledString("What's new in this release"))))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun ArchivedPreview() {
  RowPreview(previewRow(isArchived = true))
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun EverythingAtOncePreview() {
  RowPreview(
    previewRow(
      title = "Weekend hiking crew and assorted friends from the climbing gym",
      snippet = ChatListSnippet(
        text = StyledString("Does anyone have a spare headlamp I could borrow for the overnight trip? Mine finally gave out on the last one."),
        sender = "Bartholomew"
      ),
      isRead = false,
      unreadCount = 1234,
      showUnreadCount = true,
      showUnreadMention = true,
      isMuted = true,
      isVerified = true,
      showPin = true,
      isArchived = true
    )
  )
}

@PreviewWrapper(SignalPreviewWrapper::class)
@DayNightPreviews
@Composable
private fun OldDatePreview() {
  RowPreview(previewRow(date = 1_500_000_000_000L))
}

@Composable
private fun RowPreview(
  row: ChatListRow.Thread,
  isTyping: Boolean = false,
  isActive: Boolean = false,
  isSelecting: Boolean = false,
  isSelected: Boolean = false,
  menuActions: List<ChatListMenuAction>? = null
) {
  Box(modifier = Modifier.background(MaterialTheme.colorScheme.background)) {
    ChatListThreadRow(
      row = row,
      isTyping = isTyping,
      isActive = isActive,
      isSelecting = isSelecting,
      isSelected = isSelected,
      menuActions = menuActions,
      timestampTick = 0,
      onEvent = {}
    )
  }
}

private fun previewUpdate(text: String, glyph: SignalSymbols.Glyph? = null): ChatListSnippet {
  return ChatListSnippet(text = StyledString(text, styles = listOf(StyleRange(0, text.length, StyleRange.Style.ITALIC))), glyph = glyph)
}

private fun previewRow(
  title: String = "Miles Morales",
  snippet: ChatListSnippet = ChatListSnippet(text = StyledString("On my way. Should be there in about ten minutes.")),
  isSelf: Boolean = false,
  date: Long = System.currentTimeMillis() - 3_600_000L,
  isRead: Boolean = true,
  unreadCount: Int = 0,
  showUnreadCount: Boolean = false,
  showUnreadMention: Boolean = false,
  deliveryStatus: ChatListRow.DeliveryStatus = ChatListRow.DeliveryStatus.NONE,
  hasFailedAlert: Boolean = false,
  isMuted: Boolean = false,
  isVerified: Boolean = false,
  showPin: Boolean = false,
  isArchived: Boolean = false
): ChatListRow.Thread {
  return ChatListRow.Thread(
    threadId = 1,
    recipientId = RecipientId.from(1),
    title = title,
    isSelf = isSelf,
    isPushGroup = false,
    snippet = snippet,
    date = date,
    isRead = isRead,
    unreadCount = unreadCount,
    distributionType = 0,
    showUnreadCount = showUnreadCount,
    showUnreadMention = showUnreadMention,
    deliveryStatus = deliveryStatus,
    hasFailedAlert = hasFailedAlert,
    isMuted = isMuted,
    isVerified = isVerified,
    showPin = showPin,
    isArchived = isArchived
  )
}
