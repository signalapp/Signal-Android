/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.mediasend.screens.select

import android.app.Application
import androidx.core.net.toUri
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.media.Media
import org.signal.mediasend.MediaSendRepository

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class MediaSelectPagingSourceTest {

  companion object {
    private const val BUCKET_ID = "bucket"

    private fun media(index: Int): Media {
      return Media(
        uri = "content://media/$index".toUri(),
        contentType = "image/jpeg",
        date = index.toLong(),
        width = 100,
        height = 100,
        size = 1024,
        duration = 0,
        isBorderless = false,
        isVideoGif = false,
        bucketId = BUCKET_ID,
        caption = null,
        transformProperties = null,
        fileName = null
      )
    }
  }

  private val repository: MediaSendRepository = mockk()
  private val onMediaChange = slot<() -> Unit>()
  private val stopObserving: () -> Unit = mockk(relaxed = true)

  @Before
  fun setUp() {
    every { repository.observeMediaChanges(capture(onMediaChange)) } returns stopObserving
  }

  @Test
  fun `when a page comes back short, then nothing is left to load after it`() = runTest {
    coEvery { repository.getMediaCount(BUCKET_ID) } returns 10
    coEvery { repository.getMediaPage(BUCKET_ID, 0, 4) } returns (0 until 2).map(::media)

    val page = MediaSelectPagingSource(repository, BUCKET_ID).load(refresh(loadSize = 4)) as PagingSource.LoadResult.Page

    assertEquals(0, page.itemsAfter)
    assertNull(page.nextKey)
  }

  @Test
  fun `when a full page comes back, then the rest of the folder is left to load after it`() = runTest {
    coEvery { repository.getMediaCount(BUCKET_ID) } returns 10
    coEvery { repository.getMediaPage(BUCKET_ID, 0, 4) } returns (0 until 4).map(::media)

    val page = MediaSelectPagingSource(repository, BUCKET_ID).load(refresh(loadSize = 4)) as PagingSource.LoadResult.Page

    assertEquals(6, page.itemsAfter)
    assertEquals(4, page.nextKey)
  }

  @Test
  fun `when the user scrolls up past what is loaded, then the page before it is loaded`() = runTest {
    givenFolderOf(100)

    val page = MediaSelectPagingSource(repository, BUCKET_ID).load(prepend(key = 60, loadSize = 40)) as PagingSource.LoadResult.Page

    assertEquals((20 until 60).map(::media), page.data)
    assertEquals(20, page.prevKey)
    assertEquals(20, page.itemsBefore)
  }

  @Test
  fun `when the user scrolls up near the top, then only the items above the loaded ones are loaded`() = runTest {
    givenFolderOf(100)

    val page = MediaSelectPagingSource(repository, BUCKET_ID).load(prepend(key = 10, loadSize = 40)) as PagingSource.LoadResult.Page

    assertEquals((0 until 10).map(::media), page.data)
    assertNull(page.prevKey)
    assertEquals(0, page.itemsBefore)
  }

  @Test
  fun `when the user scrolls down past what is loaded, then the page after it is loaded`() = runTest {
    givenFolderOf(100)

    val page = MediaSelectPagingSource(repository, BUCKET_ID).load(append(key = 40, loadSize = 20)) as PagingSource.LoadResult.Page

    assertEquals((40 until 60).map(::media), page.data)
    assertEquals(40, page.prevKey)
    assertEquals(60, page.nextKey)
    assertEquals(40, page.itemsBefore)
    assertEquals(40, page.itemsAfter)
  }

  @Test
  fun `when a reload starts near the end, then a full page ending at the last item is loaded`() = runTest {
    givenFolderOf(100)

    val page = MediaSelectPagingSource(repository, BUCKET_ID).load(refresh(key = 90, loadSize = 40)) as PagingSource.LoadResult.Page

    assertEquals((60 until 100).map(::media), page.data)
    assertEquals(60, page.itemsBefore)
    assertEquals(0, page.itemsAfter)
    assertNull(page.nextKey)
  }

  @Test
  fun `when a source loads several pages, then the folder is counted once`() = runTest {
    givenFolderOf(100)
    val source = MediaSelectPagingSource(repository, BUCKET_ID)

    source.load(refresh(loadSize = 20))
    source.load(append(key = 20, loadSize = 20))
    source.load(append(key = 40, loadSize = 20))

    coVerify(exactly = 1) { repository.getMediaCount(BUCKET_ID) }
  }

  @Test
  fun `when the pager reloads, then it reloads centred on where the user is`() {
    val source = MediaSelectPagingSource(repository, BUCKET_ID)

    assertEquals(40, source.getRefreshKey(pagingState(anchorPosition = 100, initialLoadSize = 120)))
  }

  @Test
  fun `when the pager reloads near the top, then it reloads from the first item`() {
    val source = MediaSelectPagingSource(repository, BUCKET_ID)

    assertEquals(0, source.getRefreshKey(pagingState(anchorPosition = 10, initialLoadSize = 120)))
  }

  @Test
  fun `when the pager reloads before anything was shown, then it reloads from the start`() {
    val source = MediaSelectPagingSource(repository, BUCKET_ID)

    assertNull(source.getRefreshKey(pagingState(anchorPosition = null, initialLoadSize = 120)))
  }

  @Test
  fun `when reading the media store fails, then the load reports an error instead of throwing`() = runTest {
    coEvery { repository.getMediaCount(BUCKET_ID) } throws SecurityException("No access")

    val result = MediaSelectPagingSource(repository, BUCKET_ID).load(refresh(loadSize = 4))

    assertTrue(result is PagingSource.LoadResult.Error)
  }

  @Test
  fun `when the media store reports a change, then the source is invalidated`() {
    val source = MediaSelectPagingSource(repository, BUCKET_ID)

    onMediaChange.captured.invoke()

    assertTrue(source.invalid)
  }

  @Test
  fun `when the source is invalidated, then it stops observing the media store`() {
    val source = MediaSelectPagingSource(repository, BUCKET_ID)

    source.invalidate()

    verify(exactly = 1) { stopObserving.invoke() }
  }

  /** A folder of [size] items, newest first, that serves any slice of itself. */
  private fun givenFolderOf(size: Int) {
    coEvery { repository.getMediaCount(BUCKET_ID) } returns size
    coEvery { repository.getMediaPage(BUCKET_ID, any(), any()) } answers {
      val offset = secondArg<Int>()
      val limit = thirdArg<Int>()
      (offset until minOf(offset + limit, size)).map(::media)
    }
  }

  private fun refresh(loadSize: Int, key: Int? = null): PagingSource.LoadParams<Int> {
    return PagingSource.LoadParams.Refresh(key = key, loadSize = loadSize, placeholdersEnabled = true)
  }

  private fun prepend(key: Int, loadSize: Int): PagingSource.LoadParams<Int> {
    return PagingSource.LoadParams.Prepend(key = key, loadSize = loadSize, placeholdersEnabled = true)
  }

  private fun append(key: Int, loadSize: Int): PagingSource.LoadParams<Int> {
    return PagingSource.LoadParams.Append(key = key, loadSize = loadSize, placeholdersEnabled = true)
  }

  private fun pagingState(anchorPosition: Int?, initialLoadSize: Int): PagingState<Int, Media> {
    return PagingState(
      pages = emptyList(),
      anchorPosition = anchorPosition,
      config = PagingConfig(pageSize = 60, initialLoadSize = initialLoadSize, enablePlaceholders = true),
      leadingPlaceholderCount = 0
    )
  }
}
