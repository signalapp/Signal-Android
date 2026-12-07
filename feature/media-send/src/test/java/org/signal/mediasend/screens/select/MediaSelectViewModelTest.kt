/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.mediasend.screens.select

import android.app.Application
import androidx.core.net.toUri
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.PagingDataEvent
import androidx.paging.PagingDataPresenter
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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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
import org.signal.core.models.media.Media
import org.signal.core.models.media.MediaFolder
import org.signal.mediasend.MediaSendDependenciesRule
import org.signal.mediasend.MediaSendFlowEvent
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

    private val MEDIA: List<Media> = (0 until 4).map { index ->
      Media(
        uri = "content://media/$index".toUri(),
        contentType = "image/jpeg",
        date = index.toLong(),
        width = 100,
        height = 100,
        size = 1024,
        duration = 0,
        isBorderless = false,
        isVideoGif = false,
        bucketId = "bucket",
        caption = null,
        transformProperties = null,
        fileName = "media_$index.jpg"
      )
    }
  }

  @get:Rule
  val mediaSendDependenciesRule = MediaSendDependenciesRule(ApplicationProvider.getApplicationContext())

  private val testDispatcher = StandardTestDispatcher()
  private val repository: MediaSendRepository = mockk(relaxed = true)
  private val parentEvents = mutableListOf<MediaSendFlowEvent>()

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
    mockkObject(MediaPermissions.Companion)
    every { MediaPermissions.current() } returns MediaPermissions.FULL
    mockkConstructor(MediaPermissionController::class)
    coEvery { anyConstructed<MediaPermissionController>().request(any()) } returns false
    coEvery { repository.getMediaCount(any()) } returns 0
    coEvery { repository.getMediaPage(any(), any(), any()) } returns emptyList()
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
    presentMedia(viewModel)

    viewModel.onEvent(MediaSelectScreenEvents.Resumed)
    runCurrent()

    coVerify(exactly = 1) { repository.getMediaCount(FOLDER.bucketId) }
  }

  @Test
  fun `when a folder resumes after pausing with full access, then its contents are not read again`() = runTest {
    val viewModel = createViewModel(mediaFolder = FOLDER)
    presentMedia(viewModel)

    viewModel.onEvent(MediaSelectScreenEvents.Resumed)
    runCurrent()
    viewModel.onEvent(MediaSelectScreenEvents.Paused)
    viewModel.onEvent(MediaSelectScreenEvents.Resumed)
    runCurrent()

    coVerify(exactly = 1) { repository.getMediaCount(FOLDER.bucketId) }
  }

  @Test
  fun `when a folder resumes after pausing with selected photos access, then its contents are read again`() = runTest {
    every { MediaPermissions.current() } returns MediaPermissions.PARTIAL
    val viewModel = createViewModel(mediaFolder = FOLDER)
    presentMedia(viewModel)

    viewModel.onEvent(MediaSelectScreenEvents.Resumed)
    runCurrent()
    viewModel.onEvent(MediaSelectScreenEvents.Paused)
    viewModel.onEvent(MediaSelectScreenEvents.Resumed)
    runCurrent()

    coVerify(exactly = 2) { repository.getMediaCount(FOLDER.bucketId) }
  }

  @Test
  fun `when a folder resumes after pausing and access became full, then its contents are read again`() = runTest {
    every { MediaPermissions.current() } returns MediaPermissions.PARTIAL
    val viewModel = createViewModel(mediaFolder = FOLDER)
    presentMedia(viewModel)

    viewModel.onEvent(MediaSelectScreenEvents.Resumed)
    runCurrent()
    every { MediaPermissions.current() } returns MediaPermissions.FULL
    viewModel.onEvent(MediaSelectScreenEvents.Paused)
    viewModel.onEvent(MediaSelectScreenEvents.Resumed)
    runCurrent()

    coVerify(exactly = 2) { repository.getMediaCount(FOLDER.bucketId) }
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

  @Test
  fun `when a drag selects tiles that have not loaded, then they are read by position and selected in order`() = runTest {
    coEvery { repository.getMediaPage(FOLDER.bucketId, 1, 2) } returns listOf(MEDIA[1], MEDIA[2])
    val viewModel = createViewModel(mediaFolder = FOLDER)

    viewModel.onEvent(MediaSelectScreenEvents.MediaSelected(linkedMapOf(0 to MEDIA[0], 1 to null, 2 to null, 3 to MEDIA[3])))
    advanceUntilIdle()

    assertEquals(listOf(MediaSendFlowEvent.AddMedia(linkedSetOf(MEDIA[0], MEDIA[1], MEDIA[2], MEDIA[3]))), parentEvents)
    assertEquals(MEDIA, (parentEvents.single() as MediaSendFlowEvent.AddMedia).media.toList())
  }

  @Test
  fun `when a drag unselects tiles that have all loaded, then the media store is not read`() = runTest {
    val viewModel = createViewModel(mediaFolder = FOLDER)

    viewModel.onEvent(MediaSelectScreenEvents.MediaUnselected(mapOf(2 to MEDIA[2])))
    advanceUntilIdle()

    assertEquals(listOf(MediaSendFlowEvent.RemoveMedia(setOf(MEDIA[2]))), parentEvents)
    coVerify(exactly = 0) { repository.getMediaPage(any(), any(), any()) }
  }

  @Test
  fun `when a drag's unloaded tiles fail to load, then only its loaded tiles are selected and later events still run`() = runTest {
    coEvery { repository.getMediaPage(FOLDER.bucketId, 1, 1) } throws IllegalStateException("provider failed")
    val viewModel = createViewModel(mediaFolder = FOLDER)

    viewModel.onEvent(MediaSelectScreenEvents.MediaSelected(linkedMapOf(0 to MEDIA[0], 1 to null)))
    viewModel.onEvent(MediaSelectScreenEvents.MediaUnselected(mapOf(0 to MEDIA[0])))
    advanceUntilIdle()

    assertEquals(
      listOf(MediaSendFlowEvent.AddMedia(setOf(MEDIA[0])), MediaSendFlowEvent.RemoveMedia(setOf(MEDIA[0]))),
      parentEvents
    )
  }

  @Test
  fun `when a folder's view model is cleared, then its media observer is unregistered`() = runTest {
    var registered = 0
    every { repository.observeMediaChanges(any()) } answers {
      registered++
      val unregister: () -> Unit = { registered-- }
      unregister
    }
    val store = ViewModelStore()
    val viewModel = ViewModelProvider.create(
      store,
      viewModelFactory { initializer { createViewModel(mediaFolder = FOLDER) } }
    )[MediaSelectViewModel::class]
    presentMedia(viewModel)
    runCurrent()
    assertEquals(1, registered)

    store.clear()

    assertEquals(0, registered)
  }

  private fun createViewModel(mediaFolder: MediaFolder?): MediaSelectViewModel {
    return MediaSelectViewModel(
      parentState = MutableStateFlow(MediaSendFlowState()),
      parentEventEmitter = { parentEvents += it },
      mediaFolder = mediaFolder,
      selectionAdditions = emptyFlow(),
      repository = repository
    )
  }

  /**
   * Collects [MediaSelectViewModel.media] the way the grid does, so the pager loads. Each paging source counts the
   * folder once. Runs in backgroundScope, which advanceUntilIdle skips, so advance with runCurrent.
   */
  private fun TestScope.presentMedia(viewModel: MediaSelectViewModel) {
    val presenter = object : PagingDataPresenter<Media>() {
      override suspend fun presentPagingDataEvent(event: PagingDataEvent<Media>) = Unit
    }

    backgroundScope.launch {
      viewModel.media.collectLatest { presenter.collectFrom(it) }
    }
  }
}
