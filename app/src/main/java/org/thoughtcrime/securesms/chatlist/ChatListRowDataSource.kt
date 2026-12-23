/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import org.signal.paging.PagedDataSource
import org.thoughtcrime.securesms.conversationlist.model.Conversation

/**
 * Pages [ChatListRow]s out of a source of [Conversation]s, mapping each page as it is loaded so that the work
 * stays on the paging thread.
 */
class ChatListRowDataSource(
  private val delegate: PagedDataSource<Long, Conversation>,
  private val map: (Conversation) -> ChatListRow
) : PagedDataSource<Long, ChatListRow?> {

  override fun size(): Int = delegate.size()

  override fun load(start: Int, length: Int, totalSize: Int, cancellationSignal: PagedDataSource.CancellationSignal): List<ChatListRow?> {
    return delegate.load(start, length, totalSize, cancellationSignal).map(map)
  }

  override fun load(key: Long?): ChatListRow? {
    throw UnsupportedOperationException("Not implemented!")
  }

  override fun getKey(data: ChatListRow): Long = data.key
}
