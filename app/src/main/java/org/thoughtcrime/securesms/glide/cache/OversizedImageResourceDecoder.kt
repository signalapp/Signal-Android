/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.glide.cache

import com.bumptech.glide.load.Options
import com.bumptech.glide.load.ResourceDecoder
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.engine.Resource
import org.signal.core.util.bitmaps.ImageSizeLimit
import org.signal.core.util.logging.Log

/**
 * Blocks images whose header dimensions exceed [ImageSizeLimit]. Must be registered ahead of the real decoders for the same data and resource type.
 */
abstract class OversizedImageResourceDecoder<Data : Any, DecodeType : Any> : ResourceDecoder<Data, DecodeType> {

  protected val tag: String = Log.tag(this::class)

  /**
   * Returns true here for bad images so that we move to [decode], which will force a failure.
   */
  final override fun handles(source: Data, options: Options): Boolean {
    return try {
      exceedsLimit(source)
    } catch (e: Exception) {
      Log.w(tag, "Failed to check image size, blocking load.", e)
      true
    }
  }

  protected abstract fun exceedsLimit(source: Data): Boolean

  /**
   * Throws a [GlideException] rather than an IOException so that Glide abandons this decode path instead of moving on to the next decoder for it. Glide may
   * still try other resource types or data types, so every decode path that can reach a full decode needs its own guard.
   */
  final override fun decode(source: Data, width: Int, height: Int, options: Options): Resource<DecodeType>? {
    throw GlideException("Image is too large to decode")
  }
}
