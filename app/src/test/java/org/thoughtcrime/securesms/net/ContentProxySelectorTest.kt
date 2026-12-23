/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentProxySelectorTest {

  @Test
  fun `allows whitelisted domain and its subdomains`() {
    assertTrue(ContentProxySelector.isWhitelisted("giphy.com"))
    assertTrue(ContentProxySelector.isWhitelisted("media0.giphy.com"))
  }

  @Test
  fun `rejects lookalike and unrelated hosts`() {
    assertFalse(ContentProxySelector.isWhitelisted("evilgiphy.com"))
    assertFalse(ContentProxySelector.isWhitelisted("giphy.com.evil.com"))
    assertFalse(ContentProxySelector.isWhitelisted("example.com"))
    assertFalse(ContentProxySelector.isWhitelisted(null))
  }
}
