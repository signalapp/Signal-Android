package org.thoughtcrime.securesms.search

import org.signal.core.models.recipients.RecipientId

data class SearchFilter(
  val startDate: Long? = null,
  val endDate: Long? = null,
  val author: RecipientId? = null,
  val contentType: ContentType = ContentType.ALL
) {
  /** Restricts message search results by what the message contains. */
  enum class ContentType {
    ALL,

    /** Messages with an image or video attachment. */
    MEDIA,

    /** Messages whose body contains an http(s) link. */
    LINKS,

    /** Messages with a non-media document/file attachment. */
    FILES
  }

  val isEmpty: Boolean
    get() = startDate == null && endDate == null && author == null && contentType == ContentType.ALL

  companion object {
    @JvmField
    val EMPTY = SearchFilter()
  }
}
