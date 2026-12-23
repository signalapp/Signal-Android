/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.glide.cache

import com.bumptech.glide.util.ByteBufferUtil
import org.signal.core.util.bitmaps.ImageSizeLimit
import java.nio.ByteBuffer

class OversizedImageByteBufferDecoder<DecodeType : Any> : OversizedImageResourceDecoder<ByteBuffer, DecodeType>() {
  override fun exceedsLimit(source: ByteBuffer): Boolean {
    return ByteBufferUtil.toStream(source.duplicate()).use { ImageSizeLimit.exceedsLimit(it) }
  }
}
