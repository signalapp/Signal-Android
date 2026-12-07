/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.mediasend.v3

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.rx3.asFlow
import kotlinx.coroutines.withContext
import org.signal.core.database.SqlUtil
import org.signal.core.models.database.AttachmentId
import org.signal.core.models.media.Media
import org.signal.core.models.media.MediaFolder
import org.signal.core.models.media.SentMediaQuality
import org.signal.core.models.media.TransformProperties
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.util.StorageUtil
import org.signal.core.util.concurrent.SignalDispatchers
import org.signal.core.util.logging.Log
import org.signal.core.util.optionalLong
import org.signal.core.util.optionalString
import org.signal.core.util.orNull
import org.signal.core.util.requireInt
import org.signal.core.util.requireLong
import org.signal.core.util.requireString
import org.signal.imageeditor.core.model.EditorModel
import org.signal.mediasend.DocumentInfo
import org.signal.mediasend.EditorState
import org.signal.mediasend.MediaConstraints
import org.signal.mediasend.MediaFilterError
import org.signal.mediasend.MediaFilterResult
import org.signal.mediasend.MediaRecipientId
import org.signal.mediasend.MediaSendRecipient
import org.signal.mediasend.MediaSendRepository
import org.signal.mediasend.MediaValidator
import org.signal.mediasend.SaveToStorageResult
import org.signal.mediasend.SendRequest
import org.signal.mediasend.SendResult
import org.signal.mediasend.StorySendRequirements
import org.signal.mediasend.preupload.PreUploadResult
import org.signal.mediasend.screens.edit.image.BrushWidths
import org.thoughtcrime.securesms.components.mention.MentionAnnotation
import org.thoughtcrime.securesms.contacts.paged.ContactSearchKey
import org.thoughtcrime.securesms.conversation.MessageSendType
import org.thoughtcrime.securesms.conversation.MessageStyler
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.IdentityRecord
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.mediasend.MediaRepository
import org.thoughtcrime.securesms.mediasend.v2.MediaSelectionRepository
import org.thoughtcrime.securesms.mms.PartAuthority
import org.thoughtcrime.securesms.mms.PushMediaConstraints
import org.thoughtcrime.securesms.mms.TranscodingConfigProvider
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.scribbles.ImageEditorFragment
import org.thoughtcrime.securesms.sms.MessageSender
import org.thoughtcrime.securesms.stories.Stories
import org.thoughtcrime.securesms.util.MediaUtil
import org.thoughtcrime.securesms.util.SaveAttachmentUtil
import org.thoughtcrime.securesms.util.SaveAttachmentUtil.SaveAttachmentsResult
import org.thoughtcrime.securesms.video.TranscodingConfig
import java.io.IOException
import java.io.InputStream
import java.util.Optional
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * App-layer implementation of [MediaSendRepository] that bridges to legacy v2 infrastructure.
 */
object MediaSendV3Repository : MediaSendRepository {

  private val TAG = Log.tag(MediaSendV3Repository::class.java)
  private val appContext = AppDependencies.application
  private val legacyRepository = MediaSelectionRepository(appContext)
  private val mediaRepository = MediaRepository()

  private val MEDIA_STORE_COLLECTION = MediaStore.Files.getContentUri("external")

  private val MEDIA_STORE_PROJECTION = arrayOf(
    MediaStore.Files.FileColumns._ID,
    MediaStore.Files.FileColumns.MEDIA_TYPE,
    MediaStore.MediaColumns.MIME_TYPE,
    MediaStore.MediaColumns.DATE_MODIFIED,
    MediaStore.MediaColumns.WIDTH,
    MediaStore.MediaColumns.HEIGHT,
    MediaStore.MediaColumns.SIZE,
    MediaStore.Images.ImageColumns.ORIENTATION,
    MediaStore.Video.VideoColumns.DURATION
  )

  private const val MEDIA_STORE_SORT_ORDER = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC, ${MediaStore.Files.FileColumns._ID} DESC"

  override var isCameraFacingFront: Boolean
    get() = SignalStore.misc.isCameraFacingFront
    set(value) {
      SignalStore.misc.isCameraFacingFront = value
    }

