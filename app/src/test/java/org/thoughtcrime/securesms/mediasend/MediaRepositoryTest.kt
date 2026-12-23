package org.thoughtcrime.securesms.mediasend

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockkStatic
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.media.Media
import org.signal.core.models.media.MediaFolder
import org.signal.core.models.media.TransformProperties
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.testutil.EmptyLogger
import org.thoughtcrime.securesms.util.MediaUtil

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class MediaRepositoryTest {
  private lateinit var context: Context
  private lateinit var mediaStore: FakeMediaStoreProvider

  @Before
  fun setUp() {
    Log.initialize(EmptyLogger())

    context = ApplicationProvider.getApplicationContext()
    mediaStore = Robolectric.setupContentProvider(FakeMediaStoreProvider::class.java, MediaStore.AUTHORITY)

    mockkStatic(MediaUtil::class)
    every { MediaUtil.isOctetStream(MediaUtil.OCTET) } returns true
  }

  @Test
  fun `Given a valid mime type, do not change media`() {
    // GIVEN
    val media = buildMedia(mimeType = MediaUtil.IMAGE_JPEG)

    // WHEN
    val result: Media = MediaRepository.fixMimeType(context, media)

    // THEN
    assertEquals(media, result)
  }

  @Test
  fun `Given an invalid mime type, change media via MediaUtil`() {
    // GIVEN
    val media = buildMedia(mimeType = MediaUtil.OCTET)

    // WHEN
    every { MediaUtil.getMimeType(any(), any()) } returns MediaUtil.IMAGE_JPEG
    val result: Media = MediaRepository.fixMimeType(context, media)

    // THEN
    assertEquals(MediaUtil.IMAGE_JPEG, result.contentType)
  }

  @Test
  fun `Given an invalid mime type with sizing info but no duration, guess image based`() {
    // GIVEN
    val media = buildMedia(
      mimeType = MediaUtil.OCTET,
      width = 100,
      height = 100,
      size = 100
    )

    // WHEN
    val result: Media = MediaRepository.fixMimeType(context, media)

    // THEN
    assertEquals(MediaUtil.IMAGE_JPEG, result.contentType)
  }

  @Test
  fun `Given an invalid mime type with sizing info and duration, guess video based`() {
    // GIVEN
    val media = buildMedia(
      mimeType = MediaUtil.OCTET,
      width = 100,
      height = 100,
      size = 100,
      duration = 100
    )

    // WHEN
    val result: Media = MediaRepository.fixMimeType(context, media)

    // THEN
    assertEquals(MediaUtil.VIDEO_UNSPECIFIED, result.contentType)
  }

  @Test
  fun `Given images and videos in several folders, list the camera folder, then all media, then the rest by title`() {
    // GIVEN
    mediaStore.images = listOf(
      MediaRow(id = 1, bucketId = "camera", bucketName = "Camera", dateModified = 100),
      MediaRow(id = 2, bucketId = "screenshots", bucketName = "Screenshots", dateModified = 300),
      MediaRow(id = 3, bucketId = "camera", bucketName = "Camera", dateModified = 200),
      MediaRow(id = 4, bucketId = "downloads", bucketName = "downloads", dateModified = 50)
    )
    mediaStore.videos = listOf(
      MediaRow(id = 10, bucketId = "camera", bucketName = "Camera", dateModified = 150),
      MediaRow(id = 11, bucketId = "recordings", bucketName = "Screen recordings", dateModified = 400)
    )

    // WHEN
    val folders = MediaRepository().getFolders(context)

    // THEN
    assertEquals(
      listOf(
        MediaFolder(imageUri(3), context.getString(R.string.MediaRepository__camera), 3, "camera", MediaFolder.FolderType.CAMERA),
        MediaFolder(videoUri(11), context.getString(R.string.MediaRepository_all_media), 6, Media.ALL_MEDIA_BUCKET_ID, MediaFolder.FolderType.NORMAL),
        MediaFolder(imageUri(4), "downloads", 1, "downloads", MediaFolder.FolderType.NORMAL),
        MediaFolder(videoUri(11), "Screen recordings", 1, "recordings", MediaFolder.FolderType.NORMAL),
        MediaFolder(imageUri(2), "Screenshots", 1, "screenshots", MediaFolder.FolderType.NORMAL)
      ),
      folders
    )
  }

  @Test
  fun `Given a folder whose newest item is not its first row, use the newest item as its thumbnail`() {
    // GIVEN
    mediaStore.images = listOf(
      MediaRow(id = 1, bucketId = "trip", bucketName = "Trip", dateModified = 500),
      MediaRow(id = 2, bucketId = "trip", bucketName = "Trip", dateModified = 900),
      MediaRow(id = 3, bucketId = "trip", bucketName = "Trip", dateModified = 700)
    )

    // WHEN
    val folders = MediaRepository().getFolders(context)

    // THEN
    val trip = folders.single { it.bucketId == "trip" }
    assertEquals(imageUri(2), trip.thumbnailUri)
    assertEquals(3, trip.itemCount)
  }

  @Test
  fun `Given several folders named Camera, treat the one with the newest item as the camera folder`() {
    // GIVEN
    mediaStore.images = listOf(
      MediaRow(id = 1, bucketId = "sd-card-camera", bucketName = "Camera", dateModified = 100),
      MediaRow(id = 2, bucketId = "internal-camera", bucketName = "Camera", dateModified = 200)
    )

    // WHEN
    val folders = MediaRepository().getFolders(context)

    // THEN
    assertEquals("internal-camera", folders.first().bucketId)
    assertEquals(MediaFolder.FolderType.CAMERA, folders.first().folderType)
    assertEquals(MediaFolder.FolderType.NORMAL, folders.single { it.bucketId == "sd-card-camera" }.folderType)
  }

  @Test
  fun `Given an empty media store, list no folders`() {
    // WHEN
    val folders = MediaRepository().getFolders(context)

    // THEN
    assertEquals(emptyList<MediaFolder>(), folders)
  }

  @Test
  fun `When listing folders, do not ask the media store to sort`() {
    // GIVEN
    mediaStore.images = listOf(MediaRow(id = 1, bucketId = "camera", bucketName = "Camera", dateModified = 100))

    // WHEN
    MediaRepository().getFolders(context)

    // THEN
    assertEquals(listOf<String?>(null, null), mediaStore.sortOrders)
  }

  private fun imageUri(id: Long): Uri = Uri.parse("content://media/external/images/media/$id")

  private fun videoUri(id: Long): Uri = Uri.parse("content://media/external/video/media/$id")

  private fun buildMedia(
    uri: Uri = Uri.EMPTY,
    mimeType: String = "",
    date: Long = 0,
    width: Int = 0,
    height: Int = 0,
    size: Long = 0,
    duration: Long = 0,
    borderless: Boolean = false,
    videoGif: Boolean = false,
    bucketId: String? = null,
    caption: String? = null,
    transformProperties: TransformProperties? = null,
    fileName: String? = null
  ): Media {
    return Media(
      uri,
      mimeType,
      date,
      width,
      height,
      size,
      duration,
      borderless,
      videoGif,
      bucketId,
      caption,
      transformProperties,
      fileName
    )
  }
}

