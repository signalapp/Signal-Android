/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.benchmark

import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.compose.theme.SignalTheme
import org.signal.core.util.concurrent.SignalDispatchers
import org.thoughtcrime.securesms.BaseActivity
import org.thoughtcrime.securesms.avatar.AvatarImage
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.util.SignalTrace

/**
 * A list of nothing but avatars. The `impl` extra picks between [AvatarImage] and [LegacyAvatarImage].
 */
class BenchmarkAvatarListActivity : BaseActivity() {

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    val legacy = intent.getStringExtra(EXTRA_IMPL) == IMPL_LEGACY
    var rows: List<RecipientId> by mutableStateOf(emptyList())

    lifecycleScope.launch {
      val loaded = withContext(SignalDispatchers.Default) {
        val registered = SignalDatabase.recipients.getRegistered().sortedBy { it.toLong() }
        if (registered.isEmpty()) emptyList() else List(ROW_COUNT) { registered[it % registered.size] }
      }

      SignalTrace.beginAsyncSection(FIRST_ROWS_FRAME_TRACE, TRACE_COOKIE)
      rows = loaded
    }

    setContent {
      SignalTheme {
        LazyColumn(modifier = Modifier.fillMaxSize()) {
          items(rows) { recipientId ->
            Row(
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
              if (legacy) {
                LegacyAvatarImage(recipientId = recipientId, modifier = Modifier.size(48.dp))
              } else {
                AvatarImage(recipientId = recipientId, modifier = Modifier.size(48.dp))
              }

              Text(text = "$ROW_TEXT_PREFIX$recipientId", modifier = Modifier.padding(start = 16.dp))
            }
          }
        }

        if (rows.isNotEmpty()) {
          val view = LocalView.current
          DisposableEffect(Unit) {
            if (Build.VERSION.SDK_INT >= 29) {
              view.viewTreeObserver.registerFrameCommitCallback {
                SignalTrace.endAsyncSection(FIRST_ROWS_FRAME_TRACE, TRACE_COOKIE)
              }
            }
            onDispose {}
          }
        }
      }
    }
  }

  companion object {
    const val EXTRA_IMPL = "impl"
    const val IMPL_LEGACY = "legacy"
    const val IMPL_NODE = "node"

    /** From setting the rows to the first frame that shows them. */
    const val FIRST_ROWS_FRAME_TRACE = "BenchmarkAvatarList#firstRowsFrame"
    private const val TRACE_COOKIE = 1

    const val ROW_TEXT_PREFIX = "Recipient "

    private const val ROW_COUNT = 1_000
  }
}
