/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.mediasend.screens.select

import android.app.Application
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.unmockkConstructor
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.media.MediaFolder
import org.signal.mediasend.MediaSendDependenciesRule
import org.signal.mediasend.MediaSendFlowState
import org.signal.mediasend.MediaSendRepository

/**
 * Covers when the select screen reads the media store: once when it opens, again each time it comes back after
 * leaving view, and again when a permission request resolves.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class MediaSelectViewModelTest {

  companion object {
    private val FOLDER = MediaFolder(
      thumbnailUri = "content://media/external/images/media/1".toUri(),
      title = "Camera",
      itemCount = 1,
      bucketId = "bucket",
      folderType = MediaFolder.FolderType.CAMERA
    )

    private val OTHER_FOLDER = MediaFolder(
      thumbnailUri = "content://media/external/images/media/2".toUri(),
      title = "Downloads",
      itemCount = 1,
      bucketId = "other",
      folderType = MediaFolder.FolderType.NORMAL
    )
  }

  @get:Rule
  val mediaSendDependenciesRule = MediaSendDependenciesRule(ApplicationProvider.getApplicationContext())

  private val testDispatcher = StandardTestDispatcher()
  private val repository: MediaSendRepository = mockk(relaxed = true)

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
    mockkObject(MediaPermissions.Companion)
    every { MediaPermissions.current() } returns MediaPermissions.FULL
    mockkConstructor(MediaPermissionController::class)
    coEvery { anyConstructed<MediaPermissionController>().request(any()) } returns false
  }

  @After
  fun tearDown() {
    unmockkConstructor(MediaPermissionController::class)
    unmockkObject(MediaPermissions.Companion)
    Dispatchers.resetMain()
  }

  @Test
  fun `when the folder list opens and first resumes, then the folders are read once`() = runTest {
    val viewModel = createViewModel(mediaFolder = null)

    viewModel.onEvent(MediaSelectScreenEvents.Resumed)
    advanceUntilIdle()

    coVerify(exactly = 1) { repository.getFolders() }
  }

  @Test
  fun `when the folder list resumes after pausing, then the folders are read again`() = runTest {
    val viewModel = createViewModel(mediaFolder = null)

    viewModel.onEvent(MediaSelectScreenEvents.Resumed)
    advanceUntilIdle()
    viewModel.onEvent(MediaSelectScreenEvents.Paused)
    viewModel.onEvent(MediaSelectScreenEvents.Resumed)
    advanceUntilIdle()

    coVerify(exactly = 2) { repository.getFolders() }
  }

  @Test
  fun `when the folder list resumes without having paused, then the folders are not read again`() = runTest {
    val viewModel = createViewModel(mediaFolder = null)

    viewModel.onEvent(MediaSelectScreenEvents.Resumed)
    viewModel.onEvent(MediaSelectScreenEvents.Resumed)
    advanceUntilIdle()

    coVerify(exactly = 1) { repository.getFolders() }
  }

  @Test
  fun `when the folder list pauses before its first resume, then the folders are read again on resume`() = runTest {
    val viewModel = createViewModel(mediaFolder = null)
    advanceUntilIdle()

    viewModel.onEvent(MediaSelectScreenEvents.Paused)
    viewModel.onEvent(MediaSelectScreenEvents.Resumed)
    advanceUntilIdle()

    coVerify(exactly = 2) { repository.getFolders() }
  }

  @Test
  fun `when a folder opens and first resumes, then its contents are read once`() = runTest {
    val viewModel = createViewModel(mediaFolder = FOLDER)

    viewModel.onEvent(MediaSelectScreenEvents.Resumed)
    advanceUntilIdle()

    coVerify(exactly = 1) { repository.getMedia(FOLDER.bucketId) }
  }

  @Test
  fun `when a folder resumes after pausing, then its contents are read again`() = runTest {
    val viewModel = createViewModel(mediaFolder = FOLDER)

    viewModel.onEvent(MediaSelectScreenEvents.Resumed)
    advanceUntilIdle()
    viewModel.onEvent(MediaSelectScreenEvents.Paused)
    viewModel.onEvent(MediaSelectScreenEvents.Resumed)
    advanceUntilIdle()

    coVerify(exactly = 2) { repository.getMedia(FOLDER.bucketId) }
  }

  @Test
  fun `when an older read finishes after a newer one, then the newer read's folders are shown`() = runTest {
    val slowRead = CompletableDeferred<List<MediaFolder>>()
    val reads = ArrayDeque(listOf(slowRead, CompletableDeferred(listOf(FOLDER))))
    coEvery { repository.getFolders() } coAnswers { reads.removeFirst().await() }

    val viewModel = createViewModel(mediaFolder = null)
    advanceUntilIdle()

    viewModel.onEvent(MediaSelectScreenEvents.Paused)
    viewModel.onEvent(MediaSelectScreenEvents.Resumed)
    advanceUntilIdle()

    slowRead.complete(listOf(OTHER_FOLDER))
    advanceUntilIdle()

    assertEquals(listOf(FOLDER), (viewModel.state.value as MediaSelectState.Folders).mediaFolders)
  }

  @Test
  fun `when a permission request resolves without pausing, then the folders are read again`() = runTest {
    every { MediaPermissions.current() } returns MediaPermissions.NONE
    val viewModel = createViewModel(mediaFolder = null)
    advanceUntilIdle()

    every { MediaPermissions.current() } returns MediaPermissions.FULL
    viewModel.onEvent(MediaSelectScreenEvents.RequestMediaPermissions)
    advanceUntilIdle()

    coVerify(exactly = 2) { repository.getFolders() }
    assertEquals(MediaPermissions.FULL, viewModel.state.value.mediaPermissions)
  }

  private fun createViewModel(mediaFolder: MediaFolder?): MediaSelectViewModel {
    return MediaSelectViewModel(
      parentState = MutableStateFlow(MediaSendFlowState()),
      parentEventEmitter = {},
      mediaFolder = mediaFolder,
      selectionAdditions = emptyFlow(),
      repository = repository
    )
  }
}
