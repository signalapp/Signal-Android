/*
 * Copyright 2025 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.main

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.DropdownMenus
import org.signal.core.ui.compose.IconButtons
import org.signal.core.ui.compose.Previews
import org.signal.core.ui.compose.SignalIcons
import org.signal.core.ui.compose.TextFields
import org.signal.core.ui.compose.Tooltips
import org.signal.core.ui.compose.circularReveal
import org.signal.core.ui.compose.statusBarsCompat
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.avatar.AvatarImage
import org.thoughtcrime.securesms.calls.log.CallLogFilter
import org.thoughtcrime.securesms.components.compose.ActionModeTopBar
import org.thoughtcrime.securesms.components.settings.app.subscription.BadgeImageSmall
import org.thoughtcrime.securesms.conversationlist.model.ConversationFilter
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.rememberRecipientField
import org.signal.core.ui.R as CoreUiR

interface MainToolbarCallback {
  fun onNewGroupClick()
  fun onClearPassphraseClick()
  fun onMarkReadClick()
  fun onFilterUnreadChatsClick()
  fun onClearUnreadChatsFilterClick()
  fun onOpenArchiveClick()
  fun onSettingsClick()
  fun onDonateClick()
  fun onNotificationProfileClick()
  fun onProxyClick()
  fun onSearchClick()
  fun onClearCallHistoryClick()
  fun onFilterMissedCallsClick()
  fun onClearCallFilterClick()
  fun onStoryPrivacyClick()
  fun onStoryArchiveClick()
  fun onCloseSearchClick()
  fun onCloseArchiveClick()
  fun onCloseActionModeClick()
  fun onSearchQueryUpdated(query: String)
  fun onSearchFilterClick()
  fun onStarredMessagesClick()
  fun onNotificationProfileTooltipDismissed()

  object Empty : MainToolbarCallback {
    override fun onNewGroupClick() = Unit
    override fun onClearPassphraseClick() = Unit
    override fun onMarkReadClick() = Unit
    override fun onFilterUnreadChatsClick() = Unit
    override fun onClearUnreadChatsFilterClick() = Unit
    override fun onOpenArchiveClick() = Unit
    override fun onSettingsClick() = Unit
    override fun onDonateClick() = Unit
    override fun onNotificationProfileClick() = Unit
    override fun onProxyClick() = Unit
    override fun onSearchClick() = Unit
    override fun onClearCallHistoryClick() = Unit
    override fun onFilterMissedCallsClick() = Unit
    override fun onClearCallFilterClick() = Unit
    override fun onStoryPrivacyClick() = Unit
    override fun onStoryArchiveClick() = Unit
    override fun onCloseSearchClick() = Unit
    override fun onCloseArchiveClick() = Unit
    override fun onCloseActionModeClick() = Unit
    override fun onSearchQueryUpdated(query: String) = Unit
    override fun onSearchFilterClick() = Unit
    override fun onStarredMessagesClick() = Unit
    override fun onNotificationProfileTooltipDismissed() = Unit
  }
}

enum class MainToolbarMode(val crossFadeKey: CrossFadeKey) {
  ACTION_MODE(CrossFadeKey.ACTION_MODE),
  FULL(CrossFadeKey.FULL),
  BASIC(CrossFadeKey.BASIC),
  SEARCH(CrossFadeKey.FULL);

  /**
   * Since FULL and SEARCH share the same cross-fade target, we use a shared
   * cross-fade key between them.
   */
  enum class CrossFadeKey {
    ACTION_MODE,
    FULL,
    BASIC
  }

  /**
   * The search bar is inset from the start edge of the list pane, so the pane it sits in has to be too.
   */
  val listPaddingStart: Dp
    get() = if (this == SEARCH) 24.dp else 0.dp
}

