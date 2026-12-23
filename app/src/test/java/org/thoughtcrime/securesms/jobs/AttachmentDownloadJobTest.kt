/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.jobs

import android.app.Application
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.database.AttachmentId
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.attachments.Cdn
import org.thoughtcrime.securesms.attachments.DatabaseAttachment
import org.thoughtcrime.securesms.database.AttachmentTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule
import org.thoughtcrime.securesms.testutil.MockSignalStoreRule
import org.thoughtcrime.securesms.testutil.SystemOutLogger

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class AttachmentDownloadJobTest {

  @get:Rule
  val mockSignalStore = MockSignalStoreRule()

  @get:Rule
  val appDependencies = MockAppDependenciesRule()

  private val messageId = 1L
  private val attachmentId = AttachmentId(2L)

  private lateinit var attachments: AttachmentTable

  @Before
  fun setUp() {
    Log.initialize(SystemOutLogger())

    every { mockSignalStore.account.isPrimaryDevice } returns true

    attachments = mockk(relaxed = true)
    mockkObject(SignalDatabase.Companion)
    every { SignalDatabase.attachments } returns attachments
  }

  @After
  fun tearDown() {
    unmockkObject(SignalDatabase.Companion)
  }

  @Test
  fun `onFailure does not mark attachment failed when it already finished downloading`() {
    givenAttachmentWithTransferState(AttachmentTable.TRANSFER_PROGRESS_DONE)

    createJob().onFailure()

    verify(exactly = 0) { attachments.setTransferProgressFailed(any(), any()) }
  }

  @Test
  fun `onFailure marks attachment failed when download did not finish`() {
    givenAttachmentWithTransferState(AttachmentTable.TRANSFER_PROGRESS_STARTED)

    createJob().onFailure()

    verify { attachments.setTransferProgressFailed(attachmentId, messageId) }
  }

  private fun givenAttachmentWithTransferState(transferState: Int) {
    val attachment = DatabaseAttachment(
      attachmentId = attachmentId,
      mmsId = messageId,
      hasData = false,
      hasThumbnail = false,
      contentType = "application/pdf",
      transferProgress = transferState,
      size = 1_000L,
      fileName = "file.pdf",
      cdn = Cdn.CDN_3,
      location = null,
      key = null,
      digest = null,
      incrementalDigest = null,
      incrementalMacChunkSize = 0,
      fastPreflightId = null,
      voiceNote = false,
      borderless = false,
      videoGif = false,
      width = 0,
      height = 0,
      quote = false,
      caption = null,
      stickerLocator = null,
      blurHash = null,
      audioHash = null,
      transformProperties = null,
      displayOrder = 0,
      uploadTimestamp = 0,
      dataHash = null,
      archiveCdn = null,
      thumbnailRestoreState = AttachmentTable.ThumbnailRestoreState.NONE,
      archiveTransferState = AttachmentTable.ArchiveTransferState.NONE,
      archiveThumbnailTransferState = AttachmentTable.ArchiveTransferState.NONE,
      uuid = null,
      quoteTargetContentType = null,
      metadata = null
    )
    every { attachments.getAttachment(attachmentId) } returns attachment
  }

  private fun createJob(): AttachmentDownloadJob {
    return AttachmentDownloadJob(
      messageId = messageId,
      attachmentId = attachmentId,
      forceDownload = true,
      requestSource = AttachmentDownloadJob.RequestSource.AUTO
    )
  }
}