  override var sentMediaQuality: SentMediaQuality
    get() = SignalStore.settings.sentMediaQuality
    set(value) {
      SignalStore.settings.sentMediaQuality = value
    }

  override suspend fun getFolders(): List<MediaFolder> = withContext(SignalDispatchers.IO) {
    mediaRepository.getFoldersSync(appContext)
  }

  override suspend fun getMediaCount(bucketId: String): Int = withContext(SignalDispatchers.IO) {
    // Older versions of Android throw rather than return nothing without permission.
    if (!StorageUtil.canReadAnyFromMediaStore()) {
      Log.w(TAG, "No storage permissions!")
      return@withContext 0
    }

    val query = mediaStoreQuery(bucketId)
    appContext.contentResolver.query(MEDIA_STORE_COLLECTION, arrayOf(MediaStore.Files.FileColumns._ID), query.where, query.whereArgs, null)?.use { it.count } ?: 0
  }

  override suspend fun getMediaPage(bucketId: String, offset: Int, limit: Int): List<Media> = withContext(SignalDispatchers.IO) {
    if (!StorageUtil.canReadAnyFromMediaStore()) {
      Log.w(TAG, "No storage permissions!")
      return@withContext emptyList()
    }

    val query = mediaStoreQuery(bucketId)
    val transformProperties = TransformProperties.forSentMediaQuality(SignalStore.settings.sentMediaQuality.code)

    queryMediaStorePage(query, offset, limit)?.use { cursor ->
      val media = ArrayList<Media>(cursor.count)
      while (cursor.moveToNext()) {
        media += MediaRepository.fixMimeType(appContext, cursor.toMedia(bucketId, transformProperties))
      }
      media
    } ?: emptyList()
  }

  /** A change to any image or video is also reported under its own collection, which leaves out audio and documents. */
  override fun observeMediaChanges(onChange: () -> Unit): () -> Unit {
    val observer = object : ContentObserver(null) {
      override fun onChange(selfChange: Boolean) {
        onChange.invoke()
      }
    }

    val contentResolver = appContext.contentResolver
    contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
    contentResolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)

