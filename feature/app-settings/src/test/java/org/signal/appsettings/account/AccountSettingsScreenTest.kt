/*
 * Copyright 2025 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.appsettings.account

import android.app.Application
import android.text.InputType
import android.text.format.DateUtils
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.signal.appsettings.R
import org.signal.appsettings.account.AccountSettingsState.Dialog
import org.signal.appsettings.account.AccountSettingsState.LoadState
import org.signal.core.ui.compose.Dialogs
import org.signal.signallogin.SignalLoginTestTags

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AccountSettingsScreenTest {

  companion object {
    /** Fixed so the "Added ..." subtitle a row renders is something the test can predict. */
    private const val CREATED_AT = 1_700_000_000_000L
    private val ADDED_TIME: String = DateUtils.getRelativeDateTimeString(
      RuntimeEnvironment.getApplication(),
      CREATED_AT,
      DateUtils.DAY_IN_MILLIS,
      DateUtils.WEEK_IN_MILLIS,
      0
    ).toString()

    private val METHODS = listOf(
      TwoFactorMethod(id = 1, kind = TwoFactorMethod.Kind.AUTHENTICATOR_APP, name = "Bitwarden Authenticator", createdAt = CREATED_AT),
      TwoFactorMethod(id = 1, kind = TwoFactorMethod.Kind.PASSKEY, name = "Pixel Phone", createdAt = CREATED_AT)
    )
  }

  private val context: Application = RuntimeEnvironment.getApplication()

  @get:Rule
  val composeTestRule = createComposeRule()

  private val events = mutableListOf<AccountSettingsEvent>()
  private val interactionEvents: List<AccountSettingsEvent>
    get() = events.filterNot { it == AccountSettingsEvent.ScreenResumed }

  @Test
  fun givenANormalRegisteredUserWithAPin_whenIClickModifyPin_thenIExpectModifyPinEvent() {
    setContent(createState())

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_MODIFY_PIN).performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.ModifyPinClicked)
  }

  @Test
  fun givenUserWithPin_whenPinReminderToggleClicked_thenIExpectToggleEvent() {
    setContent(createState(hasPin = true, pinRemindersEnabled = true))

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_PIN_REMINDER)
      .assertIsDisplayed()
      .assertIsEnabled()
      .performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.PinRemindersToggled(false))
  }

  @Test
  fun givenUserWithoutPin_whenPinReminderDisplayed_thenRowIsDisabled() {
    setContent(createState(hasPin = false))

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_PIN_REMINDER)
      .assertIsDisplayed()
      .assertIsNotEnabled()
  }

  @Test
  fun givenRegistrationLockEnabled_whenToggleClicked_thenIExpectToggleEvent() {
    setContent(createState(hasPin = true, registrationLockEnabled = true))

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_REGISTRATION_LOCK)
      .assertIsDisplayed()
      .assertIsEnabled()
      .performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.RegistrationLockToggled(false))
  }

  @Test
  fun givenUserWithoutPin_whenRegistrationLockDisplayed_thenRowIsDisabled() {
    setContent(createState(hasPin = false, registrationLockEnabled = false))

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_REGISTRATION_LOCK)
      .assertIsDisplayed()
      .assertIsNotEnabled()
  }

  @Test
  fun givenNormalUser_whenAdvancedPinSettingsClicked_thenIExpectAdvancedPinSettingsEvent() {
    setContent(createState())

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_ADVANCED_PIN_SETTINGS)
      .assertIsDisplayed()
      .assertIsEnabled()
      .performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.AdvancedPinSettingsClicked)
  }

  @Test
  fun givenRegisteredUser_whenChangePhoneNumberClicked_thenIExpectChangePhoneNumberEvent() {
    setContent(createState(userUnregistered = false))

    scrollTo(AccountSettingsTestTags.ROW_CHANGE_PHONE_NUMBER)

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_CHANGE_PHONE_NUMBER)
      .assertIsDisplayed()
      .assertIsEnabled()
      .performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.ChangePhoneNumberClicked)
  }

  @Test(expected = AssertionError::class)
  fun whenUnregisteredUser_thenChangePhoneNumberNotDisplayed() {
    setContent(createState(userUnregistered = true))

    scrollTo(AccountSettingsTestTags.ROW_CHANGE_PHONE_NUMBER)
  }

  @Test
  fun givenNormalUser_whenTransferAccountClicked_thenIExpectTransferAccountEvent() {
    setContent(createState())

    scrollTo(AccountSettingsTestTags.ROW_TRANSFER_ACCOUNT)

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_TRANSFER_ACCOUNT)
      .assertIsDisplayed()
      .assertIsEnabled()
      .performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.TransferAccountClicked)
  }

  @Test
  fun givenNormalUser_whenRequestAccountDataClicked_thenIExpectRequestAccountDataEvent() {
    setContent(createState())

    scrollTo(AccountSettingsTestTags.ROW_REQUEST_ACCOUNT_DATA)

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_REQUEST_ACCOUNT_DATA)
      .assertIsDisplayed()
      .assertIsEnabled()
      .performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.RequestAccountDataClicked)
  }

  @Test
  fun givenDeprecatedClient_whenUpdateSignalClicked_thenIExpectUpdateSignalEvent() {
    setContent(createState(clientDeprecated = true))

    scrollTo(AccountSettingsTestTags.ROW_UPDATE_SIGNAL)

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_UPDATE_SIGNAL)
      .assertIsDisplayed()
      .assertHasClickAction()
      .performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.UpdateSignalClicked)
  }

  @Test
  fun givenUnregisteredUser_whenReRegisterClicked_thenIExpectReRegisterEvent() {
    setContent(createState(userUnregistered = true))

    scrollTo(AccountSettingsTestTags.ROW_RE_REGISTER)

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_RE_REGISTER)
      .assertIsDisplayed()
      .assertHasClickAction()
      .performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.ReRegisterClicked)
  }

  @Test
  fun givenDeprecatedClient_whenDeleteAllDataClicked_thenIExpectDeleteAllDataEvent() {
    setContent(createState(clientDeprecated = true))

    scrollTo(AccountSettingsTestTags.ROW_DELETE_ALL_DATA)

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_DELETE_ALL_DATA)
      .assertIsDisplayed()
      .performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.DeleteAllDataClicked)
  }

  @Test
  fun givenDeleteAllDataDialogInState_whenIDisplayScreen_thenIExpectDialogDisplayed() {
    setContent(createState(clientDeprecated = true, dialog = Dialog.ConfirmDeleteAllData))

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.DIALOG_CONFIRM_DELETE_ALL_DATA)
      .assertIsDisplayed()
  }

  @Test
  fun givenRegistrationLockDialogInState_whenIDisplayScreen_thenIExpectDialogDisplayed() {
    setContent(createState(dialog = Dialog.ConfirmRegistrationLock(enable = true)))

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.DIALOG_CONFIRM_REGISTRATION_LOCK)
      .assertIsDisplayed()
  }

  @Test
  fun givenPinDialogWithTooShortAPin_whenIDisplayScreen_thenIExpectConfirmDisabled() {
    setContent(createState(dialog = Dialog.ConfirmPinToDisableReminders(pin = "12", canSubmit = false)))

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.DIALOG_CONFIRM_PIN).assertIsDisplayed()
    composeTestRule.onNodeWithTag(Dialogs.TEST_TAG_ALERT_DIALOG_CONFIRM_BUTTON).assertIsNotEnabled()
  }

  @Test
  fun givenPinDialogWithALongEnoughPin_whenIClickConfirm_thenIExpectDisablePinRemindersEvent() {
    setContent(createState(dialog = Dialog.ConfirmPinToDisableReminders(pin = "1234", canSubmit = true)))

    composeTestRule.onNodeWithTag(Dialogs.TEST_TAG_ALERT_DIALOG_CONFIRM_BUTTON)
      .assertIsEnabled()
      .performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.DisablePinRemindersConfirmed)
  }

  @Test
  fun givenPinDialog_whenIClickKeyboardToggle_thenIExpectKeyboardToggledEvent() {
    setContent(createState(dialog = Dialog.ConfirmPinToDisableReminders()))

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.PIN_KEYBOARD_TOGGLE).performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.PinKeyboardToggled)
  }

  @Test
  fun givenAlphanumericPinDialog_whenDisplayed_thenPinInputDisablesSuggestionsAndPersonalizedLearning() {
    val editorInfo = capturePinDialogEditorInfo(isAlphanumericKeyboard = true)

    assertThat(editorInfo.inputType and InputType.TYPE_MASK_CLASS).isEqualTo(InputType.TYPE_CLASS_TEXT)
    assertThat(editorInfo.inputType and InputType.TYPE_MASK_VARIATION).isEqualTo(InputType.TYPE_TEXT_VARIATION_PASSWORD)
    assertThat(editorInfo.inputType and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT).isEqualTo(0)
    assertThat(editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING).isNotEqualTo(0)
  }

  @Test
  fun givenNumericPinDialog_whenDisplayed_thenPinInputUsesPasswordVariationAndDisablesPersonalizedLearning() {
    val editorInfo = capturePinDialogEditorInfo(isAlphanumericKeyboard = false)

    assertThat(editorInfo.inputType and InputType.TYPE_MASK_CLASS).isEqualTo(InputType.TYPE_CLASS_NUMBER)
    assertThat(editorInfo.inputType and InputType.TYPE_MASK_VARIATION).isEqualTo(InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    assertThat(editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING).isNotEqualTo(0)
  }

  @Test
  fun givenNormalUser_whenDeleteAccountClicked_thenIExpectDeleteAccountEvent() {
    setContent(createState())

    scrollTo(AccountSettingsTestTags.ROW_DELETE_ACCOUNT)

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_DELETE_ACCOUNT)
      .assertIsDisplayed()
      .assertIsEnabled()
      .performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.DeleteAccountClicked)
  }

  @Test
  fun givenDeprecatedClient_whenDeleteAccountDisplayed_thenDisabled() {
    setContent(createState(clientDeprecated = true))

    scrollTo(AccountSettingsTestTags.ROW_DELETE_ACCOUNT)

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_DELETE_ACCOUNT)
      .assertIsDisplayed()
      .assertIsNotEnabled()
  }

  @Test
  fun givenUnregisteredUser_whenDeleteAccountDisplayed_thenDisabled() {
    setContent(createState(userUnregistered = true))

    scrollTo(AccountSettingsTestTags.ROW_DELETE_ACCOUNT)

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_DELETE_ACCOUNT)
      .assertIsDisplayed()
      .assertIsNotEnabled()
  }

  @Test
  fun whenUnregisteredButCanTransfer_thenTransferAccountEnabled() {
    setContent(createState(userUnregistered = true, canTransferWhileUnregistered = true))

    scrollTo(AccountSettingsTestTags.ROW_TRANSFER_ACCOUNT)

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_TRANSFER_ACCOUNT)
      .assertIsDisplayed()
      .assertIsEnabled()
  }

  @Test
  fun givenUnregisteredAndCannotTransfer_whenTransferAccountDisabled() {
    setContent(createState(userUnregistered = true, canTransferWhileUnregistered = false))

    scrollTo(AccountSettingsTestTags.ROW_TRANSFER_ACCOUNT)

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_TRANSFER_ACCOUNT)
      .assertIsDisplayed()
      .assertIsNotEnabled()
  }

  @Test
  fun givenNoSignalLogin_whenScreenDisplayed_thenTwoFactorSectionIsAbsent() {
    setContent(createState())

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.CARD_SIGNAL_LOGIN).assertDoesNotExist()
    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_SET_UP_TWO_FACTOR).assertDoesNotExist()
  }

  @Test
  fun givenASignalLogin_whenScreenDisplayed_thenTheSectionIsLabelledBeta() {
    setContent(createState(signalLogin = signalLogin()))

    composeTestRule.onNodeWithTag(SignalLoginTestTags.BETA_TAG).assertIsDisplayed()
  }

  @Test
  fun givenASignalLogin_whenIClickTheSignalLoginCard_thenIExpectAccountAndRecoveryEvent() {
    setContent(createState(signalLogin = signalLogin()))

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.CARD_SIGNAL_LOGIN).performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.AccountAndRecoveryClicked)
  }

  @Test
  fun givenASignalLogin_whenIPickAuthenticatorAppFromTheSetUpMenu_thenIExpectAddTotpAppEvent() {
    setContent(createState(signalLogin = signalLogin()))

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_SET_UP_TWO_FACTOR).performClick()
    composeTestRule.onNodeWithTag(AccountSettingsTestTags.MENU_ITEM_AUTHENTICATOR_APP).performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.AddTotpAppClicked)
  }

  @Test
  fun givenTwoFactorMethods_whenScreenDisplayed_thenIExpectARowPerMethod() {
    setContent(createState(signalLogin = signalLogin(twoFactorMethods = METHODS)))

    for (method in METHODS) {
      val name = method.name!!
      composeTestRule.onNodeWithTag(AccountSettingsTestTags.SCROLLER).performScrollToNode(hasText(name))
      composeTestRule.onNodeWithText(name).assertIsDisplayed()
    }
  }

  @Test
  fun givenAMethodWhoseMetadataCouldntBeRead_whenScreenDisplayed_thenIExpectAnUnknownRowThatCanStillBeRemoved() {
    val method = TwoFactorMethod(id = 1, kind = TwoFactorMethod.Kind.AUTHENTICATOR_APP, name = null, createdAt = null)
    setContent(createState(signalLogin = signalLogin(twoFactorMethods = listOf(method))))

    val unknown = context.getString(R.string.AccountSettingsFragment__unknown)
    composeTestRule.onNodeWithTag(AccountSettingsTestTags.SCROLLER).performScrollToNode(hasText(unknown))
    composeTestRule.onNodeWithText(unknown).assertIsDisplayed()
    composeTestRule.onNodeWithText(context.getString(R.string.AccountSettingsFragment__authenticator_app)).assertIsDisplayed()

    composeTestRule.onAllNodesWithTag(AccountSettingsTestTags.BUTTON_METHOD_MENU)[0].performClick()
    composeTestRule.onNodeWithTag(AccountSettingsTestTags.MENU_ITEM_REMOVE).performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.RemoveMethodClicked(method))
  }

  /** Authenticator apps and passkeys share one list, so a row's subtitle is what says which kind it is. */
  @Test
  fun givenTwoFactorMethods_whenScreenDisplayed_thenEachRowSaysWhatKindItIs() {
    setContent(createState(signalLogin = signalLogin(twoFactorMethods = METHODS)))

    for (kind in listOf(R.string.AccountSettingsFragment__authenticator_app, R.string.AccountSettingsFragment__passkey)) {
      val label = context.getString(R.string.AccountSettingsFragment__s_added_s, context.getString(kind), ADDED_TIME)
      composeTestRule.onNodeWithTag(AccountSettingsTestTags.SCROLLER).performScrollToNode(hasText(label))
      composeTestRule.onNodeWithText(label).assertIsDisplayed()
    }
  }

  @Test
  fun givenTwoFactorMethods_whenIClickRenameInTheMenu_thenIExpectRenameMethodEvent() {
    setContent(createState(signalLogin = signalLogin(twoFactorMethods = METHODS)))

    scrollTo(AccountSettingsTestTags.ROW_TWO_FACTOR_METHOD)
    composeTestRule.onAllNodesWithTag(AccountSettingsTestTags.BUTTON_METHOD_MENU)[0].performClick()
    composeTestRule.onNodeWithTag(AccountSettingsTestTags.MENU_ITEM_RENAME).performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.RenameMethodClicked(METHODS[0]))
  }

  @Test
  fun givenTwoFactorMethods_whenIClickRemoveInTheMenu_thenIExpectRemoveMethodEvent() {
    setContent(createState(signalLogin = signalLogin(twoFactorMethods = METHODS)))

    scrollTo(AccountSettingsTestTags.ROW_TWO_FACTOR_METHOD)
    composeTestRule.onAllNodesWithTag(AccountSettingsTestTags.BUTTON_METHOD_MENU)[0].performClick()
    composeTestRule.onNodeWithTag(AccountSettingsTestTags.MENU_ITEM_REMOVE).performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.RemoveMethodClicked(METHODS[0]))
  }

  @Test
  fun givenTheConfirmRemoveDialog_whenIConfirm_thenIExpectRemoveMethodConfirmedForThatMethod() {
    setContent(createState(signalLogin = signalLogin(twoFactorMethods = METHODS), dialog = Dialog.ConfirmRemoveMethod(METHODS[0])))

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.DIALOG_CONFIRM_REMOVE_METHOD).assertIsDisplayed()
    composeTestRule.onNodeWithTag(Dialogs.TEST_TAG_ALERT_DIALOG_CONFIRM_BUTTON).performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.RemoveMethodConfirmed(METHODS[0]))
  }

  @Test
  fun givenTheConfirmRemoveDialogForAPasskey_whenIConfirm_thenIExpectRemoveMethodConfirmedForThatPasskey() {
    setContent(createState(signalLogin = signalLogin(twoFactorMethods = METHODS), dialog = Dialog.ConfirmRemoveMethod(METHODS[1])))

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.DIALOG_CONFIRM_REMOVE_METHOD).assertIsDisplayed()
    composeTestRule.onNodeWithTag(Dialogs.TEST_TAG_ALERT_DIALOG_CONFIRM_BUTTON).performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.RemoveMethodConfirmed(METHODS[1]))
  }

  @Test
  fun givenTheSetUpMenu_whenITapPasskey_thenIExpectAddPasskeyClicked() {
    setContent(createState(signalLogin = signalLogin()))

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_SET_UP_TWO_FACTOR).performClick()
    composeTestRule.onNodeWithTag(AccountSettingsTestTags.MENU_ITEM_PASSKEY).performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.AddPasskeyClicked)
  }

  /** A device with no way to run a passkey ceremony shouldn't be offered one. */
  @Test
  fun givenPasskeysAreUnsupported_whenIOpenTheSetUpMenu_thenIExpectNoPasskeyOption() {
    setContent(createState(signalLogin = signalLogin(), arePasskeysSupported = false))

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_SET_UP_TWO_FACTOR).performClick()

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.MENU_ITEM_PASSKEY).assertDoesNotExist()
    composeTestRule.onNodeWithTag(AccountSettingsTestTags.MENU_ITEM_AUTHENTICATOR_APP).assertIsDisplayed()
  }

  @Test
  fun givenTheMaxAppsDialog_whenIClickLearnMore_thenIExpectLearnMoreAndDismissEvents() {
    setContent(createState(signalLogin = signalLogin(), dialog = Dialog.MaxTotpAppsReached))

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.DIALOG_MAX_TOTP_APPS_REACHED).assertIsDisplayed()
    composeTestRule.onNodeWithTag(Dialogs.TEST_TAG_ALERT_DIALOG_DISMISS_BUTTON).performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.LearnMoreClicked("https://support.signal.org/hc/articles/11228705649690"))
    assertThat(interactionEvents).contains(AccountSettingsEvent.DialogDismissed)
  }

  @Test
  fun givenTheMaxTwoFactorMethodsDialog_whenIClickLearnMore_thenIExpectLearnMoreAndDismissEvents() {
    setContent(createState(signalLogin = signalLogin(), dialog = Dialog.MaxTwoFactorMethodsReached))

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.DIALOG_MAX_TWO_FACTOR_METHODS_REACHED).assertIsDisplayed()
    composeTestRule.onNodeWithTag(Dialogs.TEST_TAG_ALERT_DIALOG_DISMISS_BUTTON).performClick()

    assertThat(interactionEvents).contains(AccountSettingsEvent.LearnMoreClicked("https://support.signal.org/hc/articles/11228705649690"))
    assertThat(interactionEvents).contains(AccountSettingsEvent.DialogDismissed)
  }

  @Test
  fun whenIClickTheSignalLoginLearnMore_thenIExpectLearnMoreForTheSignalLoginArticle() {
    setContent(createState(signalLogin = signalLogin()))

    scrollTo(AccountSettingsTestTags.LINK_SIGNAL_LOGIN_LEARN_MORE)
    clickLink(AccountSettingsTestTags.LINK_SIGNAL_LOGIN_LEARN_MORE)

    assertThat(interactionEvents).contains(AccountSettingsEvent.LearnMoreClicked("https://support.signal.org/hc/articles/11197884108826"))
  }

  @Test
  fun whenIClickTheTwoFactorLearnMore_thenIExpectLearnMoreForTheTwoFactorArticle() {
    setContent(createState(signalLogin = signalLogin()))

    scrollTo(AccountSettingsTestTags.LINK_TWO_FACTOR_LEARN_MORE)
    clickLink(AccountSettingsTestTags.LINK_TWO_FACTOR_LEARN_MORE)

    assertThat(interactionEvents).contains(AccountSettingsEvent.LearnMoreClicked("https://support.signal.org/hc/articles/11228705649690"))
  }

  @Test
  fun whenTheTwoFactorListHasntArrived_thenIExpectASpinnerRatherThanAnEmptyList() {
    setContent(createState(signalLogin = signalLogin(loadState = LoadState.LOADING)))

    scrollTo(AccountSettingsTestTags.TWO_FACTOR_LOADING)
    composeTestRule.onNodeWithTag(AccountSettingsTestTags.TWO_FACTOR_LOADING).assertIsDisplayed()
  }

  /** An account we couldn't ask about is not an account with no second factors. */
  @Test
  fun givenTheTwoFactorListCouldntBeLoaded_whenScreenDisplayed_thenIExpectTheFailureMessage() {
    setContent(createState(signalLogin = signalLogin(loadState = LoadState.NETWORK_FAILURE)))

    scrollTo(AccountSettingsTestTags.TWO_FACTOR_LOAD_FAILED_MESSAGE)
    composeTestRule.onNodeWithTag(AccountSettingsTestTags.TWO_FACTOR_LOAD_FAILED_MESSAGE).assertIsDisplayed()
    composeTestRule.onNodeWithTag(AccountSettingsTestTags.TWO_FACTOR_LOADING).assertDoesNotExist()
  }

  @Test
  fun givenAPhoneNumberlessAccount_whenScreenDisplayed_thenPinSectionIsAbsent() {
    setContent(createState(isPhoneNumberless = true))

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_MODIFY_PIN).assertDoesNotExist()
    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_PIN_REMINDER).assertDoesNotExist()
    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_REGISTRATION_LOCK).assertDoesNotExist()
    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_ADVANCED_PIN_SETTINGS).assertDoesNotExist()
  }

  @Test
  fun givenAPhoneNumberlessAccount_whenScreenDisplayed_thenChangePhoneNumberIsAbsent() {
    setContent(createState(isPhoneNumberless = true))

    composeTestRule.onNodeWithTag(AccountSettingsTestTags.ROW_CHANGE_PHONE_NUMBER).assertDoesNotExist()
  }

  private fun setContent(state: AccountSettingsState) {
    composeTestRule.setContent {
      AccountSettingsScreen(
        state = state,
        onEvent = { events += it }
      )
    }
  }

  @OptIn(ExperimentalComposeUiApi::class)
  private fun capturePinDialogEditorInfo(isAlphanumericKeyboard: Boolean): EditorInfo {
    var capturedEditorInfo: EditorInfo? = null

    composeTestRule.setContent {
      InterceptPlatformTextInput(
        interceptor = { request, nextHandler ->
          val editorInfo = EditorInfo()
          request.createInputConnection(editorInfo)
          capturedEditorInfo = editorInfo
          nextHandler.startInputMethod(request)
        }
      ) {
        AccountSettingsScreen(
          state = createState(dialog = Dialog.ConfirmPinToDisableReminders(isAlphanumericKeyboard = isAlphanumericKeyboard)),
          onEvent = { events += it }
        )
      }
    }

    composeTestRule.waitForIdle()
    assertThat(capturedEditorInfo).isNotNull()
    return capturedEditorInfo!!
  }

  private fun signalLogin(
    twoFactorMethods: List<TwoFactorMethod> = emptyList(),
    loadState: LoadState = LoadState.LOADED,
    maxTotpApps: Int = 2,
    maxTwoFactorMethods: Int = 10
  ): AccountSettingsState.SignalLogin {
    return AccountSettingsState.SignalLogin(twoFactorMethods = twoFactorMethods, loadState = loadState, maxTotpApps = maxTotpApps, maxTwoFactorMethods = maxTwoFactorMethods)
  }

  /** Links inside an [androidx.compose.ui.text.AnnotatedString] have no bounds to tap, so their click action is invoked directly. */
  private fun clickLink(testTag: String) {
    composeTestRule.onNodeWithTag(testTag)
      .onChildren()
      .onFirst()
      .performSemanticsAction(SemanticsActions.OnClick)
  }

  private fun scrollTo(testTag: String) {
    composeTestRule.onNodeWithTag(AccountSettingsTestTags.SCROLLER)
      .performScrollToNode(hasTestTag(testTag))
  }

  private fun createState(
    hasPin: Boolean = true,
    hasRestoredAep: Boolean = true,
    pinRemindersEnabled: Boolean = true,
    registrationLockEnabled: Boolean = true,
    userUnregistered: Boolean = false,
    clientDeprecated: Boolean = false,
    canTransferWhileUnregistered: Boolean = true,
    isPhoneNumberless: Boolean = false,
    arePasskeysSupported: Boolean = true,
    signalLogin: AccountSettingsState.SignalLogin? = null,
    dialog: Dialog = Dialog.None
  ): AccountSettingsState {
    return AccountSettingsState(
      hasPin = hasPin,
      hasRestoredAep = hasRestoredAep,
      pinRemindersEnabled = pinRemindersEnabled,
      registrationLockEnabled = registrationLockEnabled,
      userUnregistered = userUnregistered,
      clientDeprecated = clientDeprecated,
      canTransferWhileUnregistered = canTransferWhileUnregistered,
      isPhoneNumberless = isPhoneNumberless,
      arePasskeysSupported = arePasskeysSupported,
      signalLogin = signalLogin,
      dialog = dialog
    )
  }
}
