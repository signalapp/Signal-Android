/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.glide;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;

import androidx.annotation.Nullable;

import com.bumptech.glide.load.data.StreamLocalUriFetcher;

import org.signal.core.util.logging.Log;
import org.signal.core.models.database.AttachmentId;
import org.thoughtcrime.securesms.mms.PartAuthority;
import org.thoughtcrime.securesms.util.MediaUtil;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;

class DecryptableStreamLocalUriFetcher extends StreamLocalUriFetcher {

  private static final String TAG = Log.tag(DecryptableStreamLocalUriFetcher.class);

  private final Context context;
  private final long    thumbnailTimeUs;
  private final String  contentType;

  private Boolean hasVideoThumbnail;
  private boolean videoFrameLoaded;
  private byte[]  videoFrame;

  /**
   * Instances memoize the expensive checks and the extracted video frame, so a single instance should be reused for every stream opened for the same
   * uri during a load.
   *
   * @param contentType The content type of the data at the uri, if known. Avoids a database lookup to determine whether it's a video.
   */
  DecryptableStreamLocalUriFetcher(Context context, Uri uri, long thumbnailTimeUs, @Nullable String contentType) {
    super(context.getContentResolver(), uri);
    this.context          = context;
    this.thumbnailTimeUs  = thumbnailTimeUs;
    this.contentType      = contentType;
  }

  @Override
  protected InputStream loadResource(Uri uri, ContentResolver contentResolver) throws FileNotFoundException {
    if (hasVideoThumbnail(uri)) {
      byte[] frame = getVideoFrame(uri);
      if (frame != null) {
        return new ByteArrayInputStream(frame);
      }

      if (PartAuthority.isAttachmentUri(uri) && MediaUtil.isVideoType(contentType != null ? contentType : PartAuthority.getAttachmentContentType(context, uri))) {
        try {
          AttachmentId attachmentId = PartAuthority.requireAttachmentId(uri);
          Uri          thumbnailUri = PartAuthority.getAttachmentThumbnailUri(attachmentId);
          InputStream  thumbStream  = PartAuthority.getAttachmentThumbnailStream(context, thumbnailUri);
          if (thumbStream != null) {
            return thumbStream;
          }
        } catch (IOException e) {
          Log.i(TAG, "Failed to fetch thumbnail", e);
        }
      }
    }

    try {
      return PartAuthority.getAttachmentThumbnailStream(context, uri);
    } catch (IOException ioe) {
      Log.w(TAG, ioe);
      throw new FileNotFoundException("PartAuthority couldn't load Uri resource.");
    }
  }

  private synchronized boolean hasVideoThumbnail(Uri uri) {
    if (hasVideoThumbnail == null) {
      hasVideoThumbnail = contentType != null ? MediaUtil.isVideoType(contentType) : MediaUtil.hasVideoThumbnail(context, uri);
    }
    return hasVideoThumbnail;
  }

  private synchronized @Nullable byte[] getVideoFrame(Uri uri) {
    if (videoFrameLoaded) {
      return videoFrame;
    }

    long   timeUs    = thumbnailTimeUs > 0 ? thumbnailTimeUs : 1000;
    Bitmap thumbnail = MediaUtil.getVideoThumbnail(context, uri, timeUs);

    if (thumbnail != null) {
      ByteArrayOutputStream baos = new ByteArrayOutputStream();
      thumbnail.compress(Bitmap.CompressFormat.JPEG, 100, baos);
      thumbnail.recycle();
      videoFrame = baos.toByteArray();
    }

    videoFrameLoaded = true;
    return videoFrame;
  }
}
