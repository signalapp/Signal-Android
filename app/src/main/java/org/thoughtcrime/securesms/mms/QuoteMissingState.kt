/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.mms

/**
 * Which parts of a quote could not be found locally. Stored in the quote_missing column by [code].
 */
enum class QuoteMissingState(val code: Int) {
  None(0),
  Original(1),

  /** The quote named a group that was unknown when the message was stored, so the original could not be looked up either. */
  OriginalAndGroup(2);

  companion object {
    @JvmStatic
    fun fromCode(code: Int): QuoteMissingState {
      return entries.firstOrNull { it.code == code } ?: Original
    }
  }
}
