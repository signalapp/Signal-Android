/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.thoughtcrime.securesms.conversation.v2.AutoDownloadLargeFileViewModel.AutoDownloadLargeFileAction
import org.thoughtcrime.securesms.testing.CoroutineDispatcherRule
import org.thoughtcrime.securesms.testutil.MockSignalStoreRule

@OptIn(ExperimentalCoroutinesApi::class)
class AutoDownloadLargeFileViewModelTest {

  private val testDispatcher = UnconfinedTestDispatcher()

  @get:Rule
  val dispatcherRule = CoroutineDispatcherRule(testDispatcher)

  @get:Rule
  val signalStore = MockSignalStoreRule()

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `AutoDownloadClicked enables large file auto-download`() = runTest(testDispatcher) {
    val viewModel = AutoDownloadLargeFileViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(AutoDownloadLargeFileEvent.AutoDownloadClicked)

    verify { signalStore.settings.autoDownloadLargeFiles = true }
    assertThat(actions).containsExactly(AutoDownloadLargeFileAction.AutoDownloadEnabled)
  }

  @Test
  fun `DontAutoDownloadClicked leaves large file auto-download off`() = runTest(testDispatcher) {
    val viewModel = AutoDownloadLargeFileViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(AutoDownloadLargeFileEvent.DontAutoDownloadClicked)

    verify { signalStore.settings.autoDownloadLargeFiles = false }
    assertThat(actions).containsExactly(AutoDownloadLargeFileAction.AutoDownloadDisabled)
  }

  @Test
  fun `SheetCreated marks the sheet as seen without changing the setting`() = runTest(testDispatcher) {
    val viewModel = AutoDownloadLargeFileViewModel()
    val actions = collectActions(viewModel.actions)

    viewModel.onEvent(AutoDownloadLargeFileEvent.SheetCreated)

    verify { signalStore.uiHints.hasSeenAutoDownloadLargeFileSheet = true }
    verify(exactly = 0) { signalStore.settings.autoDownloadLargeFiles = any() }
    assertThat(actions).isEmpty()
  }

  private fun TestScope.collectActions(actions: Flow<AutoDownloadLargeFileAction>): List<AutoDownloadLargeFileAction> {
    val collected = mutableListOf<AutoDownloadLargeFileAction>()
    backgroundScope.launch { actions.toList(collected) }
    return collected
  }
}
