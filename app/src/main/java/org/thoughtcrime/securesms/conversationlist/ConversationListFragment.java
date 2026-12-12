/*
 * Copyright (C) 2015 Open Whisper Systems
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package org.thoughtcrime.securesms.conversationlist;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.ColorInt;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.compose.ui.platform.ComposeView;
import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.LinearSmoothScroller;
import androidx.recyclerview.widget.RecyclerView;

import com.airbnb.lottie.SimpleColorFilter;
import com.bumptech.glide.Glide;
import com.google.android.material.animation.ArgbEvaluatorCompat;
import com.google.android.material.appbar.AppBarLayout;
import com.google.android.material.appbar.CollapsingToolbarLayout;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.signal.core.models.recipients.RecipientId;
import org.signal.core.ui.BottomSheetUtil;
import org.signal.core.ui.WindowSizeClassExtensionsKt;
import org.signal.core.ui.compose.Snackbars;
import org.signal.core.ui.view.Stub;
import org.signal.core.util.AppForegroundObserver;
import org.signal.core.util.DimensionUnit;
import org.signal.core.util.ServiceUtil;
import org.signal.core.util.Stopwatch;
import org.signal.core.util.concurrent.LifecycleDisposable;
import org.signal.core.util.concurrent.RxExtensions;
import org.signal.core.util.concurrent.SignalExecutors;
import org.signal.core.util.concurrent.SimpleTask;
import org.signal.core.util.eventbus.EventBus;
import org.signal.core.util.eventbus.ThreadMode;
import org.signal.core.util.logging.Log;
import org.signal.remoteconfig.RemoteConfig;
import org.signal.remoteconfig.SelectionLimits;
import org.thoughtcrime.securesms.MainFragment;
import org.thoughtcrime.securesms.MainNavigator;
import org.thoughtcrime.securesms.MuteDialog;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.backup.ArchiveUploadProgress;
import org.thoughtcrime.securesms.backup.RestoreState;
import org.thoughtcrime.securesms.backup.v2.ArchiveRestoreProgress;
import org.thoughtcrime.securesms.backup.v2.ArchiveRestoreProgressState;
import org.thoughtcrime.securesms.backup.v2.ui.BackupAlert;
import org.thoughtcrime.securesms.backup.v2.ui.BackupAlertBottomSheet;
import org.thoughtcrime.securesms.backup.v2.ui.BackupAlertDelegate;
import org.signal.core.models.badges.Badge;
import org.thoughtcrime.securesms.badges.self.expired.ExpiredOneTimeBadgeBottomSheetDialogFragment;
import org.thoughtcrime.securesms.badges.self.expired.MonthlyDonationCanceledBottomSheetDialogFragment;
import org.thoughtcrime.securesms.banner.Banner;
import org.thoughtcrime.securesms.banner.BannerManager;
import org.thoughtcrime.securesms.banner.banners.ArchiveRestoreStatusBanner;
import org.thoughtcrime.securesms.banner.banners.ArchiveUploadStatusBanner;
import org.thoughtcrime.securesms.banner.banners.CdsPermanentErrorBanner;
import org.thoughtcrime.securesms.banner.banners.CdsTemporaryErrorBanner;
import org.thoughtcrime.securesms.banner.banners.DeprecatedBuildBanner;
import org.thoughtcrime.securesms.banner.banners.DeprecatedSdkBanner;
import org.thoughtcrime.securesms.banner.banners.DozeBanner;
import org.thoughtcrime.securesms.banner.banners.LanguagePackReadyBanner;
import org.thoughtcrime.securesms.banner.banners.OutdatedBuildBanner;
import org.thoughtcrime.securesms.banner.banners.ServiceOutageBanner;
import org.thoughtcrime.securesms.banner.banners.UnauthorizedBanner;
import org.thoughtcrime.securesms.banner.banners.UsernameOutOfSyncBanner;
import org.thoughtcrime.securesms.components.RatingManager;
import org.thoughtcrime.securesms.components.SignalProgressDialog;
import org.thoughtcrime.securesms.components.menu.ActionItem;
import org.thoughtcrime.securesms.components.menu.SignalBottomActionBar;
import org.thoughtcrime.securesms.components.menu.SignalContextMenu;
import org.thoughtcrime.securesms.components.settings.app.AppSettingsActivity;
import org.thoughtcrime.securesms.components.settings.app.chats.folders.ChatFolderRecord;
import org.thoughtcrime.securesms.components.settings.app.subscription.completed.InAppPaymentsBottomSheetDelegate;
import org.thoughtcrime.securesms.components.settings.app.subscription.errors.UnexpectedSubscriptionCancellation;
import org.thoughtcrime.securesms.components.snackbars.SnackbarState;
import org.thoughtcrime.securesms.components.spoiler.SpoilerAnnotation;
import org.thoughtcrime.securesms.components.voice.VoiceNoteMediaControllerOwner;
import org.thoughtcrime.securesms.components.voice.VoiceNotePlayerView;
import org.thoughtcrime.securesms.contacts.ContactSelectionDisplayMode;
import org.thoughtcrime.securesms.contacts.paged.ContactSearchAdapter;
import org.thoughtcrime.securesms.contacts.paged.ContactSearchConfiguration;
import org.thoughtcrime.securesms.contacts.paged.ContactSearchData;
import org.thoughtcrime.securesms.contacts.paged.ContactSearchKey;
import org.thoughtcrime.securesms.contacts.paged.ContactSearchPagedDataSourceRepository;
import org.thoughtcrime.securesms.contacts.paged.ContactSearchRepository;
import org.thoughtcrime.securesms.contacts.paged.ContactSearchState;
import org.thoughtcrime.securesms.contacts.paged.ContactSearchViewModel;
import org.thoughtcrime.securesms.contacts.paged.ContactSearchViewModelKt;
import org.thoughtcrime.securesms.contacts.selection.ContactSelectionArguments;
import org.thoughtcrime.securesms.conversation.ConversationUpdateTick;
import org.thoughtcrime.securesms.conversationlist.chatfilter.ConversationFilterRequest;
import org.thoughtcrime.securesms.conversationlist.chatfilter.ConversationFilterSource;
import org.thoughtcrime.securesms.conversationlist.chatfilter.ConversationListFilterPullView;
import org.thoughtcrime.securesms.conversationlist.chatfilter.FilterLerp;
import org.thoughtcrime.securesms.conversationlist.model.Conversation;
import org.thoughtcrime.securesms.conversationlist.model.ConversationFilter;
import org.thoughtcrime.securesms.database.MessageTable.MarkedMessageInfo;
import org.thoughtcrime.securesms.database.SignalDatabase;
import org.thoughtcrime.securesms.database.ThreadTable;
import org.thoughtcrime.securesms.database.model.ThreadWithRecipient;
import org.thoughtcrime.securesms.dependencies.AppDependencies;
import org.thoughtcrime.securesms.jobs.RefreshOwnProfileJob;
import org.thoughtcrime.securesms.keyvalue.AccountValues;
import org.thoughtcrime.securesms.keyvalue.SignalStore;
import org.thoughtcrime.securesms.main.MainListRoute;
import org.thoughtcrime.securesms.main.MainNavigationEvents;
import org.thoughtcrime.securesms.main.MainNavigationViewModel;
import org.thoughtcrime.securesms.main.MainSnackbarHostKey;
import org.thoughtcrime.securesms.main.MainToolbarMode;
import org.thoughtcrime.securesms.main.MainToolbarViewModel;
import org.thoughtcrime.securesms.main.Material3OnScrollHelperBinder;
import org.thoughtcrime.securesms.megaphone.Megaphones;
import org.thoughtcrime.securesms.notifications.MarkReadReceiver;
import org.thoughtcrime.securesms.profiles.manage.username.UsernameEditFragment;
import org.thoughtcrime.securesms.ratelimit.RecaptchaProofBottomSheetFragment;
import org.thoughtcrime.securesms.recipients.Recipient;
import org.thoughtcrime.securesms.search.MessageResult;
import org.thoughtcrime.securesms.search.SearchFilter;
import org.thoughtcrime.securesms.search.SearchFilterBottomSheet;
import org.thoughtcrime.securesms.search.SearchRepository;
import org.thoughtcrime.securesms.sms.MessageSender;
import org.thoughtcrime.securesms.util.AppStartup;
import org.thoughtcrime.securesms.util.CachedInflater;
import org.thoughtcrime.securesms.util.ConversationUtil;
import org.thoughtcrime.securesms.util.SignalLocalMetrics;
import org.thoughtcrime.securesms.util.SignalProxyUtil;
import org.thoughtcrime.securesms.util.SnapToTopDataObserver;
import org.signal.core.ui.util.ViewUtil;
import org.thoughtcrime.securesms.util.adapter.mapping.PagingMappingAdapter;
import org.thoughtcrime.securesms.verify.SelfVerificationFailureSheet;
import org.whispersystems.signalservice.api.websocket.WebSocketConnectionState;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import kotlin.Unit;

import static org.signal.core.ui.WindowSizeClassExtensionsKt.getWindowSizeClass;
import static org.signal.core.ui.WindowSizeClassExtensionsKt.isSplitPane;


public class ConversationListFragment extends MainFragment implements ConversationListAdapter.OnConversationClickListener,
                                                                      ClearFilterViewHolder.OnClearFilterClickListener,
                                                                      ChatFolderAdapter.Callbacks,
                                                                      ConversationListAdapter.EmptyFolderViewHolder.OnFolderSettingsClickListener
{
  public static final short MESSAGE_REQUESTS_REQUEST_CODE_CREATE_NAME = 32562;
  public static final short SMS_ROLE_REQUEST_CODE                     = 32563;

  private static final int LIST_SMOOTH_SCROLL_TO_TOP_THRESHOLD = 25;

  private static final String TAG = Log.tag(ConversationListFragment.class);

  private static final long SEARCH_LOADING_SHOW_DELAY_MS = 150L;

  private static final int MAX_CHATS_ABOVE_FOLD             = 7;
  private static final int MAX_CONTACTS_ABOVE_FOLD          = 5;
  private static final int MAX_GROUP_MEMBERSHIPS_ABOVE_FOLD = 5;
  private View                                   coordinator;
  private RecyclerView                           chatFolderList;
  private RecyclerView                           list;
  private Stub<View>                             searchLoading;
  private boolean                                searchInProgress;
  private Stub<ComposeView>                      bannerView;
  private ConversationListFilterPullView         pullView;
  private AppBarLayout                           pullViewAppBarLayout;
  private ConversationListViewModel              viewModel;
  private RecyclerView.Adapter                   activeAdapter;
  private ConversationListAdapter                defaultAdapter;
  private PagingMappingAdapter<ContactSearchKey> searchAdapter;
  private final Runnable                         showSearchLoadingRunnable = () -> {
    if (searchLoading != null && searchInProgress && activeAdapter == searchAdapter) {
      searchLoading.setVisibility(View.VISIBLE);
    }
  };
  private SnapToTopDataObserver                  snapToTopDataObserver;
  private Drawable                               archiveDrawable;
  private AppForegroundObserver.Listener         appForegroundObserver;
  private VoiceNoteMediaControllerOwner          mediaControllerOwner;
  private Stub<FrameLayout>                      voiceNotePlayerViewStub;
  private VoiceNotePlayerView                    voiceNotePlayerView;
  private SignalBottomActionBar                  bottomActionBar;
  private SignalContextMenu                      activeContextMenu;
  private LifecycleDisposable                    lifecycleDisposable;
  private ChatFolderAdapter                      chatFolderAdapter;
  private RecyclerView.SmoothScroller            smoothScroller;

  protected ConversationListArchiveItemDecoration archiveDecoration;
  protected ConversationListItemAnimator          itemAnimator;
  private   Stopwatch                             startupStopwatch;
  private   ContactSearchViewModel                contactSearchViewModel;
  private   MainToolbarViewModel                  mainToolbarViewModel;
  private   ChatListBackHandler                   chatListBackHandler;

  private   SearchFilter                   activeSearchFilter = SearchFilter.EMPTY;
  private   ActivityResultLauncher<Intent> searchFilterContactPickerLauncher;

  private static final String EXTRA_FILTER_START_DATE = "filter_start_date";
  private static final String EXTRA_FILTER_END_DATE   = "filter_end_date";
  private static final String EXTRA_FILTER_AUTHOR_ID  = "filter_author_id";

  private BannerManager bannerManager;
  private SignalProgressDialog progressDialog;

  protected MainNavigationViewModel mainNavigationViewModel;

  public static ConversationListFragment newInstance() {
    return new ConversationListFragment();
  }

  @Override
  public void onAttach(@NonNull Context context) {
    super.onAttach(context);

    if (context instanceof VoiceNoteMediaControllerOwner) {
      mediaControllerOwner = (VoiceNoteMediaControllerOwner) context;
    } else {
      throw new ClassCastException("Expected context to be a Listener");
    }
  }

  @Override
  public void onCreate(Bundle icicle) {
    super.onCreate(icicle);
    startupStopwatch        = new Stopwatch("startup");
    mainToolbarViewModel    = new ViewModelProvider(requireActivity()).get(MainToolbarViewModel.class);
    mainNavigationViewModel = new ViewModelProvider(requireActivity(), new MainNavigationViewModel.Factory()).get(MainNavigationViewModel.class);

    searchFilterContactPickerLauncher = registerForActivityResult(
        new ActivityResultContracts.StartActivityForResult(),
        result -> {
          Intent launchIntent = result.getData();
          long   startDate    = launchIntent != null ? launchIntent.getLongExtra(EXTRA_FILTER_START_DATE, -1) : -1;
          long   endDate      = launchIntent != null ? launchIntent.getLongExtra(EXTRA_FILTER_END_DATE, -1) : -1;
          String authorStr    = launchIntent != null ? launchIntent.getStringExtra(EXTRA_FILTER_AUTHOR_ID) : null;

          RecipientId selectedAuthor = authorStr != null ? RecipientId.from(Long.parseLong(authorStr)) : null;
          if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
            List<RecipientId> recipients = result.getData().getParcelableArrayListExtra(
                org.thoughtcrime.securesms.search.SingleContactSelectionActivity.KEY_SELECTED_RECIPIENT
            );
            if (recipients != null && !recipients.isEmpty()) {
              selectedAuthor = recipients.get(0);
            }
          }

          SearchFilterBottomSheet.show(
              getParentFragmentManager(),
              startDate != -1 ? startDate : null,
              endDate != -1 ? endDate : null,
              selectedAuthor
          );
        }
    );
  }

  @Override
  public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle bundle) {
    return inflater.inflate(R.layout.conversation_list_fragment, container, false);
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
    getViewLifecycleOwner().getLifecycle().addObserver(new InAppPaymentsBottomSheetDelegate(getParentFragmentManager(), getViewLifecycleOwner()));
    BackupAlertDelegate.delegate(getParentFragmentManager(), getViewLifecycleOwner().getLifecycle());

    lifecycleDisposable = new LifecycleDisposable();
    lifecycleDisposable.bindTo(getViewLifecycleOwner());

    chatFolderList          = view.findViewById(R.id.chat_folder_list);
    list                    = view.findViewById(R.id.list);
    searchLoading           = new Stub<>(view.findViewById(R.id.search_loading));
    bottomActionBar         = view.findViewById(R.id.conversation_list_bottom_action_bar);
    bannerView              = new Stub<>(view.findViewById(R.id.banner_compose_view));
    voiceNotePlayerViewStub = new Stub<>(view.findViewById(R.id.voice_note_player));
    pullView                = view.findViewById(R.id.pull_view);
    pullViewAppBarLayout    = view.findViewById(R.id.recycler_coordinator_app_bar);

    contactSearchViewModel = new ViewModelProvider(this, new ContactSearchViewModel.Factory(
        SelectionLimits.NO_LIMITS,
        false,
        new ContactSearchRepository(),
        false,
        new ConversationListSearchAdapter.ChatFilterRepository(),
        new SearchRepository(requireContext().getString(R.string.note_to_self)),
        new ContactSearchPagedDataSourceRepository(requireContext(), requireContext().getString(R.string.note_to_self)),
        Collections.emptySet(),
        true
    )).get(ContactSearchViewModel.class);

    searchAdapter = new ConversationListSearchAdapter(
        requireContext(),
        Collections.emptySet(),
        new ContactSearchAdapter.DisplayOptions(false, ContactSearchAdapter.DisplaySecondaryInformation.NEVER, false, false),
        new ContactSearchClickCallbacks(),
        new ContactSearchAdapter.LongClickCallbacksAdapter(),
        new ContactSearchAdapter.StoryContextMenuCallbacks() {
          @Override public void onOpenStorySettings(@NonNull ContactSearchData.Story story) {}
          @Override public void onRemoveGroupStory(@NonNull ContactSearchData.Story story, boolean isSelected) {}
          @Override public void onDeletePrivateStory(@NonNull ContactSearchData.Story story, boolean isSelected) {}
        },
        ContactSearchAdapter.EmptyCallButtonClickCallbacks.INSTANCE,
        getViewLifecycleOwner(),
        Glide.with(this)
    );

    ContactSearchViewModelKt.bindAdapterToLifecycle(contactSearchViewModel, getViewLifecycleOwner(), searchAdapter, this::mapSearchStateToConfiguration);
    ContactSearchViewModelKt.bindSearchInProgressToLifecycle(contactSearchViewModel, getViewLifecycleOwner(), inProgress -> {
      searchInProgress = inProgress;
      updateSearchLoadingVisibility();
      return Unit.INSTANCE;
    });

    initializeSearchFilterListener();

    if (WindowSizeClassExtensionsKt.isHeightCompact(getWindowSizeClass(getResources()))) {
      ViewUtil.setBottomMargin(bottomActionBar, ViewUtil.getNavigationBarHeight(bottomActionBar));
    }

    CollapsingToolbarLayout collapsingToolbarLayout = view.findViewById(R.id.collapsing_toolbar);
    int                     openHeight              = (int) DimensionUnit.DP.toPixels(FilterLerp.FILTER_OPEN_HEIGHT);

    pullView.setOnFilterStateChanged((state, source) -> {
      switch (state) {
        case CLOSING:
          viewModel.setFiltered(false, source);
          mainToolbarViewModel.setChatFilter(ConversationFilter.OFF);
          break;
        case OPENING:
          ViewUtil.setMinimumHeight(collapsingToolbarLayout, openHeight);
          viewModel.setFiltered(true, source);
          mainToolbarViewModel.setChatFilter(ConversationFilter.UNREAD);
          break;
        case OPEN_APEX:
          if (source == ConversationFilterSource.DRAG) {
            SignalStore.uiHints().incrementNeverDisplayPullToFilterTip();
          }
          break;
        case CLOSE_APEX:
          ViewUtil.setMinimumHeight(collapsingToolbarLayout, 0);
          break;
      }
    });

    pullView.setOnCloseClicked(this::onClearFilterClick);

    ConversationFilterBehavior conversationFilterBehavior = Objects.requireNonNull((ConversationFilterBehavior) ((CoordinatorLayout.LayoutParams) pullViewAppBarLayout.getLayoutParams()).getBehavior());
    conversationFilterBehavior.setCallback(new ConversationFilterBehavior.Callback() {
      @Override
      public void onStopNestedScroll() {
        pullView.onUserDragFinished();
      }

      @Override
      public boolean canStartNestedScroll() {
        return !isSearchOpen() || pullView.isCloseable();
      }
    });

    pullViewAppBarLayout.addOnOffsetChangedListener((layout, verticalOffset) -> {
      float progress = 1 - ((float) verticalOffset) / (-layout.getHeight());
      pullView.onUserDrag(progress);
    });

    archiveDecoration = new ConversationListArchiveItemDecoration(new ColorDrawable(getResources().getColor(R.color.conversation_list_archive_background_end)));
    itemAnimator      = new ConversationListItemAnimator();

    chatFolderAdapter = new ChatFolderAdapter(this);
    DefaultItemAnimator chatFolderItemAnimator = getChatFolderItemAnimator();

    chatFolderList.setLayoutManager(new LinearLayoutManager(requireActivity(), LinearLayoutManager.HORIZONTAL, false));
    chatFolderList.setAdapter(chatFolderAdapter);
    chatFolderList.setItemAnimator(chatFolderItemAnimator);

    list.setLayoutManager(new LinearLayoutManager(requireActivity()));
    list.setItemAnimator(itemAnimator);
    list.addItemDecoration(archiveDecoration);
    CachedInflater.from(list.getContext()).cacheUntilLimit(R.layout.conversation_list_item_view, list, 10);

    snapToTopDataObserver = new SnapToTopDataObserver(list);

    new ItemTouchHelper(new SwipeListenerCallback(getResources().getColor(R.color.conversation_list_archive_background_start),
                                                    getResources().getColor(R.color.conversation_list_archive_background_end))).attachToRecyclerView(list);

    initializeViewModel();
    initializeListAdapters();
    initializeTypingObserver();
    initializeVoiceNotePlayer();
    initializeBanners();
    maybeScheduleRefreshProfileJob();
    ConversationListFragmentExtensionsKt.listenToEventBusWhileResumed(
        this,
        mainNavigationViewModel.getDetailLocation(),
        () -> EventBus.getDefault().subscribeSticky(MessageSender.MessageSentEvent.class, ThreadMode.MAIN, this::onMessageSent)
    );

    String query = contactSearchViewModel.getQuery().getValue();
    if (query != null) {
      onSearchQueryUpdated(query);
    }

    if (SignalStore.account().isRegistered() &&
        SignalStore.registration().isRegistrationComplete() &&
        !SignalStore.account().isUnauthorizedReceived() &&
        SignalStore.settings().getAutomaticVerificationEnabled() &&
        SignalStore.misc().getHasKeyTransparencyFailure() &&
        !SignalStore.misc().getHasSeenKeyTransparencyFailure()) {
      SelfVerificationFailureSheet.show(getParentFragmentManager());
    }

    RatingManager.showRatingDialogIfNecessary(requireContext());

    chatListBackHandler = new ChatListBackHandler(false);
    requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(), chatListBackHandler);

    lifecycleDisposable.bindTo(getViewLifecycleOwner());
    lifecycleDisposable.add(mainNavigationViewModel.getTabClickEventsObservable().filter(tab -> tab == MainListRoute.Chats)
                                                   .subscribe(unused -> {
                                                     Log.d(TAG, "Scroll to top please");
                                                     LinearLayoutManager layoutManager            = (LinearLayoutManager) list.getLayoutManager();
                                                     int                 firstVisibleItemPosition = layoutManager.findFirstVisibleItemPosition();
                                                     if (firstVisibleItemPosition <= LIST_SMOOTH_SCROLL_TO_TOP_THRESHOLD) {
                                                       list.smoothScrollToPosition(0);
                                                     } else {
                                                       list.scrollToPosition(0);
                                                     }
                                                   }));

    if (isSplitPane(getResources())) {
      lifecycleDisposable.add(mainNavigationViewModel.getObservableActiveRecipientId()
                                                     .subscribeOn(AndroidSchedulers.mainThread())
                                                     .subscribe(id -> defaultAdapter.setActiveRecipientId(id.orElse(null))));
    } else {
      defaultAdapter.setActiveRecipientId(null);
    }

    requireCallback().bindScrollHelper(list, getViewLifecycleOwner(), chatFolderList, color -> {
      for (int i = 0; i < chatFolderList.getChildCount(); i++) {
        View child = chatFolderList.getChildAt(i);
        if (child != null && child.isSelected()) {
          child.setBackgroundTintList(ColorStateList.valueOf(color));
        }
      }
      return Unit.INSTANCE;
    });

    smoothScroller = new LinearSmoothScroller(requireContext()) {
      @Override
      protected int calculateTimeForScrolling(int dx) {
        return 150;
      }
    };
  }

  private @NonNull DefaultItemAnimator getChatFolderItemAnimator() {
    int                 duration = 150;
    DefaultItemAnimator animator = new DefaultItemAnimator();
    animator.setAddDuration(duration);
    animator.setMoveDuration(duration);
    animator.setRemoveDuration(duration);
    animator.setChangeDuration(duration);
    return animator;
  }

  @Override
  public void onDestroyView() {
    if (activeContextMenu != null) {
      activeContextMenu.dismiss();
      activeContextMenu = null;
    }

    coordinator             = null;
    list                    = null;
    bottomActionBar         = null;
    voiceNotePlayerViewStub = null;
    snapToTopDataObserver   = null;
    itemAnimator            = null;

    activeAdapter  = null;
    defaultAdapter = null;
    searchAdapter  = null;

    if (searchLoading != null) {
      requireView().removeCallbacks(showSearchLoadingRunnable);
      searchLoading = null;
    }

    dismissProgressDialog();

    super.onDestroyView();
  }

  @Override
  public void onResume() {
    super.onResume();

    initializeSearchListener();
    initializeFilterListener();
    SpoilerAnnotation.resetRevealedSpoilers();

    if (mainToolbarViewModel.getState().getValue().getMode() != MainToolbarMode.SEARCH && list.getAdapter() != defaultAdapter) {
      setAdapter(defaultAdapter);
    }

    SignalProxyUtil.startListeningToWebsocket();

    if (SignalStore.rateLimit().needsRecaptcha()) {
      Log.i(TAG, "Recaptcha required.");
      RecaptchaProofBottomSheetFragment.show(getChildFragmentManager());
    }

    Badge                              expiredBadge                       = SignalStore.inAppPayments().getExpiredBadge();
    String                             subscriptionCancellationReason     = SignalStore.inAppPayments().getUnexpectedSubscriptionCancelationReason();
    UnexpectedSubscriptionCancellation unexpectedSubscriptionCancellation = UnexpectedSubscriptionCancellation.fromStatus(subscriptionCancellationReason);
    long                               subscriptionFailureTimestamp       = SignalStore.inAppPayments().getUnexpectedSubscriptionCancelationTimestamp();
    long                               subscriptionFailureWatermark       = SignalStore.inAppPayments().getUnexpectedSubscriptionCancelationWatermark();
    boolean                            isWatermarkPriorToTimestamp        = subscriptionFailureWatermark < subscriptionFailureTimestamp;

    if (unexpectedSubscriptionCancellation != null &&
        !SignalStore.inAppPayments().isDonationSubscriptionManuallyCancelled() &&
        SignalStore.inAppPayments().showCantProcessDialog() &&
        isWatermarkPriorToTimestamp)
    {
      Log.w(TAG, "Displaying bottom sheet for unexpected cancellation: " + unexpectedSubscriptionCancellation, true);
      MonthlyDonationCanceledBottomSheetDialogFragment.show(getChildFragmentManager());
      SignalStore.inAppPayments().setUnexpectedSubscriptionCancelationWatermark(subscriptionFailureTimestamp);
    } else if (unexpectedSubscriptionCancellation != null && SignalStore.inAppPayments().isDonationSubscriptionManuallyCancelled()) {
      Log.w(TAG, "Unexpected cancellation detected but not displaying dialog because user manually cancelled their subscription: " + unexpectedSubscriptionCancellation, true);
      SignalStore.inAppPayments().setUnexpectedSubscriptionCancelationWatermark(subscriptionFailureTimestamp);
    } else if (unexpectedSubscriptionCancellation != null && !SignalStore.inAppPayments().showCantProcessDialog()) {
      Log.w(TAG, "Unexpected cancellation detected but not displaying dialog because user has silenced it.", true);
      SignalStore.inAppPayments().setUnexpectedSubscriptionCancelationWatermark(subscriptionFailureTimestamp);
    }

    if (expiredBadge != null && expiredBadge.isBoost()) {
      SignalStore.inAppPayments().setExpiredBadge(null);

      Log.w(TAG, "Displaying bottom sheet for an expired badge", true);
      ExpiredOneTimeBadgeBottomSheetDialogFragment.show(expiredBadge, getParentFragmentManager());
    }

    if (this.bannerManager != null) {
      this.bannerManager.updateContent(bannerView.get());
    }
  }

  @Override
  public void onStart() {
    super.onStart();
    AppForegroundObserver.addListener(appForegroundObserver);
  }

  @Override
  public void onStop() {
    super.onStop();
    AppForegroundObserver.removeListener(appForegroundObserver);
  }

  @Override
  public void onConfigurationChanged(@NonNull Configuration newConfig) {
    super.onConfigurationChanged(newConfig);
  }

  private ContactSearchConfiguration mapSearchStateToConfiguration(@NonNull ContactSearchState state) {
    if (TextUtils.isEmpty(state.getQuery())) {
      return ContactSearchConfiguration.build(b -> Unit.INSTANCE);
    } else {
      return ContactSearchConfiguration.build(builder -> {
        ConversationFilterRequest conversationFilterRequest = state.getConversationFilterRequest();
        boolean                   unreadOnly                = conversationFilterRequest != null && conversationFilterRequest.getFilter() == ConversationFilter.UNREAD;

        builder.setQuery(state.getQuery());
        builder.setSearchFilter(state.getSearchFilter());
        builder.addSection(new ContactSearchConfiguration.Section.Chats(
            unreadOnly,
            true,
            new ContactSearchConfiguration.ExpandConfig(
                state.getExpandedSections().contains(ContactSearchConfiguration.SectionKey.CHATS),
                (a) -> MAX_CHATS_ABOVE_FOLD
            )
        ));

        if (!unreadOnly) {
          builder.addSection(new ContactSearchConfiguration.Section.GroupsWithMembers(
              true,
              new ContactSearchConfiguration.ExpandConfig(
                  state.getExpandedSections().contains(ContactSearchConfiguration.SectionKey.GROUPS_WITH_MEMBERS),
                  (a) -> MAX_GROUP_MEMBERSHIPS_ABOVE_FOLD
              )
          ));

          builder.addSection(new ContactSearchConfiguration.Section.ContactsWithoutThreads(
              true,
              new ContactSearchConfiguration.ExpandConfig(
                  state.getExpandedSections().contains(ContactSearchConfiguration.SectionKey.CONTACTS_WITHOUT_THREADS),
                  (a) -> MAX_CONTACTS_ABOVE_FOLD
              )
          ));

          builder.addSection(new ContactSearchConfiguration.Section.Messages(
              true,
              null
          ));

          builder.withEmptyState(emptyStateBuilder -> {
            emptyStateBuilder.addSection(ContactSearchConfiguration.Section.Empty.INSTANCE);
            return Unit.INSTANCE;
          });
        } else {
          builder.arbitrary(
              conversationFilterRequest.getSource() == ConversationFilterSource.DRAG
              ? ConversationListSearchModels.ChatFilterOptions.WITHOUT_TIP.getCode()
              : ConversationListSearchModels.ChatFilterOptions.WITH_TIP.getCode()
          );
        }

        return Unit.INSTANCE;
      });
    }
  }

  private boolean isSearchOpen() {
    return isSearchVisible() || activeAdapter == searchAdapter;
  }

  private boolean isSearchVisible() {
    return mainToolbarViewModel.getState().getValue().getMode() == MainToolbarMode.SEARCH;
  }

  private void closeSearchIfOpen() {
    if (isSearchOpen()) {
      setAdapter(defaultAdapter);
      mainToolbarViewModel.setToolbarMode(MainToolbarMode.FULL);
      chatListBackHandler.setEnabled(false);
    }
  }

  private void onConversationClicked(@NonNull ThreadWithRecipient threadRecord) {
    hideKeyboard();
    getNavigator().goToConversation(threadRecord.getRecipient().getId(),
                                    threadRecord.getThreadId(),
                                    threadRecord.getDistributionType(),
                                    -1);
  }

  @Override
  public void onShowArchiveClick() {
    if (viewModel.currentSelectedConversations().isEmpty()) {
      mainNavigationViewModel.onEvent(new MainNavigationEvents.GoToList(MainListRoute.Archive));
    }
  }

  private void onContactClicked(@NonNull Recipient contact) {
    SimpleTask.run(getViewLifecycleOwner().getLifecycle(), () -> {
      return SignalDatabase.threads().getThreadIdIfExistsFor(contact.getId());
    }, threadId -> {
      hideKeyboard();
      getNavigator().goToConversation(contact.getId(),
                                      threadId,
                                      ThreadTable.DistributionTypes.DEFAULT,
                                      -1);
    });
  }

  private void onMessageClicked(@NonNull MessageResult message) {
    SimpleTask.run(getViewLifecycleOwner().getLifecycle(), () -> {
      int startingPosition = SignalDatabase.messages().getMessagePositionInConversation(message.getThreadId(), message.getReceivedTimestampMs());
      return Math.max(0, startingPosition);
    }, startingPosition -> {
      hideKeyboard();
      getNavigator().goToConversation(message.getConversationRecipient().getId(),
                                      message.getThreadId(),
                                      ThreadTable.DistributionTypes.DEFAULT,
                                      startingPosition);
    });
  }

  private void hideKeyboard() {
    InputMethodManager imm = ServiceUtil.getInputMethodManager(requireContext());
    imm.hideSoftInputFromWindow(requireView().getWindowToken(), 0);
  }

  private void initializeSearchListener() {
    lifecycleDisposable.add(
        viewModel.getFilterRequestState().subscribe(request -> {
          updateSearchToolbarHint(request);
          contactSearchViewModel.setConversationFilterRequest(request);
        })
    );

    lifecycleDisposable.add(
        mainToolbarViewModel.getSearchEventsFlowable().subscribe(event -> {
          if (event instanceof MainToolbarViewModel.Event.Search.Open) {
            onSearchOpen();
          } if (event instanceof MainToolbarViewModel.Event.Search.Close) {
            onSearchClose();
          } else if (event instanceof MainToolbarViewModel.Event.Search.Query) {
            onSearchQueryUpdated(((MainToolbarViewModel.Event.Search.Query) event).getQuery());
          }
        })
    );
  }

  private void initializeFilterListener() {
    lifecycleDisposable.add(
        mainToolbarViewModel.getChatEventsFlowable().subscribe(event -> {
          if (event instanceof MainToolbarViewModel.Event.Chats.ApplyFilter) {
            handleFilterUnreadChats();
          } else if (event instanceof MainToolbarViewModel.Event.Chats.ClearFilter) {
            onClearFilterClick();
          } else if (event instanceof MainToolbarViewModel.Event.Chats.CloseArchive) {
            mainNavigationViewModel.onEvent(new MainNavigationEvents.GoToList(MainListRoute.Chats));
          }
        })
    );
  }

  private void initializeSearchFilterListener() {
    getParentFragmentManager().setFragmentResultListener(
        SearchFilterBottomSheet.REQUEST_KEY,
        getViewLifecycleOwner(),
        (requestKey, result) -> {
          String action = result.getString(SearchFilterBottomSheet.RESULT_ACTION, "");

          switch (action) {
            case SearchFilterBottomSheet.ACTION_APPLY:
              long   startDate   = result.getLong(SearchFilterBottomSheet.RESULT_START_DATE, -1);
              long   endDate     = result.getLong(SearchFilterBottomSheet.RESULT_END_DATE, -1);
              String authorIdStr = result.getString(SearchFilterBottomSheet.RESULT_AUTHOR_ID);

              activeSearchFilter = new SearchFilter(
                  startDate != -1 ? startDate : null,
                  endDate != -1 ? endDate : null,
                  authorIdStr != null ? RecipientId.from(Long.parseLong(authorIdStr)) : null
              );
              mainToolbarViewModel.setHasActiveSearchFilter(!activeSearchFilter.isEmpty());
              contactSearchViewModel.setSearchFilter(activeSearchFilter);
              break;

            case SearchFilterBottomSheet.ACTION_CLEAR:
              activeSearchFilter = SearchFilter.EMPTY;
              mainToolbarViewModel.setHasActiveSearchFilter(false);
              contactSearchViewModel.setSearchFilter(activeSearchFilter);
              break;

            case SearchFilterBottomSheet.ACTION_SELECT_AUTHOR:
              searchFilterContactPickerLauncher.launch(new Intent(requireContext(), org.thoughtcrime.securesms.search.SingleContactSelectionActivity.class)
                  .putExtra(ContactSelectionArguments.DISPLAY_MODE, ContactSelectionDisplayMode.FLAG_PUSH | ContactSelectionDisplayMode.FLAG_ACTIVE_GROUPS)
                  .putExtra(EXTRA_FILTER_START_DATE, result.getLong(SearchFilterBottomSheet.RESULT_START_DATE, -1))
                  .putExtra(EXTRA_FILTER_END_DATE, result.getLong(SearchFilterBottomSheet.RESULT_END_DATE, -1))
                  .putExtra(EXTRA_FILTER_AUTHOR_ID, result.getString(SearchFilterBottomSheet.RESULT_AUTHOR_ID)));
              break;
          }
        }
    );
  }

  private void updateSearchToolbarHint(@NonNull ConversationFilterRequest conversationFilterRequest) {
    mainToolbarViewModel.setSearchHint(
        conversationFilterRequest.getFilter() == ConversationFilter.OFF ? R.string.SearchToolbar_search : R.string.SearchToolbar_search_unread_chats
    );
  }

  private void initializeVoiceNotePlayer() {
    mediaControllerOwner.getVoiceNoteMediaController().getVoiceNotePlayerViewState().observe(getViewLifecycleOwner(), state -> {
      if (state.isPresent()) {
        requireVoiceNotePlayerView().setState(state.get());
        requireVoiceNotePlayerView().show();
      } else if (voiceNotePlayerViewStub.resolved()) {
        requireVoiceNotePlayerView().hide();
      }
    });
  }

  private void initializeBanners() {
    List<Banner<?>> bannerRepositories = List.of(
        new DeprecatedSdkBanner(),
        new DeprecatedBuildBanner(),
        new UnauthorizedBanner(requireContext()),
        new ServiceOutageBanner(requireContext()),
        new OutdatedBuildBanner(),
        new DozeBanner(requireContext()),
        new CdsTemporaryErrorBanner(getChildFragmentManager()),
        new CdsPermanentErrorBanner(getChildFragmentManager()),
        new UsernameOutOfSyncBanner((usernameSyncState) -> {
          if (usernameSyncState == AccountValues.UsernameSyncState.USERNAME_AND_LINK_CORRUPTED) {
            startActivityForResult(AppSettingsActivity.usernameRecovery(requireContext()), UsernameEditFragment.REQUEST_CODE);
          } else {
            startActivity(AppSettingsActivity.usernameLinkSettings(requireContext()));
          }
          return Unit.INSTANCE;
        }),
        new ArchiveRestoreStatusBanner(new ArchiveRestoreStatusBanner.RestoreProgressBannerListener() {
          @Override
          public void onBannerClick() {
            startActivity(AppSettingsActivity.backupsSettings(requireContext()));
          }

          @Override
          public void onActionClick(@NonNull ArchiveRestoreProgressState data) {
            if (data.getRestoreStatus() == ArchiveRestoreProgressState.RestoreStatus.NOT_ENOUGH_DISK_SPACE) {
              BackupAlertBottomSheet.create(new BackupAlert.DiskFull(data.getRemainingRestoreSize().toUnitString())).show(getParentFragmentManager(), null);
            } else if (data.getRestoreState() == RestoreState.RESTORING_MEDIA && data.getRestoreStatus() == ArchiveRestoreProgressState.RestoreStatus.WAITING_FOR_WIFI) {
              new MaterialAlertDialogBuilder(requireContext())
                  .setTitle(R.string.ResumeRestoreCellular_resume_using_cellular_title)
                  .setMessage(R.string.ResumeRestoreCellular_resume_using_cellular_message)
                  .setNegativeButton(android.R.string.cancel, null)
                  .setPositiveButton(R.string.BackupStatus__resume, (d, w) -> {
                    SignalExecutors.BOUNDED.execute(() -> {
                      SignalStore.backup().setRestoreWithCellular(true);
                      ArchiveRestoreProgress.forceUpdate();
                    });
                  })
                  .show();
            }
          }
        }),
        new ArchiveUploadStatusBanner(new ArchiveUploadStatusBanner.UploadProgressBannerListener() {
          @Override
          public void onBannerClick() {
            startActivity(AppSettingsActivity.remoteBackups(requireContext()));
          }

          @Override
          public void onCancelClicked() {
            new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.CancelBackupDialog_title)
                .setMessage(R.string.CancelBackupDialog_body)
                .setNegativeButton(R.string.CancelBackupDialog_continue_action, null)
                .setPositiveButton(R.string.CancelBackupDialog_cancel_action, (d, w) -> {
                  ArchiveUploadProgress.INSTANCE.cancel();
                })
                .show();
          }
        }),
        new LanguagePackReadyBanner(requireContext())
    );

    this.bannerManager = new BannerManager(bannerRepositories);
    this.bannerManager.updateContent(bannerView.get());
  }

  private void maybeScheduleRefreshProfileJob() {
    switch (SignalStore.account().getUsernameSyncState()) {
      case USERNAME_AND_LINK_CORRUPTED, LINK_CORRUPTED -> AppDependencies.getJobManager().add(new RefreshOwnProfileJob());
      case IN_SYNC -> {}
    }
  }

  private @NonNull VoiceNotePlayerView requireVoiceNotePlayerView() {
    if (voiceNotePlayerView == null) {
      voiceNotePlayerView = voiceNotePlayerViewStub.get().findViewById(R.id.voice_note_player_view);
      voiceNotePlayerView.setListener(new VoiceNotePlayerViewListener());
    }

    return voiceNotePlayerView;
  }


  private void initializeListAdapters() {
    defaultAdapter = new ConversationListAdapter(getViewLifecycleOwner(), Glide.with(this), this, this, this);

    setAdapter(defaultAdapter);

    defaultAdapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
      @Override
      public void onItemRangeInserted(int positionStart, int itemCount) {
        startupStopwatch.split("data-set");
        SignalLocalMetrics.ColdStart.onConversationListDataLoaded();
        defaultAdapter.unregisterAdapterDataObserver(this);
        if (requireActivity() instanceof MainNavigator.NavigatorProvider) {
          ((MainNavigator.NavigatorProvider) requireActivity()).onFirstRender();
        }
        list.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
          @Override
          public void onLayoutChange(View v, int left, int top, int right, int bottom, int oldLeft, int oldTop, int oldRight, int oldBottom) {
            list.removeOnLayoutChangeListener(this);
            list.post(ConversationListFragment.this::onFirstRender);
          }
        });
      }
    });

    ConversationUpdateTick conversationUpdateTick = new ConversationUpdateTick(() -> defaultAdapter.notifyTimestampPayloadUpdate());
    getViewLifecycleOwner().getLifecycle().addObserver(conversationUpdateTick);
  }

  @SuppressWarnings("rawtypes")
  private void setAdapter(@NonNull RecyclerView.Adapter adapter) {
    RecyclerView.Adapter oldAdapter = activeAdapter;

    activeAdapter = adapter;

    if (oldAdapter == activeAdapter) {
      return;
    }

    if (adapter instanceof ConversationListAdapter) {
      ((ConversationListAdapter) adapter).setPagingController(viewModel.getController());
    }

    list.setAdapter(adapter);

    if (adapter == defaultAdapter) {
      defaultAdapter.registerAdapterDataObserver(snapToTopDataObserver);
    } else {
      defaultAdapter.unregisterAdapterDataObserver(snapToTopDataObserver);
    }

    updateSearchLoadingVisibility();
  }

  private void updateSearchLoadingVisibility() {
    if (searchLoading == null) {
      return;
    }

    boolean shouldShow = searchInProgress && activeAdapter == searchAdapter;
    requireView().removeCallbacks(showSearchLoadingRunnable);

    if (shouldShow) {
      if (!searchLoading.isVisible()) {
        requireView().postDelayed(showSearchLoadingRunnable, SEARCH_LOADING_SHOW_DELAY_MS);
      }
    } else {
      searchLoading.setVisibility(View.GONE);
    }
  }

  private void initializeTypingObserver() {
    AppDependencies.getTypingStatusRepository().getTypingThreads().observe(getViewLifecycleOwner(), threadIds -> {
      if (threadIds == null) {
        threadIds = Collections.emptySet();
      }

      defaultAdapter.setTypingThreads(threadIds);
    });
  }

  protected boolean isArchived() {
    return false;
  }

  private void initializeViewModel() {
    Class<? extends ConversationListViewModel> viewModelClass = isArchived() ? ConversationListViewModel.ArchivedConversationListViewModel.class : ConversationListViewModel.UnarchivedConversationListViewModel.class;
    viewModel = new ViewModelProvider(requireActivity(), new ConversationListViewModel.Factory(isArchived())).get(viewModelClass);

    submitLoadedConversationsOnStart();
    RxExtensions.subscribeWhileStarted(viewModel.getConversationsState(), getViewLifecycleOwner(), this::onConversationListChanged);
    RxExtensions.subscribeWhileStarted(viewModel.getHasNoConversations(), getViewLifecycleOwner(), this::updateEmptyState);
    lifecycleDisposable.add(viewModel.getWebSocketState().subscribe(pipeState -> requireCallback().updateProxyStatus(pipeState)));
    lifecycleDisposable.add(viewModel.getChatFolderState().subscribe(this::onChatFoldersChanged));

    if (viewModel.getConversationFilterRequest().getFilter() == ConversationFilter.UNREAD) {
      pullView.openAfterNextLayout();
    }

    appForegroundObserver = new AppForegroundObserver.Listener() {
      @Override
      public void onForeground() {
        viewModel.onVisible();
      }

      @Override
      public void onBackground() {}
    };

    lifecycleDisposable.add(
        viewModel.getSelectedState().subscribe(conversations -> {
          defaultAdapter.setSelectedConversations(conversations);
          if (conversations.isEmpty()) {
            endActionModeIfActive();
          } else {
            startActionModeIfNotActive();
            updateMultiSelectState();
          }
        })
    );
  }

  private void onFirstRender() {
    AppStartup.getInstance().onCriticalRenderEventEnd();
    startupStopwatch.split("first-render");
    startupStopwatch.stop(TAG);
    mediaControllerOwner.getVoiceNoteMediaController().finishPostpone();

    Context context = getContext();
    if (context != null) {
      FrameLayout parent = new FrameLayout(context);
      parent.setLayoutParams(new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));

      CachedInflater.from(context).cacheUntilLimit(R.layout.v2_conversation_item_text_only_incoming, parent, 25);
      CachedInflater.from(context).cacheUntilLimit(R.layout.v2_conversation_item_text_only_outgoing, parent, 25);
      CachedInflater.from(context).cacheUntilLimit(R.layout.conversation_item_received_multimedia, parent, 10);
      CachedInflater.from(context).cacheUntilLimit(R.layout.conversation_item_sent_multimedia, parent, 10);
      CachedInflater.from(context).cacheUntilLimit(R.layout.conversation_item_received_thumbnail, parent, 5);
      CachedInflater.from(context).cacheUntilLimit(R.layout.conversation_item_sent_thumbnail, parent, 5);
      CachedInflater.from(context).cacheUntilLimit(R.layout.conversation_item_thumbnail_thumbnail_view_stub, parent, 10);
      CachedInflater.from(context).cacheUntilLimit(R.layout.conversation_item_received_audio, parent, 3);
      CachedInflater.from(context).cacheUntilLimit(R.layout.conversation_item_sent_audio, parent, 3);
      CachedInflater.from(context).cacheUntilLimit(R.layout.conversation_item_update, parent, 5);
      CachedInflater.from(context).cacheUntilLimit(R.layout.cursor_adapter_header_footer_view, parent, 2);
      CachedInflater.from(context).cacheUntilLimit(R.layout.v2_conversation_fragment, parent, 1);
    }
  }

  /**
   * The subscription delivers through a main thread message, which cannot run until the frame that started this view
   * has finished. Submitting an already loaded list directly lets that same frame draw it.
   */
  private void submitLoadedConversationsOnStart() {
    getViewLifecycleOwner().getLifecycle().addObserver(new DefaultLifecycleObserver() {
      @Override
      public void onStart(@NonNull LifecycleOwner owner) {
        List<Conversation> loaded = viewModel.getCurrentConversations();
        if (!loaded.isEmpty()) {
          onConversationListChanged(loaded);
        }
      }
    });
  }

  private void onConversationListChanged(@NonNull List<Conversation> conversations) {
    LinearLayoutManager layoutManager    = (LinearLayoutManager) list.getLayoutManager();
    int                 firstVisibleItem = layoutManager != null ? layoutManager.findFirstCompletelyVisibleItemPosition() : -1;

    defaultAdapter.submitList(conversations, () -> {
      if (list == null) {
        return;
      }

      if (firstVisibleItem == 0) {
        list.scrollToPosition(0);
      }
      onPostSubmitList(conversations.size());
    });
  }

  private void onChatFoldersChanged(List<ChatFolderMappingModel> folders) {
    chatFolderList.setVisibility(folders.size() > 1 && !isArchived() ? View.VISIBLE : View.GONE);
    chatFolderAdapter.submitList(new ArrayList<>(folders));
  }

  private void handleMarkAsRead(@NonNull Collection<Long> ids) {
    Context   context   = requireContext();
    Stopwatch stopwatch = new Stopwatch("mark-read");

    SimpleTask.run(getViewLifecycleOwner().getLifecycle(), () -> {
      stopwatch.split("task-start");

      List<MarkedMessageInfo> messageIds = SignalDatabase.threads().setRead(ids);
      stopwatch.split("db");

      AppDependencies.getMessageNotifier().updateNotification(context);
      stopwatch.split("notification");

      MarkReadReceiver.process(messageIds);
      stopwatch.split("process");

      return null;
    }, none -> {
      endActionModeIfActive();
      stopwatch.stop(TAG);

    });
  }

  private void handleMarkAsUnread(@NonNull Collection<Long> ids) {
    SimpleTask.run(getViewLifecycleOwner().getLifecycle(), () -> {
      SignalDatabase.threads().setForcedUnread(ids);
      return null;
    }, none -> endActionModeIfActive());
  }

  private void handleFilterUnreadChats() {
    pullView.toggle();
    pullViewAppBarLayout.setExpanded(false, true);
  }

  @SuppressLint("StaticFieldLeak")
  private void handleArchive(@NonNull Collection<Long> ids) {
    Set<Long> selectedConversations = new HashSet<>(ids);
    int       count                 = selectedConversations.size();
    String    snackBarTitle         = getResources().getQuantityString(R.plurals.ConversationListFragment_conversations_archived, count, count);
    boolean   showProgress          = count > 1;

    dismissProgressDialog();
    if (showProgress) {
      progressDialog = SignalProgressDialog.show(requireContext(), null, null, true, false, null);
    }

    lifecycleDisposable.add(Completable
        .fromAction(() -> SignalDatabase.threads().setArchived(selectedConversations, true))
        .subscribeOn(Schedulers.io())
        .observeOn(AndroidSchedulers.mainThread())
        .subscribe(() -> {
          dismissProgressDialog();
          endActionModeIfActive();

          mainNavigationViewModel.getSnackbarRegistry().emit(new SnackbarState(
              snackBarTitle,
              new SnackbarState.ActionState(
                  getString(R.string.ConversationListFragment_undo),
                  R.color.amber_500,
                  () -> {
                    handleUnarchive(selectedConversations);
                    return Unit.INSTANCE;
                  }
              ),
              Snackbars.Duration.LONG,
              MainSnackbarHostKey.MainChrome.INSTANCE,
              null
          ));
        }));
  }

  private void handleUnarchive(@NonNull Set<Long> threadIds) {
    int     count        = threadIds.size();
    String  snackBarTitle = getResources().getQuantityString(R.plurals.ConversationListFragment_moved_conversations_to_inbox, count, count);
    boolean showProgress = count > 1;

    dismissProgressDialog();
    if (showProgress) {
      progressDialog = SignalProgressDialog.show(requireContext(), null, null, true, false, null);
    }

    lifecycleDisposable.add(Completable
        .fromAction(() -> SignalDatabase.threads().setArchived(threadIds, false))
        .subscribeOn(Schedulers.io())
        .observeOn(AndroidSchedulers.mainThread())
        .subscribe(() -> {
          dismissProgressDialog();
          endActionModeIfActive();

          mainNavigationViewModel.getSnackbarRegistry().emit(new SnackbarState(
              snackBarTitle,
              new SnackbarState.ActionState(
                  getString(R.string.ConversationListFragment_undo),
                  R.color.amber_500,
                  () -> {
                    handleArchive(threadIds);
                    return Unit.INSTANCE;
                  }
              ),
              Snackbars.Duration.LONG,
              MainSnackbarHostKey.MainChrome.INSTANCE,
              null
          ));
        }));
  }

  private void dismissProgressDialog() {
    if (progressDialog != null) {
      progressDialog.dismiss();
      progressDialog = null;
    }
  }

  @SuppressLint("StaticFieldLeak")
  private void handleDelete(@NonNull Collection<Long> ids, boolean containsActiveGroup) {
    int                        conversationsCount = ids.size();
    MaterialAlertDialogBuilder alert              = new MaterialAlertDialogBuilder(requireActivity());
    Context                    context            = requireContext();
    boolean                    isMultiDevice      = SignalStore.account().isMultiDevice();

    alert.setTitle(context.getResources().getQuantityString(R.plurals.ConversationListFragment_delete_selected_conversations,
                                                            conversationsCount, conversationsCount));

    int messageRes;
    if (isMultiDevice && containsActiveGroup) {
      messageRes = R.plurals.ConversationListFragment_this_will_permanently_delete_all_n_selected_conversations_linked_device_group;
    } else if (isMultiDevice) {
      messageRes = R.plurals.ConversationListFragment_this_will_permanently_delete_all_n_selected_conversations_linked_device;
    } else if (containsActiveGroup) {
      messageRes = R.plurals.ConversationListFragment_this_will_permanently_delete_all_n_selected_conversations_group;
    } else {
      messageRes = R.plurals.ConversationListFragment_this_will_permanently_delete_all_n_selected_conversations;
    }

    alert.setMessage(context.getResources().getQuantityString(messageRes, conversationsCount, conversationsCount));

    alert.setCancelable(true);

    alert.setPositiveButton(R.string.delete, (dialog, which) -> {
      final Set<Long> selectedConversations = new HashSet<>(ids);

      if (!selectedConversations.isEmpty()) {
        SignalProgressDialog progressDialog = SignalProgressDialog.show(requireActivity(),
                                                                        context.getString(R.string.ConversationListFragment_deleting),
                                                                        context.getResources().getQuantityString(R.plurals.ConversationListFragment_deleting_selected_conversations, conversationsCount),
                                                                        true,
                                                                        false);

        SimpleTask.run(getViewLifecycleOwner().getLifecycle(), () -> {
          Log.d(TAG, "[handleDelete] Deleting " + selectedConversations.size() + " chats");
          SignalDatabase.threads().deleteConversations(selectedConversations, true);
          AppDependencies.getMessageNotifier().updateNotification(AppDependencies.getApplication());
          Log.d(TAG, "[handleDelete] Delete complete");
          return null;
        }, unused -> {
          progressDialog.dismiss();
          endActionModeIfActive();
        });
      }
    });

    alert.setNegativeButton(android.R.string.cancel, null);
    alert.show();
  }

  private void handlePin(@NonNull Collection<Conversation> conversations) {
    final Set<Long> toPin = new LinkedHashSet<>(conversations.stream()
                                                      .filter(conversation -> !conversation.getThreadRecord().isPinned())
                                                      .map(conversation -> conversation.getThreadRecord().getThreadId())
                                                      .collect(Collectors.toList()));

    if (toPin.size() + viewModel.getPinnedCount() > RemoteConfig.pinnedChatLimit()) {
      mainNavigationViewModel.getSnackbarRegistry().emit(new SnackbarState(
          getString(R.string.conversation_list__you_can_only_pin_up_to_d_chats, RemoteConfig.pinnedChatLimit()),
          null,
          Snackbars.Duration.LONG,
          MainSnackbarHostKey.MainChrome.INSTANCE,
          null
      ));

      endActionModeIfActive();
      return;
    }

    SimpleTask.run(SignalExecutors.BOUNDED, () -> {
      ThreadTable db = SignalDatabase.threads();

      db.pinConversations(toPin);
      ConversationUtil.refreshRecipientShortcuts();

      return null;
    }, unused -> {
      endActionModeIfActive();
    });
  }

  private void handleUnpin(@NonNull Collection<Long> ids) {
    SimpleTask.run(SignalExecutors.BOUNDED, () -> {
      ThreadTable db = SignalDatabase.threads();

      db.unpinConversations(ids);
      ConversationUtil.refreshRecipientShortcuts();

      return null;
    }, unused -> {
      endActionModeIfActive();
    });
  }

  private void handleMute(@NonNull Collection<Conversation> conversations) {
    MuteDialog.show(requireContext(), getChildFragmentManager(), getViewLifecycleOwner(), until -> updateMute(conversations, until));
  }

  private void handleUnmute(@NonNull Collection<Conversation> conversations) {
    updateMute(conversations, 0);
  }

  private void updateMute(@NonNull Collection<Conversation> conversations, long until) {
    dismissProgressDialog();
    progressDialog = SignalProgressDialog.show(requireContext(), null, null, true, false, null);

    SimpleTask.run(SignalExecutors.BOUNDED, () -> {
      List<RecipientId> recipientIds = conversations.stream()
                                                    .map(conversation -> conversation.getThreadRecord().getRecipient().live().get())
                                                    .filter(r -> r.getMuteUntil() != until)
                                                    .map(Recipient::getId)
                                                    .collect(Collectors.toList());
      if (recipientIds.isEmpty()) {
        Log.i(TAG, "All " + conversations.size() + " conversation(s) already muted until " + until + ", skipping.");
      } else {
        SignalDatabase.recipients().setMuted(recipientIds, until);
      }
      return null;
    }, unused -> {
      endActionModeIfActive();
      dismissProgressDialog();
    });
  }

  private void handleCreateConversation(long threadId, Recipient recipient, int distributionType) {
    getNavigator().goToConversation(recipient.getId(), threadId, distributionType, -1);
  }

  private void handleOpenIncognito(@NonNull Conversation conversation) {
    long      threadId         = conversation.getThreadRecord().getThreadId();
    Recipient recipient        = conversation.getThreadRecord().getRecipient();
    int       distributionType = conversation.getThreadRecord().getDistributionType();

    getNavigator().goToConversation(recipient.getId(), threadId, distributionType, -1, true);
  }

  private void startActionModeIfNotActive() {
    if (!mainToolbarViewModel.isInActionMode()) {
      startActionMode();
    }
  }

  private void startActionMode() {
    ViewUtil.animateIn(bottomActionBar, bottomActionBar.getEnterAnimation());
    requireCallback().onMultiSelectStarted();
  }

  public void endActionModeIfActive() {
    if (mainToolbarViewModel.isInActionMode()) {
      endActionMode();
    }
  }

  private void endActionMode() {
    ViewUtil.animateOut(bottomActionBar, bottomActionBar.getExitAnimation());
    requireCallback().onMultiSelectFinished();
    viewModel.endSelection();
  }

  void updateEmptyState(boolean isConversationEmpty) {
    if (isConversationEmpty) {
      Log.i(TAG, "Received an empty data set.");

      SignalStore.onboarding().setShowNewGroup(true);
      SignalStore.onboarding().setShowInviteFriends(true);
    }
  }

  protected void onPostSubmitList(int conversationCount) {
    if (conversationCount >= 6 && (SignalStore.onboarding().shouldShowInviteFriends() || SignalStore.onboarding().shouldShowNewGroup())) {
      SignalStore.onboarding().clearAll();
      AppDependencies.getMegaphoneRepository().markFinished(Megaphones.Event.ONBOARDING);
    }
  }

  @Override
  public void onConversationClick(@NonNull Conversation conversation) {
    if (!mainToolbarViewModel.isInActionMode()) {
      handleCreateConversation(conversation.getThreadRecord().getThreadId(), conversation.getThreadRecord().getRecipient(), conversation.getThreadRecord().getDistributionType());
    } else {
      viewModel.toggleConversationSelected(conversation);
    }
  }

  @Override
  public boolean onConversationLongClick(@NonNull Conversation conversation, @NonNull View view) {
    return showConversationContextMenu(conversation, view, false);
  }

  private boolean showConversationContextMenu(@NonNull Conversation conversation, @NonNull View view, boolean isFromSearch) {
    if (list == null) {
      Log.w(TAG, "List is null, ignoring long click.");
      return true;
    }

    if (mainToolbarViewModel.isInActionMode()) {
      onConversationClick(conversation);
      return true;
    }

    if (activeContextMenu != null) {
      Log.w(TAG, "Already showing a context menu.");
      return true;
    }

    view.setSelected(true);

    Set<Long> id = Collections.singleton(conversation.getThreadRecord().getThreadId());

    List<ActionItem> items = new ArrayList<>();

    if (!conversation.getThreadRecord().isArchived()) {
      if (conversation.getThreadRecord().isRead()) {
        items.add(new ActionItem(R.drawable.symbol_chat_badge_24, getResources().getQuantityString(R.plurals.ConversationListFragment_unread_plural, 1), () -> handleMarkAsUnread(id)));
      } else {
        items.add(new ActionItem(org.signal.core.ui.R.drawable.symbol_chat_24, getResources().getQuantityString(R.plurals.ConversationListFragment_read_plural, 1), () -> handleMarkAsRead(id)));
      }

      if (conversation.getThreadRecord().isPinned()) {
        items.add(new ActionItem(R.drawable.symbol_pin_slash_24, getResources().getString(R.string.ConversationListFragment_unpin), () -> handleUnpin(id)));
      } else {
        items.add(new ActionItem(R.drawable.symbol_pin_24, getResources().getString(R.string.ConversationListFragment_pin), () -> handlePin(Collections.singleton(conversation))));
      }

      if (conversation.getThreadRecord().getRecipient().live().get().isMuted()) {
        items.add(new ActionItem(R.drawable.symbol_bell_24, getResources().getString(R.string.ConversationListFragment_unmute), () -> handleUnmute(Collections.singleton(conversation))));
      } else {
        items.add(new ActionItem(R.drawable.symbol_bell_slash_24, getResources().getString(R.string.ConversationListFragment_mute), () -> handleMute(Collections.singleton(conversation))));
      }

      if (SignalStore.labs().getIncognito()) {
        items.add(new ActionItem(org.signal.core.ui.R.drawable.symbol_view_once_24, "Open Incognito (Labs)", () -> handleOpenIncognito(conversation)));
      }
    }

    if (!isFromSearch) {
      items.add(new ActionItem(org.signal.core.ui.R.drawable.symbol_check_circle_24, getString(R.string.ConversationListFragment_select), () -> {
        viewModel.startSelection(conversation);
        startActionMode();
      }));
    }

    if (conversation.getThreadRecord().isArchived()) {
      items.add(new ActionItem(R.drawable.symbol_archive_up_24, getResources().getString(R.string.ConversationListFragment_unarchive), () -> handleUnarchive(id)));
    } else {
      if (!isFromSearch) {
        if (viewModel.getCurrentFolder().getFolderType() == ChatFolderRecord.FolderType.ALL &&
            (conversation.getThreadRecord().getRecipient().isIndividual() ||
             conversation.getThreadRecord().getRecipient().isPushV2Group()))
        {
          items.add(new ActionItem(R.drawable.symbol_folder_add, getString(R.string.ConversationListFragment_add_to_folder), () ->
              showAddToFolderBottomSheet(conversation)
          ));
        } else if (viewModel.getCurrentFolder().getFolderType() != ChatFolderRecord.FolderType.ALL) {
          items.add(new ActionItem(R.drawable.symbol_folder_minus, getString(R.string.ConversationListFragment_remove_from_folder), () -> viewModel.removeChatFromFolder(conversation.getThreadRecord().getThreadId())));
        }
      }
      items.add(new ActionItem(R.drawable.symbol_archive_24, getResources().getString(R.string.ConversationListFragment_archive), () -> handleArchive(id)));
    }

    items.add(new ActionItem(org.signal.core.ui.R.drawable.symbol_trash_24, getResources().getString(R.string.ConversationListFragment_delete), () -> handleDelete(id, conversation.getThreadRecord().getRecipient().resolve().isActiveGroup())));

    activeContextMenu = new SignalContextMenu.Builder(view, list)
        .offsetX(ViewUtil.dpToPx(12))
        .offsetY(ViewUtil.dpToPx(12))
        .onDismiss(() -> {
          activeContextMenu = null;
          view.setSelected(false);
          if (list != null) {
            list.suppressLayout(false);
          }
        })
        .show(items);

    list.suppressLayout(true);

    return true;
  }

  private void onMessageSent(MessageSender.MessageSentEvent event) {
    EventBus.getDefault().removeStickyEvent(event);
    closeSearchIfOpen();
  }

  private void showAddToFolderBottomSheet(Conversation conversation) {
    showAddToFolderBottomSheet(
        Collections.singletonList(conversation.getThreadRecord().getThreadId()),
        Collections.singletonList(getThreadType(conversation))
    );
  }

  private void showAddToFolderBottomSheet(Set<Conversation> conversations) {
    List<Long>    threadIds   = new ArrayList<>();
    List<Integer> threadTypes = new ArrayList<>();

    for (Conversation conversation : conversations) {
      threadIds.add(conversation.getThreadRecord().getThreadId());
      threadTypes.add(getThreadType(conversation));
    }

    showAddToFolderBottomSheet(
        threadIds,
        threadTypes
    );
  }

  private int getThreadType(Conversation conversation) {
    boolean isIndividual = conversation.getThreadRecord().getRecipient().isIndividual();
    boolean isGroup      = conversation.getThreadRecord().getRecipient().isPushGroup();
    int     type;
    if (isIndividual) {
      type = AddToFolderBottomSheet.ThreadType.INDIVIDUAL.getValue();
    } else if (isGroup) {
      type = AddToFolderBottomSheet.ThreadType.GROUP.getValue();
    } else {
      type = AddToFolderBottomSheet.ThreadType.OTHER.getValue();
    }
    return type;
  }

  private void showAddToFolderBottomSheet(List<Long> threadIds, List<Integer> threadTypes) {
    List<ChatFolderRecord> folders = viewModel.getFolders().stream().map(ChatFolderMappingModel::getChatFolder).collect(Collectors.toList());
    AddToFolderBottomSheet.showChatFolderSheet(
        folders,
        threadIds,
        threadTypes,
        this::endActionModeIfActive
    ).show(getParentFragmentManager(), BottomSheetUtil.STANDARD_BOTTOM_SHEET_FRAGMENT_TAG);
  }

  private void updateMultiSelectState() {
    int     count         = viewModel.currentSelectedConversations().size();
    boolean hasUnread     = viewModel.currentSelectedConversations().stream().anyMatch(conversation -> !conversation.getThreadRecord().isRead());
    boolean hasUnpinned   = viewModel.currentSelectedConversations().stream().anyMatch(conversation -> !conversation.getThreadRecord().isPinned());
    boolean hasUnmuted    = viewModel.currentSelectedConversations().stream().anyMatch(conversation -> !conversation.getThreadRecord().getRecipient().resolve().isMuted());
    boolean containsGroup = viewModel.currentSelectedConversations().stream().anyMatch(conversation -> conversation.getThreadRecord().getRecipient().resolve().isActiveGroup());
    boolean canPin        = viewModel.getPinnedCount() < RemoteConfig.pinnedChatLimit();

    if (mainToolbarViewModel.isInActionMode()) {
      mainToolbarViewModel.setActionModeCount(count);
    }

    List<ActionItem> items = new ArrayList<>();

    Set<Long> selectionIds = viewModel.currentSelectedConversations()
                                      .stream()
                                      .map(conversation -> conversation.getThreadRecord().getThreadId())
                                      .collect(Collectors.toSet());

    if (hasUnread) {
      items.add(new ActionItem(org.signal.core.ui.R.drawable.symbol_chat_24, getResources().getQuantityString(R.plurals.ConversationListFragment_read_plural, count), () -> handleMarkAsRead(selectionIds)));
    } else {
      items.add(new ActionItem(R.drawable.symbol_chat_badge_24, getResources().getQuantityString(R.plurals.ConversationListFragment_unread_plural, count), () -> handleMarkAsUnread(selectionIds)));
    }

    if (!isArchived() && hasUnpinned && canPin) {
      items.add(new ActionItem(R.drawable.symbol_pin_24, getResources().getString(R.string.ConversationListFragment_pin), () -> handlePin(viewModel.currentSelectedConversations())));
    } else if (!isArchived() && !hasUnpinned) {
      items.add(new ActionItem(R.drawable.symbol_pin_slash_24, getResources().getString(R.string.ConversationListFragment_unpin), () -> handleUnpin(selectionIds)));
    }

    if (isArchived()) {
      items.add(new ActionItem(R.drawable.symbol_archive_up_24, getResources().getString(R.string.ConversationListFragment_unarchive), () -> handleUnarchive(selectionIds)));
    } else {
      items.add(new ActionItem(R.drawable.symbol_archive_24, getResources().getString(R.string.ConversationListFragment_archive), () -> handleArchive(selectionIds)));
    }

    items.add(new ActionItem(org.signal.core.ui.R.drawable.symbol_trash_24, getResources().getString(R.string.ConversationListFragment_delete), () -> handleDelete(selectionIds, containsGroup)));

    if (hasUnmuted) {
      items.add(new ActionItem(R.drawable.symbol_bell_slash_24, getResources().getString(R.string.ConversationListFragment_mute), () -> handleMute(viewModel.currentSelectedConversations())));
    } else {
      items.add(new ActionItem(R.drawable.symbol_bell_24, getResources().getString(R.string.ConversationListFragment_unmute), () -> handleUnmute(viewModel.currentSelectedConversations())));
    }

    items.add(new ActionItem(org.signal.core.ui.R.drawable.symbol_check_circle_24, getString(R.string.ConversationListFragment_select_all), viewModel::onSelectAllClick));

    if (!isArchived()) {
      items.add(new ActionItem(R.drawable.symbol_folder_add, getString(R.string.ConversationListFragment_add_to_folder), () -> {
        showAddToFolderBottomSheet(viewModel.currentSelectedConversations());
      }));
    }

    bottomActionBar.setItems(items);
  }

  protected Callback requireCallback() {
    return ((Callback) requireActivity());
  }

  protected @DrawableRes int getArchiveIconRes() {
    return R.drawable.symbol_archive_24;
  }

  @SuppressLint("StaticFieldLeak")
  protected void onItemSwiped(long threadId, int unreadCount, int unreadSelfMentionsCount) {
    archiveDecoration.onArchiveStarted();
    itemAnimator.enable();

    lifecycleDisposable.add(
        Single
            .fromCallable(() -> {
              List<Long> pinnedThreadIds = SignalDatabase.threads().getPinnedThreadIds();
              SignalDatabase.threads().archiveConversation(threadId);

              ConversationUtil.refreshRecipientShortcuts();

              return pinnedThreadIds;
            })
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(pinnedThreadIds -> {
              mainNavigationViewModel.getSnackbarRegistry().emit(new SnackbarState(
                  getResources().getQuantityString(R.plurals.ConversationListFragment_conversations_archived, 1, 1),
                  new SnackbarState.ActionState(
                      getString(R.string.ConversationListFragment_undo),
                      R.color.amber_500,
                      () -> {
                        SignalExecutors.BOUNDED_IO.execute(() -> {
                          SignalDatabase.threads().unarchiveConversation(threadId);
                          SignalDatabase.threads().restorePins(pinnedThreadIds);

                          ConversationUtil.refreshRecipientShortcuts();
                        });

                        return Unit.INSTANCE;
                      }
                  ),
                  Snackbars.Duration.LONG,
                  MainSnackbarHostKey.MainChrome.INSTANCE,
                  null
              ));
            })
    );
  }

  @Override
  public void onClearFilterClick() {
    pullView.toggle();
    pullViewAppBarLayout.setExpanded(false, true);
  }

  @Override
  public boolean isScrolled() {
    return list.canScrollVertically(-1);
  }

  @Override
  public void onChatFolderClicked(@NonNull ChatFolderRecord chatFolder) {
    int oldIndex = -1;
    int newIndex = -1;

    for (int i = 0; i < viewModel.getFolders().size(); i++) {
      if (oldIndex != -1 && newIndex != -1) {
        break;
      }

      ChatFolderMappingModel folder = viewModel.getFolders().get(i);
      if (folder.isSelected()) {
        oldIndex = i;
      }
      if (folder.getChatFolder().getId() == chatFolder.getId()) {
        newIndex = i;
      }
    }

    if (isScrolled()) {
      list.smoothScrollToPosition(0);
    }

    if (oldIndex == newIndex) {
      return;
    }

    if (oldIndex < newIndex) {
      smoothScroller.setTargetPosition(Math.min(newIndex + 1, viewModel.getFolders().size() - 1));
    } else {
      smoothScroller.setTargetPosition(Math.max(newIndex - 1, 0));
    }

    if (chatFolderList.getLayoutManager() != null) {
      chatFolderList.getLayoutManager().startSmoothScroll(smoothScroller);
    }

    // Manage change animations so we don't animate the list when switching folders
    itemAnimator.disableChangeAnimations();
    defaultAdapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
      @Override
      public void onChanged() {
        defaultAdapter.unregisterAdapterDataObserver(this);
        itemAnimator.enableChangeAnimations();
      }

      @Override
      public void onItemRangeInserted(int positionStart, int itemCount) {
        defaultAdapter.unregisterAdapterDataObserver(this);
        itemAnimator.enableChangeAnimations();
      }

      @Override
      public void onItemRangeChanged(int positionStart, int itemCount) {
        defaultAdapter.unregisterAdapterDataObserver(this);
        itemAnimator.enableChangeAnimations();
      }

      @Override
      public void onItemRangeRemoved(int positionStart, int itemCount) {
        defaultAdapter.unregisterAdapterDataObserver(this);
        itemAnimator.enableChangeAnimations();
      }
    });

    viewModel.select(chatFolder);
  }

  @Override
  public void onEdit(@NonNull ChatFolderRecord chatFolder) {
    startActivity(AppSettingsActivity.createChatFolder(requireContext(), chatFolder.getId(), null));
  }

  @Override
  public void onMuteAll(@NonNull ChatFolderRecord chatFolder) {
    MuteDialog.show(requireContext(), getChildFragmentManager(), getViewLifecycleOwner(), until -> viewModel.onUpdateMute(chatFolder, until));
  }

  @Override
  public void onUnmuteAll(@NonNull ChatFolderRecord chatFolder) {
    viewModel.onUpdateMute(chatFolder, 0);
  }

  @Override
  public void onReadAll(@NonNull ChatFolderRecord chatFolder) {
    if (chatFolder.getFolderType() == ChatFolderRecord.FolderType.ALL) {
      mainToolbarViewModel.markAllMessagesRead();
    } else {
      viewModel.markChatFolderRead(chatFolder);
    }
  }

  @Override
  public void onFolderSettings() {
    startActivity(AppSettingsActivity.chatFolders(requireContext()));
  }

  @Override
  public void onFolderSettingsClick() {
    startActivity(AppSettingsActivity.chatFolders(requireContext()));
  }

  public void showSearchFilterBottomSheet() {
    SearchFilterBottomSheet.show(
        getParentFragmentManager(),
        activeSearchFilter.getStartDate(),
        activeSearchFilter.getEndDate(),
        activeSearchFilter.getAuthor()
    );
  }

  private void onSearchOpen() {
    chatListBackHandler.setEnabled(true);
  }

  private void onSearchClose() {
    if (list != null) {
      setAdapter(defaultAdapter);
    }

    activeSearchFilter = SearchFilter.EMPTY;
    mainToolbarViewModel.setHasActiveSearchFilter(false);
    contactSearchViewModel.setSearchFilter(activeSearchFilter);

    chatListBackHandler.setEnabled(false);
  }

  private void onSearchQueryUpdated(@NonNull String query) {
    String trimmed = query.trim();

    contactSearchViewModel.setQuery(trimmed);

    if (!trimmed.isEmpty()) {
      if (activeAdapter != searchAdapter && list != null) {
        setAdapter(searchAdapter);
      }
    } else {
      if (activeAdapter != defaultAdapter) {
        if (list != null) {
          setAdapter(defaultAdapter);
        }
      }
    }
  }

  private class ArchiveListenerCallback extends ItemTouchHelper.SimpleCallback {

    private static final long SWIPE_ANIMATION_DURATION = 175;

    private static final float MIN_ICON_SCALE = 0.85f;
    private static final float MAX_ICON_SCALE = 1f;

    private final int archiveColorStart;
    private final int archiveColorEnd;

    private final float ESCAPE_VELOCITY    = ViewUtil.dpToPx(1000);
    private final float VELOCITY_THRESHOLD = ViewUtil.dpToPx(1000);

    private final Map<Integer, Drawable> swipeDrawables = new HashMap<>();
    private final Paint                  labelPaint     = new Paint(Paint.ANTI_ALIAS_FLAG);

    private WeakReference<RecyclerView.ViewHolder> lastTouched;
    private int                                    lastSwipeDirection;

    // Swipe actions snapshotted in getSwipeDirs() so onChildDraw() does not read
    // settings on every frame of the gesture.
    private @Nullable SettingsValues.ChatListSwipeAction swipeLeftAction;
    private @Nullable SettingsValues.ChatListSwipeAction swipeRightAction;

    // Draw state for the current gesture, resolved once instead of per frame:
    // icon, label, background color, paint, and dimensions do not change while a
    // row is being swiped. Keyed by thread + direction + action; cleared in
    // clearView() so the next gesture re-reads read/muted/pinned state. The
    // action itself is re-read from the thread when the swipe completes, so a
    // state change mid-gesture can only stale the label, never the outcome.
    private long                                    cachedDrawThreadId  = -1;
    private int                                     cachedDrawDirection = 0;
    private @Nullable SettingsValues.ChatListSwipeAction cachedDrawAction;
    private @Nullable Drawable                      cachedIcon;
    private @Nullable String                        cachedLabel;
    private int                                     cachedBackgroundColor;
    private float                                   gutterPx     = -1;
    private float                                   extraPx      = -1;
    private float                                   scaleStartPx = -1;
    private float                                   scaleEndPx   = -1;
    private float                                   labelGapPx   = -1;
    private float                                   elevationPx  = -1;

    SwipeListenerCallback(@ColorInt int archiveColorStart, @ColorInt int archiveColorEnd) {
      super(0, ItemTouchHelper.LEFT | ItemTouchHelper.RIGHT);
      this.archiveColorStart = archiveColorStart;
      this.archiveColorEnd   = archiveColorEnd;
    }

    @Override
    public boolean onMove(@NonNull RecyclerView recyclerView,
                          @NonNull RecyclerView.ViewHolder viewHolder,
                          @NonNull RecyclerView.ViewHolder target)
    {
      return false;
    }

    @Override
    public float getSwipeEscapeVelocity(float defaultValue) {
      return Math.min(ESCAPE_VELOCITY, VELOCITY_THRESHOLD);
    }

    @Override
    public float getSwipeVelocityThreshold(float defaultValue) {
      return VELOCITY_THRESHOLD;
    }

    private @NonNull SettingsValues.ChatListSwipeAction actionForDirection(int direction) {
      return direction == ItemTouchHelper.LEFT ? SignalStore.settings().getChatListSwipeLeftAction()
                                               : SignalStore.settings().getChatListSwipeRightAction();
    }

    private boolean isActionEnabled(@NonNull SettingsValues.ChatListSwipeAction action) {
      // Pinning only applies to the main list; archived rows can still be unarchived, muted, or marked unread.
      return action != SettingsValues.ChatListSwipeAction.NONE &&
             !(isArchived() && action == SettingsValues.ChatListSwipeAction.PIN);
    }

    @Override
    public int getSwipeDirs(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
      if (viewHolder.itemView instanceof ConversationListItemAction ||
          !(viewHolder.itemView instanceof ConversationListItem) ||
          viewHolder instanceof ConversationListAdapter.HeaderViewHolder ||
          viewHolder instanceof ClearFilterViewHolder ||
          viewHolder instanceof ConversationListAdapter.EmptyFolderViewHolder ||
          mainToolbarViewModel.isInActionMode() ||
          viewHolder.itemView.isSelected() ||
          activeAdapter == searchAdapter)
      {
        return 0;
      }

      swipeLeftAction  = actionForDirection(ItemTouchHelper.LEFT);
      swipeRightAction = actionForDirection(ItemTouchHelper.RIGHT);

      int dirs = 0;
      if (isActionEnabled(swipeLeftAction)) {
        dirs |= ItemTouchHelper.LEFT;
      }
      if (isActionEnabled(swipeRightAction)) {
        dirs |= ItemTouchHelper.RIGHT;
      }

      if (dirs != 0) {
        lastTouched = new WeakReference<>(viewHolder);
      }

      return dirs;
    }

    @Override
    public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
      if (lastTouched != null) {
        Log.w(TAG, "Falling back to slower onSwiped() event.");
        onTrueSwipe(viewHolder, direction);
        lastTouched = null;
      }
    }

    @Override
    public long getAnimationDuration(@NonNull RecyclerView recyclerView, int animationType, float animateDx, float animateDy) {
      if (animationType == ItemTouchHelper.ANIMATION_TYPE_SWIPE_SUCCESS && lastTouched != null && lastTouched.get() != null) {
        onTrueSwipe(lastTouched.get(), lastSwipeDirection);
        lastTouched = null;
      } else if (animationType == ItemTouchHelper.ANIMATION_TYPE_SWIPE_CANCEL) {
        lastTouched = null;
      }

      return SWIPE_ANIMATION_DURATION;
    }

    private void onTrueSwipe(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
      ThreadWithRecipient                  thread = ((ConversationListItem) viewHolder.itemView).getThread();
      SettingsValues.ChatListSwipeAction   action = actionForDirection(direction);

      if (thread == null || !isActionEnabled(action)) {
        restoreRow(viewHolder);
        return;
      }

      switch (action) {
        case ARCHIVE:
          // Archives from the main list, unarchives from the archived list.
          onItemSwiped(thread.getThreadId(), thread.getUnreadCount(), thread.getUnreadSelfMentionsCount());
          break;
        case MARK_UNREAD:
          if (thread.isRead()) {
            handleMarkAsUnread(Collections.singleton(thread.getThreadId()));
          } else {
            handleMarkAsRead(Collections.singleton(thread.getThreadId()));
          }
          restoreRow(viewHolder);
          break;
        case MUTE:
          if (thread.getRecipient().live().get().isMuted()) {
            handleUnmute(Collections.singleton(new Conversation(thread)));
          } else {
            // Shows the mute-duration dialog, same as the long-press menu.
            handleMute(Collections.singleton(new Conversation(thread)));
          }
          restoreRow(viewHolder);
          break;
        case PIN:
          if (thread.isPinned()) {
            handleUnpin(Collections.singleton(thread.getThreadId()));
          } else {
            handlePin(Collections.singleton(new Conversation(thread)));
          }
          restoreRow(viewHolder);
          break;
        default:
          restoreRow(viewHolder);
          break;
      }
    }

    /** Toggle actions keep the row in the list, so put it back instead of leaving it swiped away. */
    private void restoreRow(@NonNull RecyclerView.ViewHolder viewHolder) {
      int position = viewHolder.getBindingAdapterPosition();
      if (position != RecyclerView.NO_POSITION && activeAdapter != null) {
        activeAdapter.notifyItemChanged(position);
      }
    }

    private @DrawableRes int iconResFor(@NonNull SettingsValues.ChatListSwipeAction action, @NonNull ThreadWithRecipient thread) {
      switch (action) {
        case MARK_UNREAD:
          return thread.isRead() ? R.drawable.symbol_chat_badge_24 : org.signal.core.ui.R.drawable.symbol_chat_24;
        case MUTE:
          return thread.getRecipient().live().get().isMuted() ? R.drawable.symbol_bell_24 : R.drawable.symbol_bell_slash_24;
        case PIN:
          return thread.isPinned() ? R.drawable.symbol_pin_slash_24 : R.drawable.symbol_pin_24;
        case ARCHIVE:
        default:
          return getArchiveIconRes();
      }
    }

    private @NonNull String labelFor(@NonNull SettingsValues.ChatListSwipeAction action, @NonNull ThreadWithRecipient thread) {
      switch (action) {
        case MARK_UNREAD:
          return getResources().getQuantityString(thread.isRead() ? R.plurals.ConversationListFragment_unread_plural
                                                                  : R.plurals.ConversationListFragment_read_plural, 1);
        case MUTE:
          return getString(thread.getRecipient().live().get().isMuted() ? R.string.ConversationListFragment_unmute
                                                                         : R.string.ConversationListFragment_mute);
        case PIN:
          return getString(thread.isPinned() ? R.string.ConversationListFragment_unpin
                                             : R.string.ConversationListFragment_pin);
        case ARCHIVE:
        default:
          return getString(isArchived() ? R.string.ConversationListFragment_unarchive
                                        : R.string.ConversationListFragment_archive);
      }
    }

    private @ColorInt int backgroundColorFor(@NonNull SettingsValues.ChatListSwipeAction action, float percentDx) {
      switch (action) {
        case MARK_UNREAD:
          return ContextCompat.getColor(requireContext(), R.color.conversation_list_swipe_mark_unread_background);
        case MUTE:
          return ContextCompat.getColor(requireContext(), R.color.conversation_list_swipe_mute_background);
        case PIN:
          return ContextCompat.getColor(requireContext(), R.color.conversation_list_swipe_pin_background);
        case ARCHIVE:
        default:
          return ArgbEvaluatorCompat.getInstance().evaluate(Math.min(1f, percentDx * (1 / 0.25f)), archiveColorStart, archiveColorEnd);
      }
    }

    private @NonNull Drawable drawableFor(@DrawableRes int iconRes) {
      Drawable drawable = swipeDrawables.get(iconRes);
      if (drawable == null) {
        drawable = Objects.requireNonNull(AppCompatResources.getDrawable(requireContext(), iconRes));
        drawable.setColorFilter(new SimpleColorFilter(ContextCompat.getColor(requireContext(), org.signal.core.ui.R.color.signal_colorOnPrimary)));
        drawable.setBounds(0, 0, drawable.getIntrinsicWidth(), drawable.getIntrinsicHeight());
        swipeDrawables.put(iconRes, drawable);
      }
      return drawable;
    }

    private @NonNull SettingsValues.ChatListSwipeAction actionForDraw(int direction) {
      SettingsValues.ChatListSwipeAction snapshot = direction == ItemTouchHelper.LEFT ? swipeLeftAction : swipeRightAction;
      return snapshot != null ? snapshot : actionForDirection(direction);
    }

    /** Resolves (once per gesture) everything onChildDraw() needs besides the canvas transform. */
    private void ensureDrawState(@NonNull ThreadWithRecipient thread, int direction, @NonNull SettingsValues.ChatListSwipeAction action) {
      if (gutterPx < 0) {
        Resources resources = getResources();
        gutterPx     = resources.getDimension(R.dimen.dsl_settings_gutter);
        extraPx      = resources.getDimension(R.dimen.conversation_list_fragment_archive_padding);
        scaleStartPx = DimensionUnit.DP.toPixels(48f);
        scaleEndPx   = DimensionUnit.DP.toPixels(96f);
        labelGapPx   = DimensionUnit.DP.toPixels(8f);
        elevationPx  = DimensionUnit.DP.toPixels(4f);

        labelPaint.setColor(ContextCompat.getColor(requireContext(), org.signal.core.ui.R.color.signal_colorOnPrimary));
        labelPaint.setTextSize(DimensionUnit.SP.toPixels(14f));
        labelPaint.setTypeface(Typeface.DEFAULT_BOLD);
      }

      if (cachedDrawThreadId == thread.getThreadId() && cachedDrawDirection == direction && cachedDrawAction == action) {
        return;
      }

      cachedDrawThreadId  = thread.getThreadId();
      cachedDrawDirection = direction;
      cachedDrawAction    = action;
      cachedIcon          = drawableFor(iconResFor(action, thread));
      cachedLabel         = labelFor(action, thread);
      // Archive blends between two colors with swipe distance, so it is computed
      // per frame in onChildDraw(); the other actions have a fixed background.
      cachedBackgroundColor = action == SettingsValues.ChatListSwipeAction.ARCHIVE ? 0 : backgroundColorFor(action, 0f);
    }

    @Override
    public void onChildDraw(@NonNull Canvas canvas, @NonNull RecyclerView recyclerView,
                            @NonNull RecyclerView.ViewHolder viewHolder,
                            float dX, float dY, int actionState,
                            boolean isCurrentlyActive)
    {
      float absoluteDx = Math.abs(dX);

      if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE) {
        View itemView = viewHolder.itemView;

        if (!itemView.isAttachedToWindow() || !(itemView instanceof ConversationListItem)) {
          itemView.setTranslationX(0);
          ViewCompat.setElevation(itemView, 0);
          return;
        }

        if (dX != 0) {
          lastSwipeDirection = dX > 0 ? ItemTouchHelper.RIGHT : ItemTouchHelper.LEFT;
        }

        ThreadWithRecipient                thread = ((ConversationListItem) itemView).getThread();
        SettingsValues.ChatListSwipeAction action = actionForDraw(lastSwipeDirection);

        if (absoluteDx > 0 && thread != null && isActionEnabled(action)) {
          ensureDrawState(thread, lastSwipeDirection, action);

          Drawable icon      = Objects.requireNonNull(cachedIcon);
          float    percentDx = absoluteDx / viewHolder.itemView.getWidth();

          float scale;
          if (absoluteDx < scaleStartPx) {
            scale = MIN_ICON_SCALE;
          } else if (absoluteDx > scaleEndPx) {
            scale = MAX_ICON_SCALE;
          } else {
            scale = Math.min(MAX_ICON_SCALE, MIN_ICON_SCALE + ((absoluteDx - scaleStartPx) / (scaleEndPx - scaleStartPx)) * (MAX_ICON_SCALE - MIN_ICON_SCALE));
          }

          canvas.save();
          canvas.clipRect(itemView.getLeft(), itemView.getTop(), itemView.getRight(), itemView.getBottom());

          canvas.drawColor(action == SettingsValues.ChatListSwipeAction.ARCHIVE ? backgroundColorFor(action, percentDx) : cachedBackgroundColor);

          float iconX;
          float iconY = itemView.getTop() + (itemView.getBottom() - itemView.getTop() - icon.getIntrinsicHeight()) / 2f;

          if (dX > 0) {
            iconX = itemView.getLeft() + gutterPx + extraPx;
          } else {
            iconX = itemView.getRight() - gutterPx - extraPx - icon.getIntrinsicWidth();
          }

          canvas.save();
          canvas.translate(iconX, iconY);
          canvas.scale(scale, scale, icon.getIntrinsicWidth() / 2f, icon.getIntrinsicHeight() / 2f);
          icon.draw(canvas);
          canvas.restore();

          float labelCenterY = itemView.getTop() + (itemView.getBottom() - itemView.getTop()) / 2f;
          float labelY       = labelCenterY - (labelPaint.descent() + labelPaint.ascent()) / 2f;

          if (dX > 0) {
            labelPaint.setTextAlign(Paint.Align.LEFT);
            canvas.drawText(cachedLabel, iconX + icon.getIntrinsicWidth() + labelGapPx, labelY, labelPaint);
          } else {
            labelPaint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(cachedLabel, iconX - labelGapPx, labelY, labelPaint);
          }

          canvas.restore();

          ViewCompat.setElevation(viewHolder.itemView, elevationPx);
        } else if (absoluteDx == 0) {
          ViewCompat.setElevation(viewHolder.itemView, 0f);
        }

        viewHolder.itemView.setTranslationX(dX);
      } else {
        super.onChildDraw(canvas, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive);
      }
    }

    @Override
    public void clearView(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
      super.clearView(recyclerView, viewHolder);

      // Always drop gesture state, even if the view (and its animator) is already
      // gone; a stale lastTouched could otherwise fire a swipe for a recycled row.
      lastTouched         = null;
      cachedDrawThreadId  = -1;
      cachedDrawAction    = null;
      cachedIcon          = null;
      cachedLabel         = null;

      if (itemAnimator == null) {
        return;
      }

      ViewCompat.setElevation(viewHolder.itemView, 0);

      View view = getView();
      if (view != null) {
        itemAnimator.postDisable(view.getHandler());
      } else {
        itemAnimator.disable();
      }
    }
  }

  private final class VoiceNotePlayerViewListener implements VoiceNotePlayerView.Listener {

    @Override
    public void onCloseRequested(@NonNull Uri uri) {
      if (voiceNotePlayerViewStub.resolved()) {
        mediaControllerOwner.getVoiceNoteMediaController().stopPlaybackAndReset(uri);
      }
    }

    @Override
    public void onSpeedChangeRequested(@NonNull Uri uri, float speed) {
      mediaControllerOwner.getVoiceNoteMediaController().setPlaybackSpeed(uri, speed);
    }

    @Override
    public void onPlay(@NonNull Uri uri, long messageId, double position) {
      mediaControllerOwner.getVoiceNoteMediaController().startSinglePlayback(uri, messageId, position);
    }

    @Override
    public void onPause(@NonNull Uri uri) {
      mediaControllerOwner.getVoiceNoteMediaController().pausePlayback(uri);
    }

    @Override
    public void onNavigateToMessage(long threadId, @NonNull RecipientId threadRecipientId, @NonNull RecipientId senderId, long messageSentAt, long messagePositionInThread) {
      MainNavigator.get(requireActivity()).goToConversation(threadRecipientId, threadId, ThreadTable.DistributionTypes.DEFAULT, (int) messagePositionInThread);
    }
  }

  private class ContactSearchClickCallbacks implements ConversationListSearchAdapter.ConversationListSearchClickCallbacks {

    @Override
    public void onThreadClicked(@NonNull View view, @NonNull ContactSearchData.Thread thread, boolean isSelected) {
      onConversationClicked(thread.getThreadWithRecipient());
    }

    @Override
    public boolean onThreadLongClicked(@NonNull View view, @NonNull ContactSearchData.Thread thread) {
      return showConversationContextMenu(new Conversation(thread.getThreadWithRecipient()), view, true);
    }

    @Override
    public void onMessageClicked(@NonNull View view, @NonNull ContactSearchData.Message thread, boolean isSelected) {
      ConversationListFragment.this.onMessageClicked(thread.getMessageResult());
    }

    @Override
    public void onGroupWithMembersClicked(@NonNull View view, @NonNull ContactSearchData.GroupWithMembers groupWithMembers, boolean isSelected) {
      onContactClicked(Recipient.resolved(groupWithMembers.getGroupRecord().getRecipientId()));
    }

    @Override
    public void onClearFilterClicked() {
      onClearFilterClick();
    }

    @Override
    public void onStoryClicked(@NonNull View view, @NonNull ContactSearchData.Story story, boolean isSelected) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void onKnownRecipientClicked(@NonNull View view, @NonNull ContactSearchData.KnownRecipient knownRecipient, boolean isSelected) {
      onContactClicked(knownRecipient.getRecipient());
    }

    @Override
    public void onExpandClicked(@NonNull ContactSearchData.Expand expand) {
      contactSearchViewModel.expandSection(expand.getSectionKey());
    }

    @Override
    public void onUnknownRecipientClicked(@NonNull View view, @NonNull ContactSearchData.UnknownRecipient unknownRecipient, boolean isSelected) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void onChatTypeClicked(@NonNull View view, @NonNull ContactSearchData.ChatTypeRow chatTypeRow, boolean isSelected) {
      throw new UnsupportedOperationException();
    }
  }

  private class ChatListBackHandler extends OnBackPressedCallback {

    public ChatListBackHandler(boolean enabled) {
      super(enabled);
    }

    @Override
    public void handleOnBackPressed() {
      closeSearchIfOpen();
    }
  }

  public interface Callback extends Material3OnScrollHelperBinder {
    void updateProxyStatus(@NonNull WebSocketConnectionState state);

    void onMultiSelectStarted();

    void onMultiSelectFinished();
  }

}


