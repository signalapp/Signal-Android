/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.contactmanagement.delete

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isCloseTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isGreaterThanOrEqualTo
import assertk.assertions.isLessThan
import assertk.assertions.isLessThanOrEqualTo
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.contactmanagement.delete.DeleteContactState.Dialog
import org.signal.core.models.recipients.RecipientId
import org.signal.core.ui.CoreUiDependenciesRule
import org.signal.core.ui.compose.theme.SignalTheme

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DeleteContactScreenTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @get:Rule
  val coreUiDependenciesRule = CoreUiDependenciesRule(ApplicationProvider.getApplicationContext())

  private val events = mutableListOf<DeleteContactEvent>()

  private val groups = listOf(
    DeleteContactState.Group(RecipientId.from(10), "Parkdale Run Club"),
    DeleteContactState.Group(RecipientId.from(11), "Photography")
  )

  @Test
  fun `the title names the contact`() {
    setContent(createState())

    composeTestRule.onNodeWithText("Delete Katie Hall?").assertIsDisplayed()
  }

  @Test
  fun `each shared group is listed`() {
    setContent(createState(groups = groups))

    scrollTo(DeleteContactTestTags.ROW_GROUP)
    composeTestRule.onAllNodesWithTag(DeleteContactTestTags.ROW_GROUP).assertCountEquals(2)
    composeTestRule.onNodeWithText("You'll leave these 2 groups").assertExists()
  }

  @Test
  fun `no groups are listed when none are shared`() {
    setContent(createState(groups = emptyList()))

    composeTestRule.onAllNodesWithTag(DeleteContactTestTags.ROW_GROUP).assertCountEquals(0)
    composeTestRule.onNodeWithText("Leave all mutual groups").assertDoesNotExist()
  }

  @Test
  fun `the button says how many groups will be left`() {
    setContent(createState(groups = groups))

    composeTestRule.onNodeWithText("Delete & leave 2 groups").assertIsDisplayed()
  }

  @Test
  fun `the button just says delete when no groups are shared`() {
    setContent(createState(groups = emptyList()))

    composeTestRule.onNodeWithText("Delete").assertIsDisplayed()
  }

  @Test
  fun `a phone keeps the groups in one scrolling column with the contact`() {
    setContent(createState(groups = groups))

    composeTestRule.onNodeWithTag(DeleteContactTestTags.GROUP_LIST).assertDoesNotExist()
    assertThat(buttonWidthFraction()).isGreaterThan(0.5f)
  }

  @Test
  @Config(qualifiers = TABLET)
  fun `a tablet lists the groups on the left and the contact on the right`() {
    setContent(createState(groups = groups))

    composeTestRule.onAllNodesWithTag(DeleteContactTestTags.ROW_GROUP).assertCountEquals(2)
    val groupList = composeTestRule.onNodeWithTag(DeleteContactTestTags.GROUP_LIST).getBoundsInRoot()
    val contact = composeTestRule.onNodeWithTag(DeleteContactTestTags.SCROLLER).getBoundsInRoot()
    assertThat(groupList.right).isLessThanOrEqualTo(contact.left)
  }

  @Test
  @Config(qualifiers = TABLET)
  fun `a tablet keeps the button to the contact's column`() {
    setContent(createState(groups = groups))

    val contact = composeTestRule.onNodeWithTag(DeleteContactTestTags.SCROLLER).getBoundsInRoot()
    val button = composeTestRule.onNodeWithTag(DeleteContactTestTags.BUTTON_DELETE).getBoundsInRoot()
    assertThat(button.left).isGreaterThanOrEqualTo(contact.left)
    assertThat(buttonWidthFraction()).isLessThan(0.5f)
  }

  @Test
  @Config(qualifiers = TABLET)
  fun `a tablet centers the contact when no groups are shared`() {
    setContent(createState(groups = emptyList()))

    composeTestRule.onNodeWithTag(DeleteContactTestTags.GROUP_LIST).assertDoesNotExist()
    val root = composeTestRule.onRoot().getBoundsInRoot()
    val button = composeTestRule.onNodeWithTag(DeleteContactTestTags.BUTTON_DELETE).getBoundsInRoot()
    assertThat(buttonWidthFraction()).isLessThan(0.5f)
    assertThat((button.left - root.left).value).isCloseTo((root.right - button.right).value, 1f)
  }

  @Test
  fun `clicking delete emits DeleteClicked`() {
    setContent(createState())

    composeTestRule.onNodeWithTag(DeleteContactTestTags.BUTTON_DELETE).performClick()

    assertThat(events).containsExactly(DeleteContactEvent.DeleteClicked)
  }

  @Test
  fun `delete is disabled while loading`() {
    setContent(createState(isLoading = true))

    composeTestRule.onNodeWithTag(DeleteContactTestTags.BUTTON_DELETE).assertIsNotEnabled()
  }

  @Test
  fun `confirming the dialog emits DeleteConfirmed`() {
    setContent(createState(groups = groups, dialog = Dialog.ConfirmDelete))

    composeTestRule.onNodeWithTag(DeleteContactTestTags.DIALOG_CONFIRM).assertIsDisplayed()
    composeTestRule.onAllNodesWithText("Delete & leave 2 groups")[1].performClick()

    assertThat(events).containsExactly(DeleteContactEvent.DeleteConfirmed)
  }

  @Test
  fun `the progress dialog shows the current stage`() {
    setContent(createState(dialog = Dialog.Progress(DeleteContactState.Stage.DELETING_MESSAGES)))

    composeTestRule.onNodeWithTag(DeleteContactTestTags.DIALOG_PROGRESS).assertIsDisplayed()
    composeTestRule.onNodeWithText("Deleting messages…").assertIsDisplayed()
  }

  @Test
  fun `try again on the network error emits RetryClicked`() {
    setContent(createState(groups = groups, dialog = Dialog.NetworkError))

    composeTestRule.onNodeWithText("Try again").performClick()

    assertThat(events).containsExactly(DeleteContactEvent.RetryClicked)
  }

  @Test
  fun `the groups remain dialog offers to retry`() {
    setContent(createState(groups = groups.take(1), dialog = Dialog.GroupsRemain(1)))

    composeTestRule.onNodeWithTag(DeleteContactTestTags.DIALOG_GROUPS_REMAIN).assertIsDisplayed()
    composeTestRule.onNodeWithText("Delete & leave groups").performClick()

    assertThat(events).containsExactly(DeleteContactEvent.RetryClicked)
  }

  @Test
  fun `cancelling an error emits DialogDismissed`() {
    setContent(createState(dialog = Dialog.NetworkError))

    composeTestRule.onNodeWithText("Cancel").performClick()

    assertThat(events).containsExactly(DeleteContactEvent.DialogDismissed)
  }

  @Test
  fun `cancelling the confirmation emits DialogDismissed`() {
    setContent(createState(groups = groups, dialog = Dialog.ConfirmDelete))

    composeTestRule.onNodeWithText("Cancel").performClick()

    assertThat(events).containsExactly(DeleteContactEvent.DialogDismissed)
  }

  private fun setContent(state: DeleteContactState) {
    composeTestRule.setContent {
      SignalTheme {
        DeleteContactScreen(state = state, onEvent = { events += it })
      }
    }
  }

  private fun buttonWidthFraction(): Float {
    val root = composeTestRule.onRoot().getBoundsInRoot()
    val button = composeTestRule.onNodeWithTag(DeleteContactTestTags.BUTTON_DELETE).getBoundsInRoot()
    return button.width / root.width
  }

  private fun scrollTo(testTag: String) {
    composeTestRule.onNodeWithTag(DeleteContactTestTags.SCROLLER).performScrollToNode(hasTestTag(testTag))
  }

  private fun createState(
    groups: List<DeleteContactState.Group> = emptyList(),
    isLoading: Boolean = false,
    dialog: Dialog = Dialog.None
  ): DeleteContactState {
    return DeleteContactState(
      recipientId = RecipientId.from(1),
      contactName = "Katie Hall",
      groups = groups,
      isLoading = isLoading,
      dialog = dialog
    )
  }

  companion object {
    private const val TABLET = "w1280dp-h800dp"
  }
}
