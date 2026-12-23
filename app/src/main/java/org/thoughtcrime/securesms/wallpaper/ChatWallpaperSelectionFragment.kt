/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.wallpaper

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.Toolbar
import androidx.core.os.bundleOf
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.setFragmentResult
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch
import org.signal.core.ui.viewModel
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.util.SystemWindowInsetsSetter
import org.thoughtcrime.securesms.wallpaper.crop.WallpaperImageSelectionContract
import org.signal.appsettings.R as AppSettingsR

/**
 * Lets the user pick a wallpaper, delivering the choice as a fragment result under [REQUEST_KEY].
 */
class ChatWallpaperSelectionFragment : Fragment(R.layout.chat_wallpaper_selection_fragment) {

  companion object {
    const val REQUEST_KEY = "ChatWallpaperSelectionFragment.wallpaper_selected"
    const val RESULT_WALLPAPER = "wallpaper"
  }

  private val args: ChatWallpaperSelectionFragmentArgs by lazy { ChatWallpaperSelectionFragmentArgs.fromBundle(requireArguments()) }
  private val viewModel: ChatWallpaperSelectionViewModel by viewModel { ChatWallpaperSelectionViewModel(args.dimInDarkTheme) }

  private val previewLauncher = registerForActivityResult(ChatWallpaperPreviewContract(), ::onPickResult)
  private val imageSelectionLauncher = registerForActivityResult(WallpaperImageSelectionContract(), ::onPickResult)

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    val toolbar: Toolbar = view.findViewById(R.id.toolbar)
    val chooseFromPhotos: View = view.findViewById(R.id.chat_wallpaper_choose_from_photos)
    val recyclerView: RecyclerView = view.findViewById(R.id.chat_wallpaper_recycler)

    toolbar.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
    SystemWindowInsetsSetter.attach(toolbar, viewLifecycleOwner, WindowInsetsCompat.Type.statusBars())

    recyclerView.clipToPadding = false
    SystemWindowInsetsSetter.attach(recyclerView, viewLifecycleOwner, WindowInsetsCompat.Type.navigationBars())

    chooseFromPhotos.setOnClickListener { imageSelectionLauncher.launch(args.recipientId) }

    toolbar.setTitle(AppSettingsR.string.preferences__chat_color_and_wallpaper)
    toolbar.setNavigationOnClickListener { findNavController().popBackStack() }

    val adapter = ChatWallpaperSelectionAdapter { chatWallpaper ->
      previewLauncher.launch(ChatWallpaperPreviewContract.Args(chatWallpaper, args.recipientId, args.dimInDarkTheme))
    }

    recyclerView.adapter = adapter

    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        viewModel.wallpapers.collect { adapter.submitList(it) }
      }
    }
  }

  override fun onResume() {
    super.onResume()
    viewModel.refreshWallpaper()
  }

  private fun onPickResult(result: ChatWallpaperPickResult) {
    when (result) {
      ChatWallpaperPickResult.Cancelled -> Unit
      is ChatWallpaperPickResult.Confirmed -> {
        setFragmentResult(REQUEST_KEY, bundleOf(RESULT_WALLPAPER to result.wallpaper))
        findNavController().popBackStack()
      }
    }
  }
}
