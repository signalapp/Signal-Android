/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import android.net.Uri
import androidx.annotation.ColorInt
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.fonts.SignalSymbols
import org.signal.uicomponents.styledtext.StyledString

/**
 * The summary of a chat's newest message, as shown under its name.
 *
 * @param text What happened or what was said, already styled.
 * @param glyph Leads the text for the kinds of update that have a symbol.
 * @param sender Who said it, for messages in a group.
 * @param lightTint The colour an update asks to be shown in on a light theme, or 0 for the usual colour.
 * @param darkTint The same, for a dark theme.
 * @param thumbnailUri The message's media, shown in miniature between [sender] and the text once it has loaded.
 * @param thumbnailText [text] without the emoji that stands in for the media, for showing beside the thumbnail.
 * @param referencedRecipientIds The people [text] and [sender] name, whose names it would need working out again for
 * if they changed.
 */
data class ChatListSnippet(
  val text: StyledString = StyledString(""),
  val glyph: SignalSymbols.Glyph? = null,
  val sender: String? = null,
  @param:ColorInt val lightTint: Int = 0,
  @param:ColorInt val darkTint: Int = 0,
  val thumbnailUri: Uri? = null,
  val thumbnailText: StyledString? = null,
  val referencedRecipientIds: Set<RecipientId> = emptySet()
) {
  override fun toString(): String {
    return "ChatListSnippet(text=$text, glyph=$glyph, hasSender=${sender != null}, hasThumbnail=${thumbnailUri != null})"
  }
}
