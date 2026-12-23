/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

/**
 * Works out when rows should slide to their new places rather than jump there.
 */
object ChatListRowMoves {

  /**
   * Whether going from [old] to [new] moved a row whose contents also changed, such as a chat that jumped to the top
   * because a message arrived in it. Rows that only shuffle around without changing do not count.
   */
  fun changedRowMoved(old: List<ChatListRow?>, new: List<ChatListRow?>): Boolean {
    if (old.isEmpty() || new.isEmpty()) {
      return false
    }

    val oldIndexes = HashMap<Long, Int>(old.size)
    old.forEachIndexed { index, row ->
      if (row != null) {
        oldIndexes[row.key] = index
      }
    }

    new.forEachIndexed { index, row ->
      if (row != null) {
        val oldIndex = oldIndexes[row.key]
        if (oldIndex != null && oldIndex != index && old[oldIndex] != row) {
          return true
        }
      }
    }

    return false
  }

  /**
   * The rows that going from [old] to [new] took away. Rows that have yet to load do not count: they are stood in
   * for, not removed.
   *
   * The same goes for a row that was loaded and no longer is. A list that reloads only loads around where it is being
   * looked at, so rows further off go back to being stood in for. A missing row therefore only counts as removed when
   * the place it was in is loaded in [new], which is how a row that is still there but out of sight is told apart from
   * one that has gone.
   */
  fun removedKeys(old: List<ChatListRow?>, new: List<ChatListRow?>): Set<Long> {
    if (old.isEmpty()) {
      return emptySet()
    }

    val newKeys = new.mapNotNullTo(HashSet(new.size)) { it?.key }
    val removed = HashSet<Long>()

    old.forEachIndexed { index, row ->
      val key = row?.key
      if (key != null && key !in newKeys && (new.isEmpty() || new[index.coerceAtMost(new.lastIndex)] != null)) {
        removed += key
      }
    }

    return removed
  }
}
