package org.signal.uicomponents.zooming;


import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Point;
import android.graphics.Rect;
import android.net.Uri;

import androidx.annotation.Nullable;

import com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder;
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageRegionDecoder;

import org.signal.core.util.bitmaps.ImageSizeLimit;
import org.signal.core.util.logging.Log;
import org.signal.glide.SignalGlideDependencies;
import org.signal.glide.common.io.InputStreamFactory;

import java.io.IOException;
import java.io.InputStream;

public class AttachmentRegionDecoder implements ImageRegionDecoder {

  private static final String TAG = Log.tag(AttachmentRegionDecoder.class);

  private final @Nullable GainmapReporter reporter;

  private SkiaImageRegionDecoder passthrough;

  private BitmapRegionDecoder bitmapRegionDecoder;

  public AttachmentRegionDecoder(@Nullable GainmapReporter reporter) {
    this.reporter = reporter;
  }

  @Override
  public Point init(Context context, Uri uri) throws Exception {
    Log.d(TAG, "Init!");
    if (!SignalGlideDependencies.isLocalUri(uri)) {
      if (passthroughExceedsLimit(context, uri)) {
        throw new IOException("Image is too large to decode");
      }

      passthrough = new SkiaImageRegionDecoder();
      return passthrough.init(context, uri);
    }

    InputStreamFactory inputStreamFactory = InputStreamFactory.build(uri);

    try (InputStream boundsStream = inputStreamFactory.create()) {
      if (ImageSizeLimit.exceedsLimit(boundsStream)) {
        throw new IOException("Image is too large to decode");
      }
    }

    InputStream inputStream = inputStreamFactory.create();

    this.bitmapRegionDecoder = BitmapRegionDecoder.newInstance(inputStream, false);
    inputStream.close();

    return new Point(bitmapRegionDecoder.getWidth(), bitmapRegionDecoder.getHeight());
  }

  /**
   * Bundled resources and assets are trusted, so only content and file URIs are checked.
   */
  private static boolean passthroughExceedsLimit(Context context, Uri uri) throws IOException {
    String  scheme  = uri.getScheme();
    boolean isAsset = ContentResolver.SCHEME_FILE.equals(scheme) && uri.getPath() != null && uri.getPath().startsWith("/android_asset/");

    if (!(ContentResolver.SCHEME_CONTENT.equals(scheme) || ContentResolver.SCHEME_FILE.equals(scheme)) || isAsset) {
      return false;
    }

    try (InputStream inputStream = context.getContentResolver().openInputStream(uri)) {
      return inputStream != null && ImageSizeLimit.exceedsLimit(inputStream);
    }
  }

  @Override
  public Bitmap decodeRegion(Rect rect, int sampleSize) {
    Log.d(TAG, "Decode region: " + rect);

    if (passthrough != null) {
      return passthrough.decodeRegion(rect, sampleSize);
    }

    synchronized(this) {
      BitmapFactory.Options options = new BitmapFactory.Options();
      options.inSampleSize      = sampleSize;
      options.inPreferredConfig = Bitmap.Config.ARGB_8888;

      Bitmap bitmap = bitmapRegionDecoder.decodeRegion(rect, options);

      if (bitmap == null) {
        throw new RuntimeException("Skia image decoder returned null bitmap - image format may not be supported");
      }

      // Both decoders report: initialiseBaseLayer() only keeps this one for images too large to fit at
      // native resolution.
      if (reporter != null && UltraHdrSupport.hasGainmap(bitmap)) {
        reporter.onGainmapPresent();
      }

      return bitmap;
    }
  }

  public boolean isReady() {
    Log.d(TAG, "isReady");
    return (passthrough != null && passthrough.isReady()) ||
           (bitmapRegionDecoder != null && !bitmapRegionDecoder.isRecycled());
  }

  public void recycle() {
    if (passthrough != null) {
      passthrough.recycle();
      passthrough = null;
    } else {
      bitmapRegionDecoder.recycle();
    }
  }
}
