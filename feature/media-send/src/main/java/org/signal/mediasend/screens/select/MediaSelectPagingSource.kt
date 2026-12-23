/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.mediasend.screens.select

import androidx.paging.PagingSource
import androidx.paging.PagingState
import kotlinx.coroutines.CancellationException
import org.signal.core.models.media.Media
import org.signal.core.util.logging.Log
import org.signal.mediasend.MediaSendRepository

/**
 * Pages through one folder's media. The folder is counted up front so the grid can lay out placeholders for all of it.
 * Any change to the device's media invalidates the source, so the pager reloads around wherever the user is.
 */
internal class MediaSelectPagingSource(
  private val repository: MediaSendRepository,
  private val bucketId: String
) : PagingSource<Int, Media>() {

  companion object {
    private val TAG = Log.tag(MediaSelectPagingSource::class)
  }

  /** Safe to hold, since any change that could alter it also invalidates this source. */
  @Volatile
  private var totalCount: Int? = null

  init {
    registerInvalidatedCallback(repository.observeMediaChanges { invalidate() })
  }

  override val jumpingSupported: Boolean = true

  override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Media> {
    return try {
      loadPage(params)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Failed to load a page of media.", e)
      LoadResult.Error(e)
    }
  }

  override fun getRefreshKey(state: PagingState<Int, Media>): Int? {
    val anchor = state.anchorPosition ?: return null
    return (anchor - state.config.initialLoadSize / 2).coerceAtLeast(0)
  }

  private suspend fun loadPage(params: LoadParams<Int>): LoadResult<Int, Media> {
    val total = totalCount ?: repository.getMediaCount(bucketId).also { totalCount = it }
    val key = params.key ?: 0

    val offset = when (params) {
      is LoadParams.Prepend -> (key - params.loadSize).coerceAtLeast(0)
      is LoadParams.Append -> key
      is LoadParams.Refresh -> key.coerceAtMost((total - params.loadSize).coerceAtLeast(0))
    }
    val limit = if (params is LoadParams.Prepend) key - offset else params.loadSize

    val media = repository.getMediaPage(bucketId, offset, limit)
    val end = offset + media.size
    // A short page means the folder lost items since it was counted, so nothing is left after it to load.
    val isLastPage = media.size < limit || end >= total

    return LoadResult.Page(
      data = media,
      prevKey = if (offset > 0) offset else null,
      nextKey = if (isLastPage) null else end,
      itemsBefore = offset,
      itemsAfter = if (isLastPage) 0 else total - end
    )
  }
}
