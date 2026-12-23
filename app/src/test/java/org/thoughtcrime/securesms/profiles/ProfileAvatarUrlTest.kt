/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.profiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.thoughtcrime.securesms.BuildConfig

class ProfileAvatarUrlTest {

  private val cdn0 = BuildConfig.SIGNAL_CDN_URL

  @Test
  fun `fromPath prepends the cdn0 host`() {
    assertEquals("$cdn0/profiles/abc", ProfileAvatarUrl.fromPath("profiles/abc"))
  }

  @Test
  fun `fromPath returns null for empty input`() {
    assertNull(ProfileAvatarUrl.fromPath(null))
    assertNull(ProfileAvatarUrl.fromPath(""))
  }

  @Test
  fun `fromPath leaves full urls alone`() {
    assertEquals("https://example.com/abc", ProfileAvatarUrl.fromPath("https://example.com/abc"))
    assertEquals("$cdn0/profiles/abc", ProfileAvatarUrl.fromPath("$cdn0/profiles/abc"))
  }

  @Test
  fun `toCdn0Path strips the cdn0 host`() {
    assertEquals("profiles/abc", ProfileAvatarUrl.toCdn0Path("$cdn0/profiles/abc"))
  }

  @Test
  fun `toLegacyPath is empty for urls that are not on cdn0`() {
    assertEquals("", ProfileAvatarUrl.toLegacyPath("https://example.com/abc"))
    assertEquals("", ProfileAvatarUrl.toLegacyPath(null))
  }

  @Test
  fun `resolve uses the url when it matches the path`() {
    assertEquals("$cdn0/profiles/abc", ProfileAvatarUrl.resolve("$cdn0/profiles/abc", "profiles/abc"))
  }

  @Test
  fun `resolve derives the url from the path when the url is missing`() {
    assertEquals("$cdn0/profiles/abc", ProfileAvatarUrl.resolve("", "profiles/abc"))
  }

  @Test
  fun `resolve prefers the path when it disagrees with the url`() {
    assertEquals("$cdn0/profiles/new", ProfileAvatarUrl.resolve("$cdn0/profiles/old", "profiles/new"))
  }

  @Test
  fun `resolve prefers a cleared path over a stale url`() {
    assertEquals("", ProfileAvatarUrl.resolve("$cdn0/profiles/old", ""))
  }

  @Test
  fun `resolve keeps a non-cdn0 url when the path is empty`() {
    assertEquals("https://example.com/abc", ProfileAvatarUrl.resolve("https://example.com/abc", ""))
  }

  @Test
  fun `resolve is empty when both are empty`() {
    assertEquals("", ProfileAvatarUrl.resolve("", ""))
  }
}