data class MainToolbarState(
  val toolbarColor: Color? = null,
  val scrollTint: ScrollTint? = null,
  val self: Recipient = Recipient.UNKNOWN,
  val mode: MainToolbarMode = MainToolbarMode.FULL,
  val destination: MainListRoute = MainListRoute.Chats,
  val chatFilter: ConversationFilter = ConversationFilter.OFF,
  val callFilter: CallLogFilter = CallLogFilter.ALL,
  val hasUnreadPayments: Boolean = false,
  val hasFailedBackups: Boolean = false,
  val isOutOfRemoteStorageSpace: Boolean = false,
  val hasEnabledNotificationProfile: Boolean = false,
  val showNotificationProfilesTooltip: Boolean = false,
  val hasPassphrase: Boolean = false,
  val proxyState: ProxyState = ProxyState.NONE,
  @StringRes val searchHint: Int = R.string.SearchToolbar_search,
  val searchQuery: String = "",
  val hasActiveSearchFilter: Boolean = false,
  val actionModeCount: Int = 0
) {
  /** The toolbar's colour: the scroll tint's while a list pane is sharing one, which keeps the two in step. */
  val barColor: Color?
    get() = scrollTint?.barColor ?: toolbarColor

  enum class ProxyState(@DrawableRes val icon: Int) {
    NONE(-1),
    CONNECTING(R.drawable.ic_proxy_connecting_24),
    CONNECTED(R.drawable.ic_proxy_connected_24),
    FAILED(R.drawable.ic_proxy_failed_24)
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainToolbar(
  state: MainToolbarState,
  callback: MainToolbarCallback
) {
  Crossfade(
    targetState = state.mode.crossFadeKey
  ) { targetState ->
    when (targetState) {
      MainToolbarMode.CrossFadeKey.FULL -> Box {
        var revealOffset by remember { mutableStateOf(Offset.Zero) }

        var toolbarWidthPx by remember { mutableIntStateOf(0) }

        Box(modifier = Modifier.onSizeChanged { toolbarWidthPx = it.width }) {
          PrimaryToolbar(
            state = state,
            callback = callback,
            enabled = state.mode != MainToolbarMode.SEARCH
          ) {
            revealOffset = Offset(if (toolbarWidthPx > 0) it / toolbarWidthPx else 0f, 0.5f)
          }

          AnimatedVisibility(
            visible = state.mode == MainToolbarMode.SEARCH,
            enter = EnterTransition.None,
            exit = ExitTransition.None
          ) {
            val visibility = transition.animateFloat(
              transitionSpec = { tween(durationMillis = 400, easing = LinearOutSlowInEasing) },
              label = "Visibility"
            ) { state ->
              if (state == EnterExitState.Visible) 1f else 0f
            }

            SearchToolbar(
              state = state,
              callback = callback,
              modifier = Modifier
                .windowInsetsPadding(WindowInsets.statusBarsCompat)
                .circularReveal(visibility, revealOffset)
            )
          }
        }
      }

      MainToolbarMode.CrossFadeKey.BASIC -> ArchiveToolbar(state, callback)
      MainToolbarMode.CrossFadeKey.ACTION_MODE -> ActionModeToolbar(state, callback)
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActionModeToolbar(
  state: MainToolbarState,
  callback: MainToolbarCallback
) {
  ActionModeTopBar(
    title = pluralStringResource(R.plurals.ConversationListFragment_s_selected, state.actionModeCount, state.actionModeCount),
    onCloseClick = callback::onCloseActionModeClick,
    toolbarColor = state.barColor
  )
}

@Composable
private fun SearchToolbar(
  state: MainToolbarState,
  callback: MainToolbarCallback,
  modifier: Modifier = Modifier
) {
  val focusRequester = remember { FocusRequester() }

  CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
    TextFields.TextField(
      value = state.searchQuery,
      onValueChange = callback::onSearchQueryUpdated,
      leadingIcon = {
        IconButtons.IconButton(
          onClick = callback::onCloseSearchClick
        ) {
          Icon(
            imageVector = SignalIcons.ArrowStart.imageVector,
            contentDescription = stringResource(R.string.MainToolbar__close_search_content_description)
          )
        }
      },
      trailingIcon = {
        Row {
          if (SignalStore.labs.betterSearch) {
            Box(contentAlignment = Alignment.TopEnd) {
              IconButtons.IconButton(
                onClick = callback::onSearchFilterClick
              ) {
                Icon(
                  imageVector = ImageVector.vectorResource(R.drawable.symbol_filter_24),
                  contentDescription = stringResource(R.string.MainToolbar__search_filter_content_description)
                )
              }
              if (state.hasActiveSearchFilter) {
                Box(
                  modifier = Modifier
                    .padding(top = 8.dp, end = 8.dp)
                    .size(8.dp)
                    .background(color = MaterialTheme.colorScheme.primary, shape = CircleShape)
                )
              }
            }
          }
          if (state.searchQuery.isNotEmpty()) {
            IconButtons.IconButton(
              onClick = {
                callback.onSearchQueryUpdated("")
              }
            ) {
              Icon(
                imageVector = ImageVector.vectorResource(R.drawable.ic_x_20),
                contentDescription = stringResource(R.string.MainToolbar__clear_search_content_description)
              )
            }
          }
        }
      },
      contentPadding = PaddingValues(0.dp),
      colors = TextFieldDefaults.colors(
        focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent,
        disabledIndicatorColor = Color.Transparent,
        errorIndicatorColor = Color.Transparent,
        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
        disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
        errorContainerColor = MaterialTheme.colorScheme.surfaceVariant
      ),
      textStyle = MaterialTheme.typography.bodyLarge,
      shape = RoundedCornerShape(50),
      singleLine = true,
      placeholder = {
        Text(text = stringResource(state.searchHint))
      },
      modifier = modifier
        .background(color = state.barColor ?: MaterialTheme.colorScheme.surface)
        .height(dimensionResource(R.dimen.signal_m3_toolbar_height))
        .padding(horizontal = 16.dp, vertical = 10.dp)
        .fillMaxWidth()
        .focusRequester(focusRequester)
    )
  }

  LaunchedEffect(state.mode) {
    if (state.mode == MainToolbarMode.SEARCH) {
      focusRequester.requestFocus()
    } else {
      focusRequester.freeFocus()
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArchiveToolbar(
  state: MainToolbarState,
  callback: MainToolbarCallback
) {
  TopAppBar(
    colors = TopAppBarDefaults.topAppBarColors(
      containerColor = state.barColor ?: MaterialTheme.colorScheme.surface
    ),
    navigationIcon = {
      IconButtons.IconButton(onClick = {
        callback.onCloseArchiveClick()
      }) {
        Icon(
          imageVector = SignalIcons.ArrowStart.imageVector,
          contentDescription = stringResource(R.string.CallScreenTopBar__go_back)
        )
      }
    },
    title = {
      Text(text = stringResource(R.string.AndroidManifest_archived_conversations))
    }
  )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PrimaryToolbar(
  state: MainToolbarState,
  callback: MainToolbarCallback,
  enabled: Boolean = true,
  onSearchButtonPositioned: (Float) -> Unit
) {
  TopAppBar(
    colors = TopAppBarDefaults.topAppBarColors(
      containerColor = state.barColor ?: MaterialTheme.colorScheme.surface
    ),
    navigationIcon = {
      val contentDescription = stringResource(R.string.conversation_list_settings_shortcut)
      Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
          .padding(start = 20.dp, end = 16.dp)
          .size(48.dp)
      ) {
        AvatarImage(
          recipient = state.self,
          modifier = Modifier
            .clip(CircleShape)
            .size(28.dp),
          contentDescription = contentDescription
        )

        val interactionSource = remember { MutableInteractionSource() }
        Box(
          modifier = Modifier
            .fillMaxSize()
            .clickable(
              enabled = enabled,
              onClick = callback::onSettingsClick,
              interactionSource = interactionSource,
              indication = ripple(radius = 14.dp)
            )
            .semantics {
              this.contentDescription = contentDescription
            }
        )

        val badge by rememberRecipientField(state.self) { featuredBadge }

        BadgeImageSmall(
          badge = badge,
          modifier = Modifier
            .padding(start = 14.dp, top = 16.dp)
            .size(16.dp)
        )

        HeadsUpIndicator(
          state = state,
          modifier = Modifier.padding(start = 20.dp, bottom = 20.dp)
        )
      }
    },
    title = {
      Text(
        text = stringResource(R.string.app_name)
      )
    },
    actions = {
      NotificationProfileAction(state, callback)
      ProxyAction(state, callback)

      if (state.destination == MainListRoute.Stories && SignalStore.labs.storyArchive) {
        IconButtons.IconButton(
          onClick = callback::onStoryArchiveClick
        ) {
          Icon(
            imageVector = ImageVector.vectorResource(R.drawable.symbol_story_archive_24),
            contentDescription = stringResource(R.string.StoryArchive__story_archive)
          )
        }
      }

      IconButtons.IconButton(
        onClick = callback::onSearchClick,
        modifier = Modifier.onPlaced {
          onSearchButtonPositioned(it.positionInWindow().x + (it.size.width / 2f))
        }
      ) {
        Icon(
          imageVector = SignalIcons.Search.imageVector,
          contentDescription = stringResource(R.string.conversation_list_search_description)
        )
      }

      val controller = remember { DropdownMenus.MenuController() }
      val dismiss = remember(controller) { { controller.hide() } }

      TooltipOverflowButton(
        onOverflowClick = { controller.show() },
        isTooltipVisible = state.showNotificationProfilesTooltip,
        onDismiss = { callback.onNotificationProfileTooltipDismissed() }
      )

      DropdownMenus.Menu(
        controller = controller
      ) {
        when (state.destination) {
          MainListRoute.Archive -> Unit
          MainListRoute.Chats -> ChatDropdownItems(state, callback, dismiss)
          MainListRoute.Calls -> CallDropdownItems(state.callFilter, callback, dismiss)
          MainListRoute.Stories -> StoryDropDownItems(callback, dismiss)
        }
      }
    }
  )
}

@Composable
private fun TooltipOverflowButton(
  onOverflowClick: () -> Unit,
  onDismiss: () -> Unit,
  isTooltipVisible: Boolean
) {
  Tooltips.Popup(
    onDismiss = onDismiss,
    isTooltipVisible = isTooltipVisible,
    position = Tooltips.Position.Below,
    tooltipContent = {
      Text(text = stringResource(R.string.ConversationListFragment__turn_your_notification_profile_on_or_off_here))
    },
    anchorContent = {
      IconButtons.IconButton(
        onClick = onOverflowClick
      ) {
        Icon(
          imageVector = ImageVector.vectorResource(R.drawable.symbol_more_vertical),
          contentDescription = stringResource(R.string.MainToolbar__more_options_content_description)
        )
      }
    }
  )
}

@Composable
private fun NotificationProfileAction(
  state: MainToolbarState,
  callback: MainToolbarCallback
) {
  if (state.hasEnabledNotificationProfile) {
    IconButtons.IconButton(
      onClick = callback::onNotificationProfileClick
    ) {
      // TODO [alex] - Add proper icon (cannot utilize layer-list)
      Image(
        painter = painterResource(R.drawable.ic_moon_24),
        contentDescription = stringResource(R.string.MainToolbar__notification_profile_content_description)
      )
    }
  }
}

@Composable
private fun ProxyAction(
  state: MainToolbarState,
  callback: MainToolbarCallback
) {
  if (state.proxyState != MainToolbarState.ProxyState.NONE) {
    IconButtons.IconButton(
      onClick = callback::onProxyClick
    ) {
      Image(
        imageVector = ImageVector.vectorResource(state.proxyState.icon),
        contentDescription = stringResource(R.string.MainToolbar__proxy_content_description)
      )
    }
  }
}

@Composable
private fun HeadsUpIndicator(state: MainToolbarState, modifier: Modifier = Modifier) {
  if (!state.hasUnreadPayments && !state.hasFailedBackups && !state.isOutOfRemoteStorageSpace) {
    return
  }

  val color = when {
    state.isOutOfRemoteStorageSpace -> Color.Transparent
    state.hasFailedBackups -> Color(0xFFFFCC00)
    else -> MaterialTheme.colorScheme.primary
  }

  Box(
    modifier = modifier
      .size(13.dp)
      .background(color = color, shape = CircleShape)
  ) {
    if (state.isOutOfRemoteStorageSpace) {
      Icon(
        imageVector = ImageVector.vectorResource(R.drawable.symbol_error_circle_fill_16),
        tint = MaterialTheme.colorScheme.error,
        contentDescription = null
      )
    }
  }
}

@Composable
private fun DonateDropdownItem(callback: MainToolbarCallback, onOptionSelected: () -> Unit) {
  DropdownMenus.Item(
    leadingIconResId = R.drawable.symbol_heart_24,
    text = {
      Text(
        text = stringResource(R.string.MainToolbar__donate)
      )
    },
    onClick = {
      callback.onDonateClick()
      onOptionSelected()
    }
  )
}

@Composable
private fun StoryDropDownItems(callback: MainToolbarCallback, onOptionSelected: () -> Unit) {
  DropdownMenus.Item(
    leadingIconResId = CoreUiR.drawable.symbol_lock_24,
    text = {
      Text(
        text = stringResource(R.string.StoriesLandingFragment__story_privacy)
      )
    },
    onClick = {
      callback.onStoryPrivacyClick()
      onOptionSelected()
    }
  )

  DonateDropdownItem(callback, onOptionSelected)
}

@Composable
private fun CallDropdownItems(callFilter: CallLogFilter, callback: MainToolbarCallback, onOptionSelected: () -> Unit) {
  DropdownMenus.Item(
    leadingIconResId = R.drawable.symbol_x_circle_24,
    text = {
      Text(
        text = stringResource(R.string.CallLogFragment__clear_call_history)
      )
    },
    onClick = {
      callback.onClearCallHistoryClick()
      onOptionSelected()
    }
  )

  if (callFilter == CallLogFilter.ALL) {
    DropdownMenus.Item(
      leadingIconResId = R.drawable.symbol_filter_24,
      text = {
        Text(
          text = stringResource(R.string.CallLogFragment__filter_missed_calls)
        )
      },
      onClick = {
        callback.onFilterMissedCallsClick()
        onOptionSelected()
      }
    )
  } else {
    DropdownMenus.Item(
      leadingIconResId = R.drawable.symbol_filter_24,
      text = {
        Text(
          text = stringResource(R.string.CallLogFragment__clear_filter)
        )
      },
      onClick = {
        callback.onClearCallFilterClick()
        onOptionSelected()
      }
    )
  }

  DropdownMenus.Item(
    leadingIconResId = R.drawable.symbol_bell_sleep_24,
    text = {
      Text(
        text = stringResource(R.string.ConversationListFragment__notification_profile)
      )
    },
    onClick = {
      callback.onNotificationProfileClick()
      onOptionSelected()
    }
  )

  DonateDropdownItem(callback, onOptionSelected)

  DropdownMenus.Item(
    leadingIconResId = CoreUiR.drawable.symbol_settings_android_24,
    text = {
      Text(
        text = stringResource(R.string.text_secure_normal__menu_settings)
      )
    },
    onClick = {
      callback.onSettingsClick()
      onOptionSelected()
    }
  )
}

@Composable
private fun ChatDropdownItems(state: MainToolbarState, callback: MainToolbarCallback, onOptionSelected: () -> Unit) {
  DropdownMenus.Item(
    leadingIconResId = R.drawable.symbol_group_24,
    text = {
      Text(
        text = stringResource(R.string.text_secure_normal__menu_new_group)
      )
    },
    onClick = {
      callback.onNewGroupClick()
      onOptionSelected()
    }
  )

  if (state.hasPassphrase) {
    DropdownMenus.Item(
      leadingIconResId = CoreUiR.drawable.symbol_lock_24,
      text = {
        Text(
          text = stringResource(R.string.text_secure_normal__menu_clear_passphrase)
        )
      },
      onClick = {
        callback.onClearPassphraseClick()
        onOptionSelected()
      }
    )
  }

  DropdownMenus.Item(
    leadingIconResId = R.drawable.symbol_chat_check,
    text = {
      Text(
        text = stringResource(R.string.text_secure_normal__mark_all_as_read)
      )
    },
    onClick = {
      callback.onMarkReadClick()
      onOptionSelected()
    }
  )

  if (state.chatFilter == ConversationFilter.OFF) {
    DropdownMenus.Item(
      leadingIconResId = R.drawable.symbol_filter_24,
      text = {
        Text(
          text = stringResource(R.string.text_secure_normal__filter_unread_chats)
        )
      },
      onClick = {
        callback.onFilterUnreadChatsClick()
        onOptionSelected()
      }
    )
  } else {
    DropdownMenus.Item(
      leadingIconResId = R.drawable.symbol_filter_24,
      text = {
        Text(
          text = stringResource(R.string.text_secure_normal__clear_unread_filter)
        )
      },
      onClick = {
        callback.onClearUnreadChatsFilterClick()
        onOptionSelected()
      }
    )
  }

  DropdownMenus.Item(
    leadingIconResId = R.drawable.symbol_bell_sleep_24,
    text = {
      Text(
        text = stringResource(R.string.ConversationListFragment__notification_profile)
      )
    },
    onClick = {
      callback.onNotificationProfileClick()
      onOptionSelected()
    }
  )

  DropdownMenus.Item(
    leadingIconResId = R.drawable.symbol_archive_24,
    text = {
      Text(
        text = stringResource(R.string.AndroidManifest_archived_conversations)
      )
    },
    onClick = {
      callback.onOpenArchiveClick()
      onOptionSelected()
    }
  )

  if (SignalStore.labs.starredMessages) {
    DropdownMenus.Item(
      leadingIconResId = R.drawable.symbol_star_24,
      text = {
        Text(
          text = stringResource(R.string.text_secure_normal__starred_messages)
        )
      },
      onClick = {
        callback.onStarredMessagesClick()
        onOptionSelected()
      }
    )
  }

  DonateDropdownItem(callback, onOptionSelected)

  DropdownMenus.Item(
    leadingIconResId = CoreUiR.drawable.symbol_settings_android_24,
    text = {
      Text(
        text = stringResource(R.string.text_secure_normal__menu_settings)
      )
    },
    onClick = {
      callback.onSettingsClick()
      onOptionSelected()
    }
  )
}

@DayNightPreviews
@Composable
private fun FullMainToolbarPreview() {
  Previews.Preview {
    var mode by remember { mutableStateOf(MainToolbarMode.FULL) }

    MainToolbar(
      state = MainToolbarState(
        self = Recipient(isResolving = false),
        mode = mode,
        destination = MainListRoute.Chats,
        hasEnabledNotificationProfile = true,
        proxyState = MainToolbarState.ProxyState.CONNECTED,
        hasFailedBackups = true,
        isOutOfRemoteStorageSpace = false
      ),
      callback = object : MainToolbarCallback by MainToolbarCallback.Empty {
        override fun onSearchClick() {
          mode = MainToolbarMode.SEARCH
        }

        override fun onCloseSearchClick() {
          mode = MainToolbarMode.FULL
        }
      }
    )
  }
}

@DayNightPreviews
@Composable
private fun SearchToolbarPreview() {
  Previews.Preview {
    SearchToolbar(
      state = MainToolbarState(
        self = Recipient(isResolving = false, isSelf = true),
        searchQuery = "Test query"
      ),
      callback = MainToolbarCallback.Empty
    )
  }
}

@DayNightPreviews
@Composable
private fun ArchiveToolbarPreview() {
  Previews.Preview {
    ArchiveToolbar(
      state = MainToolbarState(
        self = Recipient(isResolving = false)
      ),
      callback = MainToolbarCallback.Empty
    )
  }
}

@DayNightPreviews
@Composable
private fun TooltipOverflowButtonPreview() {
  Previews.Preview {
    TooltipOverflowButton(
      onOverflowClick = {},
      onDismiss = {},
      isTooltipVisible = true
    )
  }
}