    return { contentResolver.unregisterContentObserver(observer) }
  }

  private fun mediaStoreQuery(bucketId: String): SqlUtil.Query {
    val query = SqlUtil.buildQuery(
      """
      ${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}, ${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO}) AND
      ${if (Build.VERSION.SDK_INT <= 28) "${MediaStore.MediaColumns.DATA} NOT NULL" else "${MediaStore.MediaColumns.IS_PENDING} != 1"} AND
      ${MediaStore.MediaColumns.MIME_TYPE} NOT LIKE ?
      """,
      "%image/svg%"
    )

    return if (bucketId == Media.ALL_MEDIA_BUCKET_ID) {
      query
    } else {
      query and SqlUtil.buildQuery("${MediaStore.MediaColumns.BUCKET_ID} = ?", bucketId)
    }
  }

  private fun queryMediaStorePage(query: SqlUtil.Query, offset: Int, limit: Int): Cursor? {
    return if (Build.VERSION.SDK_INT >= 30) {
      val queryArgs = Bundle().apply {
        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, query.where)
        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, query.whereArgs)
        putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, MEDIA_STORE_SORT_ORDER)
        putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
        putInt(ContentResolver.QUERY_ARG_OFFSET, offset)
      }
      appContext.contentResolver.query(MEDIA_STORE_COLLECTION, MEDIA_STORE_PROJECTION, queryArgs, null)
    } else {
      appContext.contentResolver.query(MEDIA_STORE_COLLECTION, MEDIA_STORE_PROJECTION, query.where, query.whereArgs, "$MEDIA_STORE_SORT_ORDER LIMIT $limit OFFSET $offset")
    }
  }

  private fun Cursor.toMedia(bucketId: String, transformProperties: TransformProperties): Media {
    val isImage = requireInt(MediaStore.Files.FileColumns.MEDIA_TYPE) == MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
    val contentUri = if (isImage) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    val isRotated = requireInt(MediaStore.Images.ImageColumns.ORIENTATION).let { it == 90 || it == 270 }
    val width = requireInt(MediaStore.MediaColumns.WIDTH)
    val height = requireInt(MediaStore.MediaColumns.HEIGHT)

    return Media(
      uri = ContentUris.withAppendedId(contentUri, requireLong(MediaStore.Files.FileColumns._ID)),
      contentType = requireString(MediaStore.MediaColumns.MIME_TYPE),
      date = requireLong(MediaStore.MediaColumns.DATE_MODIFIED),
      width = if (isRotated) height else width,
      height = if (isRotated) width else height,
      size = requireLong(MediaStore.MediaColumns.SIZE),
      duration = if (isImage) 0 else requireLong(MediaStore.Video.VideoColumns.DURATION),
      isBorderless = false,
      isVideoGif = false,
      bucketId = bucketId,
      caption = null,
      transformProperties = transformProperties,
      fileName = null
    )
  }

  override suspend fun validateAndFilterMedia(
    media: List<Media>,
    maxSelection: Int,
    isStory: Boolean
  ): MediaFilterResult = withContext(Dispatchers.IO) {
    val populated = MediaRepository().getPopulatedMedia(appContext, media)
    val constraints = PushMediaConstraints(null)
    val result = MediaValidator.filterMedia(populated, constraints, maxSelection, isStory) {
      Stories.MediaTransform.getSendRequirements(it) != Stories.MediaTransform.SendRequirements.CAN_NOT_SEND
    }

    MediaFilterResult(result.filteredMedia, mapFilterError(result.filterError, maxSelection))
  }

  override suspend fun getDocumentInfo(media: Media): DocumentInfo? = withContext(Dispatchers.IO) {
    val uri = media.uri

    val fileInfo: Pair<String?, Long>? = try {
      if (PartAuthority.isLocalUri(uri)) {
        readLocalFileInfo(uri)
      } else {
        readContentResolverFileInfo(uri) ?: readLocalFileInfo(uri)
      }
    } catch (e: IOException) {
      Log.w(TAG, "Unable to read document info for $uri", e)
      null
    }

    if (fileInfo == null) {
      return@withContext null
    }

    val (fileName, fileSize) = fileInfo
    DocumentInfo(
      fileName = fileName,
      fileSize = fileSize,
      extension = MediaUtil.getFileType(appContext, Optional.ofNullable(fileName), uri).orElse("")
    )
  }

  @Throws(IOException::class)
  private fun readLocalFileInfo(uri: Uri): Pair<String?, Long> {
    val isLocal = PartAuthority.isLocalUri(uri)
    val fileName = if (isLocal) PartAuthority.getAttachmentFileName(appContext, uri) else null
    val fileSize = (if (isLocal) PartAuthority.getAttachmentSize(appContext, uri) else null) ?: MediaUtil.getMediaSize(appContext, uri)

    return fileName to fileSize
  }

  private fun readContentResolverFileInfo(uri: Uri): Pair<String?, Long>? {
    return appContext.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
      if (!cursor.moveToFirst()) {
        return@use null
      }

      val fileSize = cursor.optionalLong(OpenableColumns.SIZE).orNull() ?: return@use null

      cursor.optionalString(OpenableColumns.DISPLAY_NAME).orNull() to fileSize
    }
  }

  override suspend fun deleteBlobs(media: List<Media>) {
    media
      .map(Media::uri)
      .filter { AppDependencies.blobs.isAuthority(it) }
      .forEach { AppDependencies.blobs.delete(appContext, it) }
  }

  override val hasDismissedSaveToStorageWarning: Boolean
    get() = SignalStore.uiHints.hasDismissedSaveStorageWarning()

  override fun markSaveToStorageWarningDismissed() {
    SignalStore.uiHints.markDismissedSaveStorageWarning()
  }

  override suspend fun saveImageToStorage(editorModel: EditorModel): SaveToStorageResult = withContext(Dispatchers.IO) {
    val blobUri: Uri = try {
      ImageEditorFragment.renderToSingleUseBlob(appContext, editorModel)
    } catch (exception: Exception) {
      Log.w(TAG, "Failed to render the edited image.", exception)
      return@withContext SaveToStorageResult.FAILURE
    }

    try {
      val attachment = SaveAttachmentUtil.SaveAttachment(blobUri, MediaUtil.IMAGE_JPEG, System.currentTimeMillis(), null)

      when (SaveAttachmentUtil.saveAttachments(setOf(attachment))) {
        is SaveAttachmentsResult.Success -> SaveToStorageResult.SUCCESS
        SaveAttachmentsResult.ErrorNoWriteAccess, SaveAttachmentsResult.WriteStoragePermissionDenied -> SaveToStorageResult.NO_WRITE_ACCESS
        else -> SaveToStorageResult.FAILURE
      }
    } catch (exception: Exception) {
      Log.w(TAG, "Failed to write the edited image to storage.", exception)
      SaveToStorageResult.FAILURE
    } finally {
      // The in-memory blob is only evicted on read, so a save that never got that far would hold the image until death.
      AppDependencies.blobs.delete(appContext, blobUri)
    }
  }

  override suspend fun send(request: SendRequest): SendResult = withContext(Dispatchers.IO) {
    val singleContact = buildSingleContact(request)
    val recipients = if (singleContact != null) emptyList() else buildRecipients(request)
    if (singleContact == null && recipients.isEmpty()) {
      return@withContext SendResult.Error("No recipients provided.")
    }

    val legacyEditorStateMap = mapLegacyEditorState(request.editorStateMap)

    legacyRepository.uploadRepository.setPreUploadResults(request.preUploadResults.map { it.toLegacyPreUploadResult() })

    return@withContext try {
      val result = legacyRepository.send(
        selectedMedia = request.selectedMedia,
        stateMap = legacyEditorStateMap,
        quality = request.quality,
        message = request.message,
        isViewOnce = request.isViewOnce,
        singleContact = singleContact,
        contacts = recipients,
        mentions = MentionAnnotation.getMentionsFromAnnotations(request.message),
        bodyRanges = MessageStyler.getStyling(request.message),
        sendType = resolveSendType(request.sendType),
        scheduledTime = request.scheduledTime
      ).blockingGet()

      if (result != null) SendResult.ReadyToSend(result) else SendResult.Success
    } catch (exception: Exception) {
      SendResult.Error(exception.message ?: "Failed to send media.")
    }
  }

  override fun getMaxVideoDurationUs(quality: SentMediaQuality, duration: Duration): Long {
    val config = PushMediaConstraints(quality).videoTranscodingSettings
    return TranscodingConfig.calculateMaxVideoUploadDurationInSeconds(config, duration).seconds.inWholeMicroseconds
  }

  override fun getMaxVideoRecordDurationSeconds(): Int {
    return TranscodingConfigProvider.getMaxVideoDurationSeconds()
  }

  override fun getVideoTranscodingTiers(quality: SentMediaQuality): List<TranscodingConfig.QualityTier> {
    return TranscodingConfigProvider.getConfigsForMediaQuality(quality)
  }

  override fun isVideoTranscodeAvailable(): Boolean {
    return MediaConstraints.isVideoTranscodeAvailable()
  }

  override suspend fun getStorySendRequirements(media: List<Media>): Map<Uri, StorySendRequirements> = withContext(Dispatchers.IO) {
    media.associate { it.uri to Stories.MediaTransform.getSendRequirements(it).toFeatureSendRequirements() }
  }

  override suspend fun checkUntrustedIdentities(contactIds: Set<Long>, since: Long): List<Long> = withContext(Dispatchers.Default) {
    if (contactIds.isEmpty()) return@withContext emptyList<Long>()

    val recipients: List<Recipient> = contactIds
      .map { Recipient.resolved(RecipientId.from(it)) }
      .map { recipient ->
        when {
          recipient.isGroup -> Recipient.resolvedList(recipient.participantIds)
          recipient.isDistributionList -> Recipient.resolvedList(SignalDatabase.distributionLists.getMembers(recipient.distributionListId.get()))
          else -> listOf(recipient)
        }
      }
      .flatten()

    val calculatedWindow = System.currentTimeMillis() - since
    val identityRecords = AppDependencies
      .protocolStore
      .aci()
      .identities()
      .getIdentityRecords(recipients)

    val untrusted = identityRecords.getUntrustedRecords(
      calculatedWindow.coerceIn(TimeUnit.SECONDS.toMillis(5)..TimeUnit.HOURS.toMillis(1))
    )

    (untrusted + identityRecords.unverifiedRecords)
      .distinctBy(IdentityRecord::recipientId)
      .map { it.recipientId.toLong() }
  }

  override fun observeRecipientValid(recipientId: MediaRecipientId): Flow<Boolean> {
    return Recipient.observable(RecipientId.from(recipientId.id))
      .asFlow()
      .map { recipient ->
        recipient.isGroup || recipient.isDistributionList || recipient.isRegistered
      }
      .distinctUntilChanged()
  }

  override fun getAttachmentStream(context: Context, uri: Uri): InputStream {
    return PartAuthority.getAttachmentStream(context, uri)
  }

  override fun getMediaConstraints(quality: SentMediaQuality?): MediaConstraints {
    return PushMediaConstraints(quality)
  }

  override var storyMaxVideoDuration: Duration = Stories.MAX_VIDEO_DURATION_MILLIS.milliseconds

  /**
   * Stored as whole percentages so that the v2 and v3 editors stay in sync.
   */
  override var brushWidths: BrushWidths
    get() = BrushWidths(
      marker = SignalStore.imageEditor.getMarkerPercentage() / 100f,
      highlighter = SignalStore.imageEditor.getHighlighterPercentage() / 100f,
      blur = SignalStore.imageEditor.getBlurPercentage() / 100f
    )
    set(value) {
      SignalStore.imageEditor.setMarkerPercentage((value.marker * 100).roundToInt())
      SignalStore.imageEditor.setHighlighterPercentage((value.highlighter * 100).roundToInt())
      SignalStore.imageEditor.setBlurPercentage((value.blur * 100).roundToInt())
    }

  private fun PreUploadResult.toLegacyPreUploadResult(): MessageSender.PreUploadResult {
    return MessageSender.PreUploadResult(media, AttachmentId(attachmentId), jobIds)
  }

  private fun resolveSendType(sendType: Int): MessageSendType {
    return when (sendType) {
      else -> MessageSendType.SignalMessageSendType
    }
  }

  /**
   * A known destination with nobody else in the mix means the launching caller owns the send, and the legacy
   * repository hands us back a [org.thoughtcrime.securesms.mediasend.MediaSendActivityResult] for it.
   */
  private fun buildSingleContact(request: SendRequest): ContactSearchKey.RecipientSearchKey? {
    return request.singleRecipientId
      ?.takeIf { request.recipients.isEmpty() }
      ?.let { ContactSearchKey.RecipientSearchKey(RecipientId.from(it.id), request.isStory) }
  }

  private fun buildRecipients(request: SendRequest): List<ContactSearchKey.RecipientSearchKey> {
    return buildList {
      request.singleRecipientId?.let { add(MediaSendRecipient(it, request.isStory)) }
      addAll(request.recipients)
    }.distinct().map {
      ContactSearchKey.RecipientSearchKey(RecipientId.from(it.id.id), it.isStory)
    }
  }

  private fun mapLegacyEditorState(editorStateMap: Map<Uri, EditorState>): Map<Uri, Any> {
    return editorStateMap.mapNotNull { (uri, state) ->
      val legacyState: Any? = when (state) {
        is EditorState.Image -> ImageEditorFragment.Data().apply { writeModel(state.model) }
        is EditorState.VideoTrim -> state.videoTrimData
        is EditorState.Document, EditorState.VideoGif, EditorState.Gif -> null
      }
      legacyState?.let { uri to it }
    }.toMap()
  }

  /**
   * [MediaValidator.FilterError.NoItems] wraps the reason nothing survived, and it is that reason the user needs. The
   * emptiness itself travels back as an empty [MediaFilterResult.filteredMedia].
   */
  private fun mapFilterError(error: MediaValidator.FilterError?, maxSelection: Int): MediaFilterError? {
    return when (error) {
      is MediaValidator.FilterError.NoItems -> mapFilterError(error.cause, maxSelection)
      is MediaValidator.FilterError.TooManyItems -> MediaFilterError.TooManyItems(maxSelection)
      is MediaValidator.FilterError.ItemInvalidType -> MediaFilterError.ItemInvalidType(error.media)
      is MediaValidator.FilterError.ItemTooLarge -> MediaFilterError.ItemTooLarge(error.media)
      MediaValidator.FilterError.None, null -> null
    }
  }
}
