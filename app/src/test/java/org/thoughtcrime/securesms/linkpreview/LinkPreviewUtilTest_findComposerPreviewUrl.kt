package org.thoughtcrime.securesms.linkpreview

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.whispersystems.signalservice.api.messages.SignalServiceMessageLimits

@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class LinkPreviewUtilTest_findComposerPreviewUrl {

  companion object {
    private const val URL = "https://signal.org"
    private val LIMIT = SignalServiceMessageLimits.MAX_INLINE_BODY_SIZE_BYTES
  }

  @Test
  fun `given short text with a link, then link is returned`() {
    val link = LinkPreviewUtil.findComposerPreviewUrl("Check out $URL")

    assertEquals(URL, link.get().url)
  }

  @Test
  fun `given text exactly at the inline limit, then link is returned`() {
    val text = URL + " " + "a".repeat(LIMIT - URL.length - 1)

    val link = LinkPreviewUtil.findComposerPreviewUrl(text)

    assertEquals(URL, link.get().url)
  }

  @Test
  fun `given text one byte over the inline limit with the link first, then no link is returned`() {
    val text = URL + " " + "a".repeat(LIMIT - URL.length)

    val link = LinkPreviewUtil.findComposerPreviewUrl(text)

    assertFalse(link.isPresent)
  }

  @Test
  fun `given long text ending in a link, then no link is returned`() {
    val text = "a".repeat(LIMIT) + " " + URL

    val link = LinkPreviewUtil.findComposerPreviewUrl(text)

    assertFalse(link.isPresent)
  }

  @Test
  fun `given multibyte text under the inline limit in chars but over it in bytes, then no link is returned`() {
    val text = URL + " " + "é".repeat(LIMIT / 2)

    val link = LinkPreviewUtil.findComposerPreviewUrl(text)

    assertFalse(link.isPresent)
  }
}
