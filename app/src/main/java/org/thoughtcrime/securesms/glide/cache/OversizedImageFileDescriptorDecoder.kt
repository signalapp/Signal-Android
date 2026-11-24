/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.glide.cache

import android.os.ParcelFileDescriptor
import org.signal.core.util.bitmaps.ImageSizeLimit

class OversizedImageFileDescriptorDecoder<DecodeType : Any> : OversizedImageResourceDecoder<ParcelFileDescriptor, DecodeType>() {
  override fun exceedsLimit(source: ParcelFileDescriptor): Boolean {
    return ImageSizeLimit.exceedsLimit(source.fileDescriptor)
  }
}
