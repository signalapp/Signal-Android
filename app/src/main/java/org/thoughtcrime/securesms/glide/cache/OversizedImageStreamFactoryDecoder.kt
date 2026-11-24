/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.glide.cache

import org.signal.core.util.bitmaps.ImageSizeLimit
import org.signal.glide.common.io.InputStreamFactory

class OversizedImageStreamFactoryDecoder<DecodeType : Any> : OversizedImageResourceDecoder<InputStreamFactory, DecodeType>() {
  override fun exceedsLimit(source: InputStreamFactory): Boolean {
    return source.create().use { ImageSizeLimit.exceedsLimit(it) }
  }
}
