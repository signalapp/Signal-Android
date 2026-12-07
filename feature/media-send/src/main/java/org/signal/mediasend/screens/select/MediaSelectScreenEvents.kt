/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.mediasend.screens.select

import org.signal.core.models.media.Media
import org.signal.core.models.media.MediaFolder
import org.signal.mediasend.MediaSendFlowState
import org.signal.mediasend.gallery.GridMedia

sealed interface MediaSelectScreenEvents {

  /** The parent flow's state changed and needs to be merged into this screen's state. */
  data class ParentStateChanged(val parentState: MediaSendFlowState) : MediaSelectScreenEvents {
    // The parent's state carries the message the user is typing and every item they have picked. Only the parts this
    // screen reads are worth logging, and they are the only parts safe to.
    override fun toString(): String = "ParentStateChanged(selectedMedia=${parentState.selectedMedia.size}, isSelectionRejected=${parentState.isSelectionRejected})"
  }

  /** The screen has stopped what the refusal was meant to stop, so the flow can drop it. */
  data object SelectionRejectionShown : MediaSelectScreenEvents

  data class FolderClick(val mediaFolder: MediaFolder?) : MediaSelectScreenEvents
  data class MediaClick(val media: Media) : MediaSelectScreenEvents

  /** A run of tiles covered by a drag across the grid. Batched, since a drag can cross many tiles in a single frame. */
  data class MediaSelected(val media: GridMedia) : MediaSelectScreenEvents

  /** A run of tiles that a drag has retracted back over, undoing its own selection. */
  data class MediaUnselected(val media: GridMedia) : MediaSelectScreenEvents

  data class SetFocusedMedia(val media: Media) : MediaSelectScreenEvents
  data class ReorderSelectedMedia(val fromIndex: Int, val toIndex: Int) : MediaSelectScreenEvents
  data object NavigateToEdit : MediaSelectScreenEvents
  data object NavigateToCamera : MediaSelectScreenEvents
  data object NavigateBack : MediaSelectScreenEvents

  /** The screen came back into view, e.g. from app settings or the system permission prompt. */
  data object Resumed : MediaSelectScreenEvents

  /** The screen left view. What it shows can be out of date by the time it comes back. */
  data object Paused : MediaSelectScreenEvents

  /** The up-front "Allow access" ask, made when we cannot read anything at all. */
  data object RequestMediaPermissions : MediaSelectScreenEvents

  /** Re-ask while holding selected-photos access, so the user can widen what we can see. */
  data object SelectMorePhotos : MediaSelectScreenEvents
}
