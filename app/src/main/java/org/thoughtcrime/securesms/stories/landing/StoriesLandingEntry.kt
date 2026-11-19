/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.stories.landing

import android.view.View
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.core.app.ActivityOptionsCompat
import androidx.core.view.ViewCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.reactive.asFlow
import kotlinx.coroutines.rx3.asFlow
import kotlinx.coroutines.rx3.await
import org.signal.core.ui.compose.CollectActions
import org.thoughtcrime.securesms.MainNavigator
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.banner.BannerManager
import org.thoughtcrime.securesms.banner.banners.DeprecatedBuildBanner
import org.thoughtcrime.securesms.banner.banners.UnauthorizedBanner
import org.thoughtcrime.securesms.components.snackbars.SnackbarState
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.conversation.mutiselect.forward.MultiselectForwardFragment
import org.thoughtcrime.securesms.conversation.mutiselect.forward.MultiselectForwardFragmentArgs
import org.thoughtcrime.securesms.main.MainDetailRoute
import org.thoughtcrime.securesms.main.MainListRoute
import org.thoughtcrime.securesms.main.MainNavigationEvents
import org.thoughtcrime.securesms.main.MainNavigationViewModel
import org.thoughtcrime.securesms.main.MainSnackbarHostKey
import org.thoughtcrime.securesms.main.MainToolbarViewModel
import org.thoughtcrime.securesms.main.TintMainToolbarOnScroll
import org.thoughtcrime.securesms.safety.SafetyNumberBottomSheet
import org.thoughtcrime.securesms.stories.dialogs.StoryContextMenu
import org.thoughtcrime.securesms.stories.viewer.StoryViewerActivity

private const val LIST_SMOOTH_SCROLL_TO_TOP_THRESHOLD = 25

/**
 * The stories tab's list pane: [StoriesLandingScreen] wired to its view model and to the main screen's toolbar,
 * tab bar, banners and navigation.
 */
@Composable
fun StoriesLandingEntry(modifier: Modifier = Modifier) {
  val activity = LocalActivity.current as FragmentActivity
  val viewModel: StoriesLandingViewModel = viewModel(viewModelStoreOwner = activity) { StoriesLandingViewModel() }
  val mainNavigationViewModel: MainNavigationViewModel = viewModel(viewModelStoreOwner = activity) { error("Should already be created.") }
  val mainToolbarViewModel: MainToolbarViewModel = viewModel(viewModelStoreOwner = activity)

  val state by viewModel.state.collectAsStateWithLifecycle()
  val listState = rememberLazyListState()
  val view = LocalView.current
  val scope = rememberCoroutineScope()
  val storyHiddenMessage = stringResource(R.string.StoriesLandingFragment__story_hidden)
  val bannerManager = remember(activity) { BannerManager(banners = listOf(DeprecatedBuildBanner(), UnauthorizedBanner(activity))) }

  LifecycleResumeEffect(viewModel) {
    viewModel.onEvent(StoriesLandingEvent.ScreenResumed)
    onPauseOrDispose { }
  }

  CollectActions(viewModel.actions) { action ->
    handleAction(action, activity, view, scope, mainNavigationViewModel, storyHiddenMessage)
  }

  LaunchedEffect(state.isLoaded) {
    if (state.isLoaded) {
      (activity as? MainNavigator.NavigatorProvider)?.onFirstRender()
    }
  }

  LaunchedEffect(mainToolbarViewModel) {
    mainToolbarViewModel.getSearchEventsFlowable().asFlow().collect {
      when (it) {
        MainToolbarViewModel.Event.Search.Close -> viewModel.onEvent(StoriesLandingEvent.SearchQueryChanged(""))
        MainToolbarViewModel.Event.Search.Open -> mainToolbarViewModel.setSearchHint(R.string.SearchToolbar_search)
        is MainToolbarViewModel.Event.Search.Query -> viewModel.onEvent(StoriesLandingEvent.SearchQueryChanged(it.query.trim()))
      }
    }
  }

  TintMainToolbarOnScroll(listState, mainToolbarViewModel)
  ScrollToTopOnTabReselect(listState, mainNavigationViewModel)

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background)
  ) {
    bannerManager.Banner()

    StoriesLandingScreen(
      state = state,
      onEvent = viewModel::onEvent,
      listState = listState
    )
  }
}

@Composable
private fun ScrollToTopOnTabReselect(listState: LazyListState, mainNavigationViewModel: MainNavigationViewModel) {
  LaunchedEffect(listState, mainNavigationViewModel) {
    mainNavigationViewModel.tabClickEventsObservable
      .asFlow()
      .filter { it == MainListRoute.Stories }
      .collect {
        if (listState.firstVisibleItemIndex <= LIST_SMOOTH_SCROLL_TO_TOP_THRESHOLD) {
          listState.animateScrollToItem(0)
        } else {
          listState.scrollToItem(0)
        }
      }
  }
}

private fun handleAction(
  action: StoriesLandingAction,
  activity: FragmentActivity,
  view: View,
  scope: CoroutineScope,
  mainNavigationViewModel: MainNavigationViewModel,
  storyHiddenMessage: String
) {
  when (action) {
    is StoriesLandingAction.OpenStoryViewer -> {
      val preview: View? = view.findViewWithTag(storyPreviewViewTag(action.recipientId))
      val options = preview?.let {
        ActivityOptionsCompat.makeSceneTransitionAnimation(activity, it, ViewCompat.getTransitionName(it) ?: "").toBundle()
      }

      activity.startActivity(StoryViewerActivity.createIntent(activity, action.args), options)
    }
    StoriesLandingAction.OpenMyStories -> {
      mainNavigationViewModel.onEvent(MainNavigationEvents.GoToDetail(MainDetailRoute.Stories.MyStories))
    }
    StoriesLandingAction.OpenStoryCapture -> {
      mainNavigationViewModel.onEvent(MainNavigationEvents.GoToCameraFirstStoryCapture)
    }
    is StoriesLandingAction.OpenConversation -> {
      scope.launch {
        val intent = ConversationIntents.createBuilder(activity, action.recipientId, -1L).await().build()
        activity.startActivity(intent)
      }
    }
    is StoriesLandingAction.ShowSafetyNumberChange -> {
      SafetyNumberBottomSheet
        .forOutgoingMessageRecord(activity, action.record)
        .show(activity.supportFragmentManager)
    }
    is StoriesLandingAction.ForwardStory -> {
      MultiselectForwardFragmentArgs.create(activity, action.message.multiselectCollection.toSet()) { args ->
        MultiselectForwardFragment.showBottomSheet(activity.supportFragmentManager, args)
      }
    }
    is StoriesLandingAction.ShareStory -> {
      StoryContextMenu.share(activity, action.record)
    }
    is StoriesLandingAction.DeleteStory -> {
      scope.launch { StoryContextMenu.delete(activity, action.record).await() }
    }
    is StoriesLandingAction.SaveStory -> {
      scope.launch { StoryContextMenu.save(activity, action.record) }
    }
    StoriesLandingAction.ShowStoryHidden -> {
      mainNavigationViewModel.snackbarRegistry.emit(
        SnackbarState(
          message = storyHiddenMessage,
          hostKey = MainSnackbarHostKey.MainChrome
        )
      )
    }
  }
}
