/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.linkpreview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@Suppress("ClassName")
class LinkPreviewUtilTest_getDisplayDomain {

  @Test
  fun `strips leading www`() {
    assertEquals("signal.org", LinkPreviewUtil.getDisplayDomain("https://www.signal.org/blog"))
  }

  @Test
  fun `keeps subdomains and multi-part suffixes`() {
    assertEquals("news.bbc.co.uk", LinkPreviewUtil.getDisplayDomain("https://news.bbc.co.uk/article"))
  }

  @Test
  fun `returns null for unparseable or empty input`() {
    assertNull(LinkPreviewUtil.getDisplayDomain("not a url"))
    assertNull(LinkPreviewUtil.getDisplayDomain(""))
    assertNull(LinkPreviewUtil.getDisplayDomain(null))
  }
}
