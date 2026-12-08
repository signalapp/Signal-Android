/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.mediakeyboard.screens.sticker

import org.signal.mediakeyboard.data.KeyboardSticker
import org.signal.mediakeyboard.data.KeyboardStickerPack

sealed interface StickerPageScreenEvents {
  data object Initialize : StickerPageScreenEvents

  /** @param searchQuery The search the packs answer, or empty when they are the installed packs. */
  data class PacksUpdated(val packs: List<KeyboardStickerPack>, val searchQuery: String = "") : StickerPageScreenEvents

  data class PackSelected(val packId: String) : StickerPageScreenEvents
  data class VisiblePackChanged(val packId: String) : StickerPageScreenEvents
  data object ScrollTargetConsumed : StickerPageScreenEvents
  data class StickerLongPressed(val sticker: KeyboardSticker, val isInFavorites: Boolean = false) : StickerPageScreenEvents
  data class StickerSendClicked(val sticker: KeyboardSticker) : StickerPageScreenEvents
  data object SearchClicked : StickerPageScreenEvents
  data class ViewStickerPackClicked(val packId: String, val packKey: String) : StickerPageScreenEvents
  data class SendStickerPackClicked(val packId: String, val packKey: String) : StickerPageScreenEvents
  data class RemoveStickerPackClicked(val packId: String, val packKey: String) : StickerPageScreenEvents
  data object RemoveStickerPackConfirmed : StickerPageScreenEvents
  data object RemoveStickerPackCanceled : StickerPageScreenEvents
  data object ClearRecentStickersClicked : StickerPageScreenEvents
  data object ClearRecentStickersConfirmed : StickerPageScreenEvents
  data object ClearRecentStickersCanceled : StickerPageScreenEvents
  data class AddStickerToFavoritesClicked(val sticker: KeyboardSticker) : StickerPageScreenEvents
  data class RemoveStickerFromFavoritesClicked(val sticker: KeyboardSticker) : StickerPageScreenEvents
  data object RemoveStickerFromFavoritesConfirmed : StickerPageScreenEvents
  data object RemoveStickerFromFavoritesCanceled : StickerPageScreenEvents
  data class MoveFavoriteToTopClicked(val sticker: KeyboardSticker) : StickerPageScreenEvents
}
