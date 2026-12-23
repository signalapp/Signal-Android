/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.chatlist

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Test
import org.thoughtcrime.securesms.contacts.paged.ContactSearchConfiguration
import org.thoughtcrime.securesms.contacts.paged.ContactSearchConfiguration.SectionKey
import org.thoughtcrime.securesms.contacts.paged.ContactSearchState
import org.thoughtcrime.securesms.conversationlist.ConversationListSearchModels.ChatFilterOptions
import org.thoughtcrime.securesms.conversationlist.chatfilter.ConversationFilterRequest
import org.thoughtcrime.securesms.conversationlist.chatfilter.ConversationFilterSource
import org.thoughtcrime.securesms.conversationlist.model.ConversationFilter
import org.thoughtcrime.securesms.search.SearchFilter

class ChatListSearchConfigurationTest {

  @Test
  fun `nothing is searched until something is typed`() {
    assertThat(ChatListSearchConfiguration.from(ContactSearchState(query = "")).sections).isEmpty()
    assertThat(ChatListSearchConfiguration.from(ContactSearchState(query = null)).sections).isEmpty()
  }

  @Test
  fun `a search covers chats, groups by member, contacts without a chat, then messages`() {
    val filter = SearchFilter(startDate = 5)
    val configuration = ChatListSearchConfiguration.from(ContactSearchState(query = "miles", searchFilter = filter))

    assertThat(configuration.query).isEqualTo("miles")
    assertThat(configuration.searchFilter).isEqualTo(filter)
    assertThat(configuration.sections.map { it.sectionKey }).containsExactly(SectionKey.CHATS, SectionKey.GROUPS_WITH_MEMBERS, SectionKey.CONTACTS_WITHOUT_THREADS, SectionKey.MESSAGES)
    assertThat(configuration.emptyStateSections.map { it.sectionKey }).containsExactly(SectionKey.EMPTY)
  }

  @Test
  fun `sections start collapsed and open once the user asks to see all of one`() {
    val collapsed = ChatListSearchConfiguration.from(ContactSearchState(query = "miles"))
    val expanded = ChatListSearchConfiguration.from(ContactSearchState(query = "miles", expandedSections = setOf(SectionKey.CHATS)))

    assertThat(collapsed.sections.first().expandConfig!!.isExpanded).isFalse()
    assertThat(expanded.sections.first().expandConfig!!.isExpanded).isTrue()
    assertThat(expanded.sections[1].expandConfig!!.isExpanded).isFalse()
  }

  @Test
  fun `while filtered to unread, a search covers only unread chats and offers to clear the filter`() {
    val pulled = ChatListSearchConfiguration.from(
      ContactSearchState(query = "miles", conversationFilterRequest = ConversationFilterRequest(ConversationFilter.UNREAD, ConversationFilterSource.DRAG))
    )
    val fromMenu = ChatListSearchConfiguration.from(
      ContactSearchState(query = "miles", conversationFilterRequest = ConversationFilterRequest(ConversationFilter.UNREAD, ConversationFilterSource.OVERFLOW))
    )

    assertThat(pulled.sections.map { it.sectionKey }).containsExactly(SectionKey.CHATS, SectionKey.ARBITRARY)
    assertThat((pulled.sections.first() as ContactSearchConfiguration.Section.Chats).isUnreadOnly).isTrue()
    assertThat((pulled.sections.last() as ContactSearchConfiguration.Section.Arbitrary).types.toList()).containsExactly(ChatFilterOptions.WITHOUT_TIP.code)
    assertThat((fromMenu.sections.last() as ContactSearchConfiguration.Section.Arbitrary).types.toList()).containsExactly(ChatFilterOptions.WITH_TIP.code)
  }
}
