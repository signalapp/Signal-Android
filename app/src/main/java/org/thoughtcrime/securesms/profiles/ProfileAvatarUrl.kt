/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.profiles

import org.thoughtcrime.securesms.BuildConfig

/**
 * We store profile avatars as full URLs, but the service and older clients still speak in CDN0-relative paths.
 * This converts between the two.
 */
object ProfileAvatarUrl {

  private const val CDN0_BASE_URL = "${BuildConfig.SIGNAL_CDN_URL}/"

  /** Converts a CDN0-relative [path] into a full URL. Values that are already URLs are returned unchanged. */
  @JvmStatic
  fun fromPath(path: String?): String? {
    return when {
      path.isNullOrEmpty() -> null
      path.contains("://") -> path
      else -> CDN0_BASE_URL + path
    }
  }

  /** The CDN0-relative path for [url]. */
  @JvmStatic
  fun toCdn0Path(url: String): String {
    return url.removePrefix(CDN0_BASE_URL)
  }

  /** The value to write to legacy `avatarUrlPath` proto fields. Empty if [url] can't be expressed as a CDN0 path. */
  fun toLegacyPath(url: String?): String {
    return if (url != null && url.startsWith(CDN0_BASE_URL)) toCdn0Path(url) else ""
  }

  /**
   * Determines the avatar URL from a proto that has both a full [url] and a legacy [path].
   *
   * Clients that don't know about [url] will update [path] while preserving the stale [url] as an unknown field.
   * So if the two disagree, [path] is assumed to be the more recent change.
   */
  fun resolve(url: String, path: String): String {
    return if (toLegacyPath(url) == path) {
      url
    } else {
      fromPath(path) ?: ""
    }
  }
}