internal data class MediaRow(
  val id: Long,
  val bucketId: String,
  val bucketName: String?,
  val dateModified: Long
)

/**
 * Stands in for the system media store: serves the given rows for the Images and Video collections, in the order given,
 * and records the sort order each query asked for. It does not filter, since the rows are only what a test put there.
 */
internal class FakeMediaStoreProvider : ContentProvider() {

  var images: List<MediaRow> = emptyList()
  var videos: List<MediaRow> = emptyList()
  val sortOrders = mutableListOf<String?>()

  override fun onCreate(): Boolean = true

  override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor {
    sortOrders += sortOrder

    val columns = requireNotNull(projection)
    val rows = when (uri.pathSegments[1]) {
      "images" -> images
      "video" -> videos
      else -> emptyList()
    }

    return MatrixCursor(columns).apply {
      for (row in rows) {
        addRow(
          columns.map { column ->
            when (column) {
              MediaStore.MediaColumns._ID -> row.id
              MediaStore.MediaColumns.BUCKET_ID -> row.bucketId
              MediaStore.MediaColumns.BUCKET_DISPLAY_NAME -> row.bucketName
              MediaStore.MediaColumns.DATE_MODIFIED -> row.dateModified
              else -> null
            }
          }
        )
      }
    }
  }

  override fun getType(uri: Uri): String? = null

  override fun insert(uri: Uri, values: ContentValues?): Uri? = null

  override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0

  override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0
}
