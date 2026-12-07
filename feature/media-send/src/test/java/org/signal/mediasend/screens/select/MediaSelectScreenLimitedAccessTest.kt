/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.mediasend.screens.select

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.paging.LoadState
import androidx.paging.LoadStates
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.media.Media
import org.signal.core.models.media.MediaFolder
import org.signal.core.ui.CoreUiDependenciesRule
import org.signal.core.ui.compose.theme.SignalTheme
import org.signal.mediasend.MediaSendDependenciesRule
import org.signal.mediasend.R

/**
 * Covers when a folder opened with selected-photos access shows the call to share more, which is once a load has
 * finished and found nothing, and from then on through any reload.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w400dp-h800dp")
class MediaSelectScreenLimitedAccessTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @get:Rule
  val coreUiDependenciesRule = CoreUiDependenciesRule(ApplicationProvider.getApplicationContext())

  @get:Rule
  val mediaSendDependenciesRule = MediaSendDependenciesRule(ApplicationProvider.getApplicationContext())

  private val noMediaFound: String = ApplicationProvider.getApplicationContext<Application>().getString(R.string.MediaSelectScreen__no_photos_or_videos_found)
  private val limitedAccess: String = ApplicationProvider.getApplicationContext<Application>().getString(R.string.MediaSelectScreen__signal_has_limited_access)

  @Test
  fun `Given selected photos access, when the folder is still loading, then there is no call to share more`() {
    setContent(PagingData.empty(sourceLoadStates = loadStates(refresh = LoadState.Loading)))

    composeTestRule.onNodeWithText(noMediaFound).assertDoesNotExist()
    composeTestRule.onNodeWithText(limitedAccess).assertIsDisplayed()
  }

  @Test
  fun `Given selected photos access, when the folder fails to load, then there is no call to share more`() {
    setContent(PagingData.empty(sourceLoadStates = loadStates(refresh = LoadState.Error(IllegalStateException()))))

    composeTestRule.onNodeWithText(noMediaFound).assertDoesNotExist()
    composeTestRule.onNodeWithText(limitedAccess).assertIsDisplayed()
  }

  @Test
  fun `Given selected photos access, when the folder loads empty, then the call to share more is shown`() {
    setContent(emptyFolder())

    composeTestRule.onNodeWithText(noMediaFound).assertIsDisplayed()
  }

  @Test
  fun `Given selected photos access and an empty folder, when it reloads, then the call to share more stays`() {
    val pagingData = MutableStateFlow(emptyFolder())
    setContent(pagingData)

    pagingData.value = PagingData.empty(sourceLoadStates = loadStates(refresh = LoadState.Loading))
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText(noMediaFound).assertIsDisplayed()
  }

  @Test
  fun `Given selected photos access, when no media is passed in, then the call to share more is shown`() {
    composeTestRule.setContent {
      SignalTheme {
        Box(modifier = Modifier.size(400.dp, 800.dp)) {
          MediaSelectScreen(state = partialAccessState(), onEvent = {})
        }
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText(noMediaFound).assertIsDisplayed()
  }

  private fun emptyFolder(): PagingData<Media> {
    return PagingData.empty(sourceLoadStates = loadStates(refresh = LoadState.NotLoading(endOfPaginationReached = true)))
  }

  private fun partialAccessState(): MediaSelectState {
    return MediaSelectState.Files(
      selectedMediaFolder = FOLDER,
      selectedMedia = emptyList(),
      mediaPermissions = MediaPermissions.PARTIAL
    )
  }

  private fun loadStates(refresh: LoadState): LoadStates {
    return LoadStates(
      refresh = refresh,
      prepend = LoadState.NotLoading(endOfPaginationReached = true),
      append = LoadState.NotLoading(endOfPaginationReached = true)
    )
  }

  private fun setContent(pagingData: PagingData<Media>) {
    setContent(MutableStateFlow(pagingData))
  }

  private fun setContent(pagingData: Flow<PagingData<Media>>) {
    composeTestRule.setContent {
      SignalTheme {
        Box(modifier = Modifier.size(400.dp, 800.dp)) {
          MediaSelectScreen(
            state = partialAccessState(),
            mediaItems = pagingData.collectAsLazyPagingItems(),
            onEvent = {}
          )
        }
      }
    }

    composeTestRule.waitForIdle()
  }

  private companion object {
    private val FOLDER = MediaFolder(
      thumbnailUri = "content://folder".toUri(),
      title = "Camera",
      itemCount = 0,
      bucketId = "bucket",
      folderType = MediaFolder.FolderType.CAMERA
    )
  }
}
