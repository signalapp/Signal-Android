/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.glide.cache

import org.signal.core.util.bitmaps.ImageSizeLimit
import org.signal.core.util.mebiBytes
import java.io.InputStream

class OversizedImageDecoder<DecodeType : Any> : OversizedImageResourceDecoder<InputStream, DecodeType>() {

  companion object {
    /** Glide can only rewind an InputStream by 5 MiB, and the decoders that run after this one need it rewound. */
    private val MAX_BYTES_READ = 4.mebiBytes.inWholeBytes
  }

  override fun exceedsLimit(source: InputStream): Boolean {
    return ImageSizeLimit.exceedsLimit(source, maxBytesRead = MAX_BYTES_READ)
  }
}
