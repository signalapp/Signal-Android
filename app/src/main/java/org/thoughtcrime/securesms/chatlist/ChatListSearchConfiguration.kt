/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import org.thoughtcrime.securesms.contacts.paged.ContactSearchConfiguration
import org.thoughtcrime.securesms.contacts.paged.ContactSearchState
import org.thoughtcrime.securesms.conversationlist.ConversationListSearchModels
import org.thoughtcrime.securesms.conversationlist.chatfilter.ConversationFilterSource
import org.thoughtcrime.securesms.conversationlist.model.ConversationFilter
import org.thoughtcrime.securesms.search.SearchFilter

/**
 * Decides what a search of the chat list looks through.
 */
object ChatListSearchConfiguration {

  private const val MAX_CHATS_ABOVE_FOLD = 7
  private const val MAX_CONTACTS_ABOVE_FOLD = 5
  private const val MAX_GROUP_MEMBERSHIPS_ABOVE_FOLD = 5

  /**
   * A search covers chats, groups by their members, contacts without a chat yet, and messages. While the list is
   * filtered to unread chats it covers only those, followed by a way to clear the filter.
   */
  fun from(state: ContactSearchState): ContactSearchConfiguration {
    val query = state.query
    if (query.isNullOrEmpty()) {
      // Browsing by content type (media/links/files) needs no query text.
      if (state.searchFilter.contentType == SearchFilter.ContentType.ALL) {
        return ContactSearchConfiguration.build { }
      }
      return ContactSearchConfiguration.build {
        this.query = ""
        this.searchFilter = state.searchFilter
        addSection(ContactSearchConfiguration.Section.Messages(includeHeader = true, expandConfig = null))
        withEmptyState {
          addSection(ContactSearchConfiguration.Section.Empty)
        }
      }
    }

    val filterRequest = state.conversationFilterRequest
    val isUnreadOnly = filterRequest?.filter == ConversationFilter.UNREAD

    return ContactSearchConfiguration.build {
      this.query = query
      this.searchFilter = state.searchFilter

      addSection(
        ContactSearchConfiguration.Section.Chats(
          isUnreadOnly = isUnreadOnly,
          includeHeader = true,
          expandConfig = expandConfig(state, ContactSearchConfiguration.SectionKey.CHATS, MAX_CHATS_ABOVE_FOLD)
        )
      )

      if (isUnreadOnly) {
        arbitrary(
          if (filterRequest?.source == ConversationFilterSource.DRAG) {
            ConversationListSearchModels.ChatFilterOptions.WITHOUT_TIP.code
          } else {
            ConversationListSearchModels.ChatFilterOptions.WITH_TIP.code
          }
        )
      } else {
        addSection(
          ContactSearchConfiguration.Section.GroupsWithMembers(
            includeHeader = true,
            expandConfig = expandConfig(state, ContactSearchConfiguration.SectionKey.GROUPS_WITH_MEMBERS, MAX_GROUP_MEMBERSHIPS_ABOVE_FOLD)
          )
        )
        addSection(
          ContactSearchConfiguration.Section.ContactsWithoutThreads(
            includeHeader = true,
            expandConfig = expandConfig(state, ContactSearchConfiguration.SectionKey.CONTACTS_WITHOUT_THREADS, MAX_CONTACTS_ABOVE_FOLD)
          )
        )
        addSection(ContactSearchConfiguration.Section.Messages(includeHeader = true, expandConfig = null))

        withEmptyState {
          addSection(ContactSearchConfiguration.Section.Empty)
        }
      }
    }
  }

  private fun expandConfig(state: ContactSearchState, sectionKey: ContactSearchConfiguration.SectionKey, maxWhenCollapsed: Int): ContactSearchConfiguration.ExpandConfig {
    return ContactSearchConfiguration.ExpandConfig(
      isExpanded = sectionKey in state.expandedSections,
      maxCountWhenNotExpanded = { maxWhenCollapsed }
    )
  }
}
