/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.mediakeyboard

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEmpty
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.ui.CoreUiDependenciesRule
import org.signal.core.ui.compose.keyboard.KeyboardSheetController
import org.signal.core.ui.compose.keyboard.KeyboardSheetKey
import org.signal.core.ui.compose.keyboard.LocalKeyboardSheetController
import org.signal.core.ui.compose.theme.SignalTheme
import org.signal.core.util.Result
import org.signal.mediakeyboard.data.EmojiCategoryPage
import org.signal.mediakeyboard.data.EmojiKeyboardCategory
import org.signal.mediakeyboard.data.EmojiKeyboardRepository
import org.signal.mediakeyboard.data.GifFetchError
import org.signal.mediakeyboard.data.GifKeyboardRepository
import org.signal.mediakeyboard.data.GifPage
import org.signal.mediakeyboard.data.KeyboardEmoji
import org.signal.mediakeyboard.data.KeyboardStickerPack
import org.signal.mediakeyboard.data.MediaKeyboardRepository
import org.signal.mediakeyboard.data.StickerKeyboardRepository
import org.signal.remoteconfig.FakeRemoteConfigDependencies
import org.signal.remoteconfig.RemoteConfig

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MediaKeyboardTest {

  companion object {
    private val thumbsUp = KeyboardEmoji("👍", listOf("👍", "👍🏻", "👍🏼", "👍🏽", "👍🏾", "👍🏿"))
    private val burger = KeyboardEmoji("🍔")
  }

  @get:Rule
  val composeTestRule = createComposeRule()

  @get:Rule
  val coreUiDependenciesRule = CoreUiDependenciesRule(ApplicationProvider.getApplicationContext())

  private val actions = mutableListOf<MediaKeyboardAction>()

  @Before
  fun setUp() {
    RemoteConfig.initDependencies(FakeRemoteConfigDependencies())
    mockkObject(RemoteConfig)
    every { RemoteConfig.gifSearchAvailable } returns true
    every { RemoteConfig.internalUser } returns false
  }

  @After
  fun tearDown() {
    unmockkObject(RemoteConfig)
  }

  @Test
  fun `with the variation selector open in emoji search, tapping another result only closes the selector`() {
    val controller = KeyboardSheetController().apply {
      show(KeyboardSheetKey("media"))
      beginTextEntry()
    }

    composeTestRule.setContent {
      SignalTheme {
        CompositionLocalProvider(LocalKeyboardSheetController provides controller) {
          MediaKeyboard(repository = FakeRepository, onAction = { actions += it }, initialTab = MediaKeyboardTab.EMOJI)
        }
      }
    }

    composeTestRule.onNode(hasSetTextAction()).performTextInput("thumb")
    composeTestRule.waitUntil { composeTestRule.onAllNodesWithText(burger.canonical).fetchSemanticsNodes().isNotEmpty() }

    composeTestRule.onAllNodesWithText(thumbsUp.canonical).onFirst().performTouchInput { longClick() }
    composeTestRule.waitUntil { composeTestRule.onAllNodesWithText("👍🏽").fetchSemanticsNodes().isNotEmpty() }

    composeTestRule.onNodeWithText(burger.canonical).performClick()
    composeTestRule.waitForIdle()

    assertThat(actions.filterIsInstance<MediaKeyboardAction.EmojiSelected>()).isEmpty()
    composeTestRule.onNodeWithText("👍🏽").assertDoesNotExist()
  }

  private object FakeRepository : MediaKeyboardRepository {
    override val emoji = object : EmojiKeyboardRepository {
      override suspend fun getEmojiPages() = listOf(EmojiCategoryPage(category = EmojiKeyboardCategory.entries.last(), emoji = listOf(KeyboardEmoji("😀"))))
      override suspend fun getRecentEmoji() = emptyList<KeyboardEmoji>()
      override suspend fun search(query: String) = listOf(thumbsUp, burger)
      override suspend fun getPreferredVariations() = emptyMap<String, String>()
      override fun setPreferredVariation(canonical: String, variation: String) = Unit
      override suspend fun onEmojiUsed(emoji: String) = Unit
    }

    override val stickers = object : StickerKeyboardRepository {
      override val allowStickerAnimation = false
      override fun observeStickerPacks(): Flow<List<KeyboardStickerPack>> = flowOf(emptyList())
    }

    override val gifs = object : GifKeyboardRepository {
      override suspend fun getGifs(query: String, offset: Int, limit: Int): Result<GifPage, GifFetchError> {
        return Result.success(GifPage(gifs = emptyList(), hasMore = false))
      }
    }
  }
}
