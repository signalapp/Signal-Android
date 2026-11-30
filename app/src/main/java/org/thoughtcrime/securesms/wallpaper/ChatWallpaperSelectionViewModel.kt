/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.wallpaper

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.thoughtcrime.securesms.util.adapter.mapping.MappingModel

class ChatWallpaperSelectionViewModel(private val dimInDarkTheme: Boolean) : ViewModel() {

  private val internalWallpapers = MutableStateFlow<List<MappingModel<*>>>(emptyList())

  val wallpapers: StateFlow<List<MappingModel<*>>> = internalWallpapers

  fun refreshWallpaper() {
    ChatWallpaperRepository.getAllWallpaper(dimInDarkTheme) { wallpapers ->
      internalWallpapers.value = wallpapers.map { ChatWallpaperSelectionMappingModel(it) }
    }
  }
}
