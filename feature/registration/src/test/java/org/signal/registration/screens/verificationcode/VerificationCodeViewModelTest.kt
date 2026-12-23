/*
 * Copyright 2025 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.registration.screens.verificationcode

import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNull
import assertk.assertions.isTrue
import assertk.assertions.prop
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Ignore
import org.junit.Test
import org.signal.core.models.AccountEntropyPool
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.PNI
import org.signal.libsignal.net.RequestResult
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.network.api.RegistrationApiV2.RegisterAccountError
import org.signal.network.api.RegistrationApiV2.RegisterAccountResponse
import org.signal.network.api.RegistrationApiV2.RequestVerificationCodeError
import org.signal.network.api.RegistrationApiV2.SessionMetadata
import org.signal.network.api.RegistrationApiV2.SubmitVerificationCodeError
import org.signal.network.api.RegistrationApiV2.ThirdPartyServiceErrorResponse
import org.signal.network.api.RegistrationApiV2.VerificationCodeTransport
import org.signal.registration.KeyMaterial
import org.signal.registration.PendingRestoreOption
import org.signal.registration.PreExistingRegistrationData
import org.signal.registration.RegisteredAccountData
import org.signal.registration.RegistrationFlowEvent
import org.signal.registration.RegistrationFlowState
import org.signal.registration.RegistrationRepository
import org.signal.registration.RegistrationRoute
import org.signal.registration.VerificationCodeRequest
import org.signal.uicomponents.codeentryfield.CodeEntryFieldEvents
import java.util.UUID
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class VerificationCodeViewModelTest {

  private val testAci = ACI.from(UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"))

  private val testDispatcher = StandardTestDispatcher()

  private lateinit var viewModel: VerificationCodeViewModel
  private lateinit var mockRepository: RegistrationRepository
  private lateinit var parentState: MutableStateFlow<RegistrationFlowState>
  private lateinit var emittedEvents: MutableList<RegistrationFlowEvent>
  private lateinit var parentEventEmitter: (RegistrationFlowEvent) -> Unit
  private lateinit var emittedStates: MutableList<VerificationCodeState>
  private lateinit var stateEmitter: (VerificationCodeState) -> Unit

  @Before
  fun setup() {
    Dispatchers.setMain(testDispatcher)
    mockRepository = mockk(relaxed = true)
    // Initialize with valid session data to prevent ResetState emission during ViewModel initialization
    parentState = MutableStateFlow(
      RegistrationFlowState(
        sessionMetadata = createSessionMetadata(),
        sessionE164 = "+15551234567"
      )
    )
    emittedEvents = mutableListOf()
    parentEventEmitter = { event -> emittedEvents.add(event) }
    emittedStates = mutableListOf()
    stateEmitter = { state -> emittedStates.add(state) }
    viewModel = VerificationCodeViewModel(mockRepository, parentState, parentEventEmitter)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  // ==================== ParentStateChanged Tests ====================

  @Test
  fun `ParentStateChanged with null sessionMetadata emits ResetState`() = runTest {
    val state = VerificationCodeState()
    val parentFlowState = RegistrationFlowState(
      sessionMetadata = null,
      sessionE164 = "+15551234567"
    )

    viewModel.applyEvent(state, VerificationCodeScreenEvents.ParentStateChanged(parentFlowState), stateEmitter)

    assertThat(emittedEvents).hasSize(1)
    assertThat(emittedEvents.first()).isEqualTo(RegistrationFlowEvent.ResetState)
  }

  @Test
  fun `ParentStateChanged with null sessionE164 emits ResetState`() = runTest {
    val state = VerificationCodeState()
    val parentFlowState = RegistrationFlowState(
      sessionMetadata = createSessionMetadata(),
      sessionE164 = null
    )

    viewModel.applyEvent(state, VerificationCodeScreenEvents.ParentStateChanged(parentFlowState), stateEmitter)

    assertThat(emittedEvents).hasSize(1)
    assertThat(emittedEvents.first()).isEqualTo(RegistrationFlowEvent.ResetState)
  }

  @Test
  fun `ParentStateChanged with both null values emits ResetState`() = runTest {
    val state = VerificationCodeState()
    val parentFlowState = RegistrationFlowState(
      sessionMetadata = null,
      sessionE164 = null
    )

    viewModel.applyEvent(state, VerificationCodeScreenEvents.ParentStateChanged(parentFlowState), stateEmitter)

    assertThat(emittedEvents).hasSize(1)
    assertThat(emittedEvents.first()).isEqualTo(RegistrationFlowEvent.ResetState)
  }

  @Test
  fun `ParentStateChanged with valid session copies metadata and e164`() = runTest {
    val state = VerificationCodeState()
    val sessionMetadata = createSessionMetadata(id = "test-session")
    val e164 = "+15551234567"
    val parentFlowState = RegistrationFlowState(
      sessionMetadata = sessionMetadata,
      sessionE164 = e164
    )

    viewModel.applyEvent(state, VerificationCodeScreenEvents.ParentStateChanged(parentFlowState), stateEmitter)

    assertThat(emittedEvents).hasSize(0)
    assertThat(emittedStates.last().sessionMetadata).isEqualTo(sessionMetadata)
    assertThat(emittedStates.last().e164).isEqualTo(e164)
  }

  @Test
  fun `ParentStateChanged preserves existing snackbars`() = runTest {
    val state = VerificationCodeState(snackbars = VerificationCodeState.Snackbars(networkError = true))
    val sessionMetadata = createSessionMetadata()
    val parentFlowState = RegistrationFlowState(
      sessionMetadata = sessionMetadata,
      sessionE164 = "+15551234567"
    )

    viewModel.applyEvent(state, VerificationCodeScreenEvents.ParentStateChanged(parentFlowState), stateEmitter)

    assertThat(emittedStates.last().snackbars.networkError).isTrue()
  }

  // ==================== applyEvent: Snackbar Dismissal Tests ====================

  @Test
  fun `NetworkErrorSnackbarDismissed clears only the network error snackbar`() = runTest {
    val initialState = VerificationCodeState(
      snackbars = VerificationCodeState.Snackbars(networkError = true, incorrectVerificationCode = true)
    )

    viewModel.applyEvent(
      initialState,
      VerificationCodeScreenEvents.NetworkErrorSnackbarDismissed,
      stateEmitter
    )

    assertThat(emittedStates.last().snackbars).isEqualTo(VerificationCodeState.Snackbars(incorrectVerificationCode = true))
  }

  @Test
  fun `NetworkErrorSnackbarDismissed with no snackbars showing leaves snackbars cleared`() = runTest {
    val initialState = VerificationCodeState()

    viewModel.applyEvent(
      initialState,
      VerificationCodeScreenEvents.NetworkErrorSnackbarDismissed,
      stateEmitter
    )

    assertThat(emittedStates.last().snackbars).isEqualTo(VerificationCodeState.Snackbars())
  }

  // ==================== Code Entry Tests ====================

  @Test
  fun `the code field state is mirrored into screen state`() = runTest(testDispatcher) {
    backgroundScope.launch { viewModel.state.collect {} }
    advanceUntilIdle()

    viewModel.onEvent(VerificationCodeScreenEvents.CodeEntryEvent(CodeEntryFieldEvents.CodeChanged("123")))
    advanceUntilIdle()

    assertThat(viewModel.state.value.codeEntry.code).isEqualTo("123")
    coVerify(exactly = 0) { mockRepository.submitVerificationCode(any(), any()) }
  }

  @Test
  fun `completing the code in the code field submits it`() = runTest(testDispatcher) {
    val sessionMetadata = givenIncorrectCodeSubmission()

    backgroundScope.launch { viewModel.state.collect {} }
    advanceUntilIdle()

    viewModel.onEvent(VerificationCodeScreenEvents.CodeEntryEvent(CodeEntryFieldEvents.CodeChanged("123456")))
    advanceUntilIdle()

    coVerify(exactly = 1) { mockRepository.submitVerificationCode(sessionMetadata.id, "123456") }
  }

  @Test
  fun `an incorrect code clears the code field`() = runTest(testDispatcher) {
    givenIncorrectCodeSubmission()

    backgroundScope.launch { viewModel.state.collect {} }
    advanceUntilIdle()

    viewModel.onEvent(VerificationCodeScreenEvents.CodeEntryEvent(CodeEntryFieldEvents.CodeChanged("123456")))
    advanceUntilIdle()

    assertThat(viewModel.state.value.codeEntry.code).isEqualTo("")
    assertThat(viewModel.state.value.codeEntry.pendingOverwrite).isEqualTo("")
    assertThat(viewModel.state.value.snackbars.incorrectVerificationCode).isTrue()
  }

  @Test
  fun `CodeEntered while already submitting is ignored`() = runTest {
    val initialState = VerificationCodeState(
      sessionMetadata = createSessionMetadata(),
      e164 = "+15551234567",
      isSubmittingCode = true
    )

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.CodeEntered("123456"), stateEmitter)

    coVerify(exactly = 0) { mockRepository.submitVerificationCode(any(), any()) }
  }

  // ==================== SMS Auto-Fill Tests ====================

  @Test
  fun `CodeAutoFilled fills the code field and submits the code`() = runTest(testDispatcher) {
    val sessionMetadata = givenIncorrectCodeSubmission()

    backgroundScope.launch { viewModel.state.collect {} }
    advanceUntilIdle()

    viewModel.onEvent(VerificationCodeScreenEvents.CodeAutoFilled("123456"))
    advanceUntilIdle()

    coVerify(exactly = 1) { mockRepository.submitVerificationCode(sessionMetadata.id, "123456") }
  }

  @Test
  fun `CodeAutoFilled places the code in the code field while it is submitted`() = runTest(testDispatcher) {
    givenIncorrectCodeSubmission()
    coEvery { mockRepository.submitVerificationCode(any(), any()) } coAnswers { awaitCancellation() }

    backgroundScope.launch { viewModel.state.collect {} }
    advanceUntilIdle()

    viewModel.onEvent(VerificationCodeScreenEvents.CodeAutoFilled("123456"))
    advanceUntilIdle()

    assertThat(viewModel.state.value.codeEntry.code).isEqualTo("123456")
    assertThat(viewModel.state.value.codeEntry.pendingOverwrite).isEqualTo("123456")
    assertThat(viewModel.state.value.isSubmittingCode).isTrue()
  }

  @Test
  fun `CodeAutoFilled replaces a partially typed code`() = runTest(testDispatcher) {
    val sessionMetadata = givenIncorrectCodeSubmission()

    backgroundScope.launch { viewModel.state.collect {} }
    advanceUntilIdle()

    viewModel.onEvent(VerificationCodeScreenEvents.CodeEntryEvent(CodeEntryFieldEvents.CodeChanged("98")))
    advanceUntilIdle()
    viewModel.onEvent(VerificationCodeScreenEvents.CodeAutoFilled("123456"))
    advanceUntilIdle()

    coVerify(exactly = 1) { mockRepository.submitVerificationCode(sessionMetadata.id, "123456") }
    coVerify(exactly = 0) { mockRepository.submitVerificationCode(any(), "98") }
  }

  @Test
  fun `CodeAutoFilled with a code longer than the field is ignored`() = runTest(testDispatcher) {
    givenIncorrectCodeSubmission()

    backgroundScope.launch { viewModel.state.collect {} }
    advanceUntilIdle()

    viewModel.onEvent(VerificationCodeScreenEvents.CodeAutoFilled("12345678"))
    advanceUntilIdle()

    coVerify(exactly = 0) { mockRepository.submitVerificationCode(any(), any()) }
    assertThat(viewModel.state.value.codeEntry.code).isEqualTo("")
    assertThat(viewModel.state.value.codeEntry.pendingOverwrite).isNull()
  }

  @Test
  fun `CodeAutoFilled with a code shorter than the field is ignored`() = runTest(testDispatcher) {
    givenIncorrectCodeSubmission()

    backgroundScope.launch { viewModel.state.collect {} }
    advanceUntilIdle()

    viewModel.onEvent(VerificationCodeScreenEvents.CodeAutoFilled("123"))
    advanceUntilIdle()

    assertThat(viewModel.state.value.codeEntry.code).isEqualTo("")
    assertThat(viewModel.state.value.codeEntry.pendingOverwrite).isNull()
  }

  @Test
  fun `CodeAutoFilled while submitting is ignored`() = runTest(testDispatcher) {
    viewModel.applyEvent(VerificationCodeState(isSubmittingCode = true), VerificationCodeScreenEvents.CodeAutoFilled("123456"), stateEmitter)
    advanceUntilIdle()

    assertThat(viewModel.state.value.codeEntry.pendingOverwrite).isNull()
  }

  @Test
  fun `codes from the SMS retriever flow are submitted`() = runTest(testDispatcher) {
    val sessionMetadata = givenIncorrectCodeSubmission()
    val smsCodes = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val vm = VerificationCodeViewModel(mockRepository, parentState, parentEventEmitter, smsCodes)

    backgroundScope.launch { vm.state.collect {} }
    advanceUntilIdle()

    smsCodes.emit("123456")
    advanceUntilIdle()

    coVerify(exactly = 1) { mockRepository.submitVerificationCode(sessionMetadata.id, "123456") }
  }

  // ==================== applyEvent: WrongNumber Tests ====================

  @Test
  fun `WrongNumber navigates to PhoneNumberEntry`() = runTest {
    val initialState = VerificationCodeState()

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.WrongNumber, stateEmitter)

    assertThat(emittedEvents).hasSize(1)
    assertThat(emittedEvents.first())
      .isInstanceOf<RegistrationFlowEvent.NavigateToScreen>()
      .prop(RegistrationFlowEvent.NavigateToScreen::route)
      .isInstanceOf<RegistrationRoute.PhoneNumberEntry>()
  }

  // ==================== applyEvent: CodeEntered Tests ====================

  @Test
  fun `CodeEntered emits isSubmittingCode true then false`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.NonSuccess(
        SubmitVerificationCodeError.InvalidSessionIdOrVerificationCode("Wrong code")
      )

    viewModel.applyEvent(
      initialState,
      VerificationCodeScreenEvents.CodeEntered("123456"),
      stateEmitter
    )

    // First emitted state should have isSubmittingCode = true
    assertThat(emittedStates.first().isSubmittingCode).isTrue()
    // Final emitted state should have isSubmittingCode = false
    assertThat(emittedStates.last().isSubmittingCode).isEqualTo(false)
  }

  @Test
  fun `CodeEntered emits ResetState when sessionMetadata is null`() = runTest {
    val initialState = VerificationCodeState(sessionMetadata = null)

    viewModel.applyEvent(
      initialState,
      VerificationCodeScreenEvents.CodeEntered("123456"),
      stateEmitter
    )

    assertThat(emittedStates.last()).isEqualTo(initialState)
    assertThat(emittedEvents).hasSize(1)
    assertThat(emittedEvents.first())
      .isInstanceOf<RegistrationFlowEvent.ResetState>()
  }

  @Test
  fun `CodeEntered with success registers account and navigates to PinCreate for new user`() = runTest {
    val sessionMetadata = createSessionMetadata(verified = true)
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    val registerResponse = createRegisterAccountResponse(storageCapable = false)
    val keyMaterial = mockk<KeyMaterial>(relaxed = true)

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.Success(sessionMetadata)
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(registerResponse, keyMaterial, testAci))

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.CodeEntered("123456"), stateEmitter)

    assertThat(emittedEvents).hasSize(3)
    assertThat(emittedEvents[0])
      .isInstanceOf<RegistrationFlowEvent.VerificationCodeAccepted>()
      .prop(RegistrationFlowEvent.VerificationCodeAccepted::code)
      .isEqualTo("123456")
    assertThat(emittedEvents[1]).isInstanceOf<RegistrationFlowEvent.Registered>()
    assertThat(emittedEvents[2])
      .isInstanceOf<RegistrationFlowEvent.NavigateToScreen>()
      .prop(RegistrationFlowEvent.NavigateToScreen::route)
      .isInstanceOf<RegistrationRoute.PinCreate>()
  }

  @Test
  fun `CodeEntered reregistration with no pending restore option navigates to ArchiveRestoreSelection`() = runTest {
    val sessionMetadata = createSessionMetadata(verified = true)
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    val registerResponse = createRegisterAccountResponse(storageCapable = true, reregistration = true)
    val keyMaterial = mockk<KeyMaterial>(relaxed = true)

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.Success(sessionMetadata)
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(registerResponse, keyMaterial, testAci))

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.CodeEntered("123456"), stateEmitter)

    assertThat(emittedEvents[2])
      .isInstanceOf<RegistrationFlowEvent.NavigateToScreen>()
      .prop(RegistrationFlowEvent.NavigateToScreen::route)
      .isInstanceOf<RegistrationRoute.ArchiveRestoreSelection>()
  }

  @Test
  fun `CodeEntered reregistration after pre-registration restore skips ArchiveRestoreSelection`() = runTest {
    parentState.value = parentState.value.copy(pendingRestoreOption = PendingRestoreOption.LocalBackup)

    val sessionMetadata = createSessionMetadata(verified = true)
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    val registerResponse = createRegisterAccountResponse(storageCapable = true, reregistration = true)
    val keyMaterial = mockk<KeyMaterial>(relaxed = true)

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.Success(sessionMetadata)
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(registerResponse, keyMaterial, testAci))

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.CodeEntered("123456"), stateEmitter)

    assertThat(emittedEvents[2])
      .isInstanceOf<RegistrationFlowEvent.NavigateToScreen>()
      .prop(RegistrationFlowEvent.NavigateToScreen::route)
      .isInstanceOf<RegistrationRoute.PinEntryForSvrRestore>()
  }

  @Test
  fun `CodeEntered reregistration with preExistingRegistrationData skips ArchiveRestoreSelection`() = runTest {
    parentState.value = parentState.value.copy(preExistingRegistrationData = mockk<PreExistingRegistrationData>(relaxed = true))

    val sessionMetadata = createSessionMetadata(verified = true)
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    val registerResponse = createRegisterAccountResponse(storageCapable = true, reregistration = true)
    val keyMaterial = mockk<KeyMaterial>(relaxed = true)

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.Success(sessionMetadata)
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(registerResponse, keyMaterial, testAci))

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.CodeEntered("123456"), stateEmitter)

    assertThat(emittedEvents[2])
      .isInstanceOf<RegistrationFlowEvent.NavigateToScreen>()
      .prop(RegistrationFlowEvent.NavigateToScreen::route)
      .isInstanceOf<RegistrationRoute.PinEntryForSvrRestore>()
  }

  @Test
  fun `CodeEntered reregistration after a backup was already restored skips ArchiveRestoreSelection`() = runTest {
    parentState.value = parentState.value.copy(hasRestoredBackup = true)

    val sessionMetadata = createSessionMetadata(verified = true)
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    val registerResponse = createRegisterAccountResponse(storageCapable = true, reregistration = true)
    val keyMaterial = mockk<KeyMaterial>(relaxed = true)

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.Success(sessionMetadata)
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(registerResponse, keyMaterial, testAci))

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.CodeEntered("123456"), stateEmitter)

    assertThat(emittedEvents[2])
      .isInstanceOf<RegistrationFlowEvent.NavigateToScreen>()
      .prop(RegistrationFlowEvent.NavigateToScreen::route)
      .isInstanceOf<RegistrationRoute.PinEntryForSvrRestore>()
  }

  @Test
  fun `CodeEntered re-registering the same number passes the pre-existing key material to the repository`() = runTest {
    val preExisting = createPreExistingRegistrationData(e164 = "+15551234567")
    parentState.value = parentState.value.copy(preExistingRegistrationData = preExisting)

    val sessionMetadata = createSessionMetadata(verified = true)
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.Success(sessionMetadata)
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(createRegisterAccountResponse(reregistration = true), mockk<KeyMaterial>(relaxed = true), testAci))

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.CodeEntered("123456"), stateEmitter)

    coVerify {
      mockRepository.registerAccountWithSession(
        e164 = "+15551234567",
        sessionId = sessionMetadata.id,
        skipDeviceTransfer = true,
        preExistingRegistrationData = preExisting
      )
    }
  }

  @Test
  fun `CodeEntered registering a different number than the pre-existing one does not pass the pre-existing key material`() = runTest {
    parentState.value = parentState.value.copy(preExistingRegistrationData = createPreExistingRegistrationData(e164 = "+15557654321"))

    val sessionMetadata = createSessionMetadata(verified = true)
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.Success(sessionMetadata)
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(createRegisterAccountResponse(reregistration = true), mockk<KeyMaterial>(relaxed = true), testAci))

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.CodeEntered("123456"), stateEmitter)

    coVerify {
      mockRepository.registerAccountWithSession(
        e164 = "+15551234567",
        sessionId = sessionMetadata.id,
        skipDeviceTransfer = true,
        preExistingRegistrationData = null
      )
    }
  }

  @Test
  fun `CodeEntered with incorrect code returns IncorrectVerificationCode event`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.NonSuccess(
        SubmitVerificationCodeError.InvalidSessionIdOrVerificationCode("Wrong code")
      )

    viewModel.applyEvent(
      initialState,
      VerificationCodeScreenEvents.CodeEntered("123456"),
      stateEmitter
    )

    assertThat(emittedStates.last().snackbars.incorrectVerificationCode).isTrue()
  }

  @Test
  fun `CodeEntered with session not found navigates back to phone number entry`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.NonSuccess(
        SubmitVerificationCodeError.SessionNotFound("Session expired")
      )

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.CodeEntered("123456"), stateEmitter)

    assertThat(emittedEvents).hasSize(1)
    assertThat(emittedEvents.first()).isEqualTo(RegistrationFlowEvent.NavigateBack)
  }

  @Test
  fun `CodeEntered with already verified session continues to register`() = runTest {
    val verifiedSession = createSessionMetadata(verified = true)
    val initialState = VerificationCodeState(
      sessionMetadata = createSessionMetadata(verified = false),
      e164 = "+15551234567"
    )

    val registerResponse = createRegisterAccountResponse(storageCapable = false)
    val keyMaterial = mockk<KeyMaterial>(relaxed = true)

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.NonSuccess(
        SubmitVerificationCodeError.SessionAlreadyVerifiedOrNoCodeRequested(verifiedSession)
      )
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(registerResponse, keyMaterial, testAci))

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.CodeEntered("123456"), stateEmitter)

    assertThat(emittedEvents).hasSize(3)
    assertThat(emittedEvents[0]).isInstanceOf<RegistrationFlowEvent.VerificationCodeAccepted>()
    assertThat(emittedEvents[1]).isInstanceOf<RegistrationFlowEvent.Registered>()
    assertThat(emittedEvents[2])
      .isInstanceOf<RegistrationFlowEvent.NavigateToScreen>()
      .prop(RegistrationFlowEvent.NavigateToScreen::route)
      .isInstanceOf<RegistrationRoute.PinCreate>()
  }

  @Test
  fun `CodeEntered with no code requested and not verified navigates back`() = runTest {
    val unverifiedSession = createSessionMetadata(verified = false)
    val initialState = VerificationCodeState(
      sessionMetadata = createSessionMetadata(),
      e164 = "+15551234567"
    )

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.NonSuccess(
        SubmitVerificationCodeError.SessionAlreadyVerifiedOrNoCodeRequested(unverifiedSession)
      )

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.CodeEntered("123456"), stateEmitter)

    assertThat(emittedEvents).hasSize(1)
    assertThat(emittedEvents.first()).isEqualTo(RegistrationFlowEvent.NavigateBack)
  }

  @Test
  fun `CodeEntered with rate limit from submitVerificationCode returns RateLimited event`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.NonSuccess(
        SubmitVerificationCodeError.RateLimited(60.seconds, sessionMetadata)
      )

    viewModel.applyEvent(
      initialState,
      VerificationCodeScreenEvents.CodeEntered("123456"),
      stateEmitter
    )

    assertThat(emittedStates.last().snackbars.rateLimitedRetryAfter).isEqualTo(60.seconds)
  }

  @Test
  fun `CodeEntered with network error from submitVerificationCode returns NetworkError event`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.RetryableNetworkError(java.io.IOException("Network error"))

    viewModel.applyEvent(
      initialState,
      VerificationCodeScreenEvents.CodeEntered("123456"),
      stateEmitter
    )

    assertThat(emittedStates.last().snackbars.networkError).isTrue()
  }

  @Test
  fun `CodeEntered with application error from submitVerificationCode returns UnknownError event`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.ApplicationError(RuntimeException("Unexpected"))

    viewModel.applyEvent(
      initialState,
      VerificationCodeScreenEvents.CodeEntered("123456"),
      stateEmitter
    )

    assertThat(emittedStates.last().snackbars.unknownError).isTrue()
  }

  // ==================== applyEvent: CodeEntered - Registration Errors ====================

  @Ignore
  @Test
  fun `CodeEntered with DeviceTransferPossible emits ResetState`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.Success(sessionMetadata)
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.NonSuccess(
        RegisterAccountError.DeviceTransferPossible
      )

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.CodeEntered("123456"), stateEmitter)

    assertThat(emittedEvents).hasSize(1)
    assertThat(emittedEvents.first()).isEqualTo(RegistrationFlowEvent.ResetState)
  }

  @Ignore
  @Test
  fun `CodeEntered with rate limit from registerAccount returns RateLimited event`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.Success(sessionMetadata)
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.NonSuccess(
        RegisterAccountError.RateLimited(30.seconds)
      )

    viewModel.applyEvent(
      initialState,
      VerificationCodeScreenEvents.CodeEntered("123456"),
      stateEmitter
    )

    assertThat(emittedStates.last().snackbars.rateLimitedRetryAfter).isEqualTo(30.seconds)
  }

  @Ignore
  @Test
  fun `CodeEntered with InvalidRequest from registerAccount returns RegistrationError event`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.Success(sessionMetadata)
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.NonSuccess(
        RegisterAccountError.InvalidRequest("Bad request")
      )

    viewModel.applyEvent(
      initialState,
      VerificationCodeScreenEvents.CodeEntered("123456"),
      stateEmitter
    )

    assertThat(emittedStates.last().snackbars.registrationError).isTrue()
  }

  @Ignore
  @Test
  fun `CodeEntered with RegistrationRecoveryPasswordIncorrect returns RegistrationError event`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.Success(sessionMetadata)
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.NonSuccess(
        RegisterAccountError.RegistrationRecoveryPasswordIncorrect("Wrong password")
      )

    viewModel.applyEvent(
      initialState,
      VerificationCodeScreenEvents.CodeEntered("123456"),
      stateEmitter
    )

    assertThat(emittedStates.last().snackbars.registrationError).isTrue()
  }

  @Ignore
  @Test
  fun `CodeEntered with network error from registerAccount returns NetworkError event`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.Success(sessionMetadata)
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.RetryableNetworkError(java.io.IOException("Network error"))

    viewModel.applyEvent(
      initialState,
      VerificationCodeScreenEvents.CodeEntered("123456"),
      stateEmitter
    )

    assertThat(emittedStates.last().snackbars.networkError).isTrue()
  }

  @Ignore
  @Test
  fun `CodeEntered with application error from registerAccount returns UnknownError event`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(
      sessionMetadata = sessionMetadata,
      e164 = "+15551234567"
    )

    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.Success(sessionMetadata)
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.ApplicationError(RuntimeException("Unexpected"))

    viewModel.applyEvent(
      initialState,
      VerificationCodeScreenEvents.CodeEntered("123456"),
      stateEmitter
    )

    assertThat(emittedStates.last().snackbars.unknownError).isTrue()
  }

  // ==================== applyEvent: ResendSms Tests ====================

  @Test
  fun `ResendSms with null sessionMetadata emits ResetState`() = runTest {
    val initialState = VerificationCodeState(sessionMetadata = null)

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.ResendSms, stateEmitter)

    assertThat(emittedEvents).hasSize(1)
    assertThat(emittedEvents.first()).isEqualTo(RegistrationFlowEvent.ResetState)
    assertThat(emittedStates.last()).isEqualTo(initialState)
  }

  @Test
  fun `ResendSms with success updates sessionMetadata`() = runTest {
    val sessionMetadata = createSessionMetadata(id = "original-session")
    val updatedSession = createSessionMetadata(id = "updated-session")
    val initialState = VerificationCodeState(sessionMetadata = sessionMetadata)

    coEvery { mockRepository.requestVerificationCode(any(), any(), eq(VerificationCodeTransport.SMS)) } returns
      RequestResult.Success(updatedSession)

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.ResendSms, stateEmitter)

    assertThat(emittedStates.last().sessionMetadata).isEqualTo(updatedSession)
  }

  @Test
  fun `ResendSms success with a null nextCall marks calls unavailable instead of a bogus countdown`() = runTest {
    val updatedSession = createSessionMetadata(nextSms = 0L, nextCall = null)
    val initialState = VerificationCodeState(sessionMetadata = createSessionMetadata(), e164 = "+15551234567")

    coEvery { mockRepository.requestVerificationCode(any(), any(), eq(VerificationCodeTransport.SMS)) } returns
      RequestResult.Success(updatedSession)

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.ResendSms, stateEmitter)

    assertThat(emittedStates.last().rateLimits).isEqualTo(
      SmsAndCallRateLimits(smsResendTimeRemaining = 0.seconds, callRequestTimeRemaining = null)
    )
  }

  @Test
  fun `ResendSms success with a null nextSms marks SMS resend unavailable instead of a bogus countdown`() = runTest {
    val updatedSession = createSessionMetadata(nextSms = null, nextCall = 30L)
    val initialState = VerificationCodeState(sessionMetadata = createSessionMetadata(), e164 = "+15551234567")

    coEvery { mockRepository.requestVerificationCode(any(), any(), eq(VerificationCodeTransport.SMS)) } returns
      RequestResult.Success(updatedSession)

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.ResendSms, stateEmitter)

    assertThat(emittedStates.last().rateLimits).isEqualTo(
      SmsAndCallRateLimits(smsResendTimeRemaining = null, callRequestTimeRemaining = 30.seconds)
    )
  }

  @Test
  fun `ResendSms with success emits VerificationCodeRequested with the next allowed timestamp`() = runTest {
    val fixedNow = 1_000_000L
    val clockedViewModel = VerificationCodeViewModel(mockRepository, parentState, parentEventEmitter, clock = { fixedNow })
    testDispatcher.scheduler.advanceUntilIdle()
    emittedEvents.clear()

    val updatedSession = createSessionMetadata(nextSms = 45L)
    val initialState = VerificationCodeState(sessionMetadata = createSessionMetadata(), e164 = "+15551234567")

    coEvery { mockRepository.requestVerificationCode(any(), any(), eq(VerificationCodeTransport.SMS)) } returns
      RequestResult.Success(updatedSession)

    clockedViewModel.applyEvent(initialState, VerificationCodeScreenEvents.ResendSms, stateEmitter)

    assertThat(emittedEvents.filterIsInstance<RegistrationFlowEvent.VerificationCodeRequested>())
      .isEqualTo(listOf(RegistrationFlowEvent.VerificationCodeRequested("+15551234567", nextSmsAllowedTimestamp = fixedNow + 45_000, nextCallAllowedTimestamp = null)))
  }

  @Test
  fun `CallMe with success emits VerificationCodeRequested using nextCall`() = runTest {
    val fixedNow = 1_000_000L
    val clockedViewModel = VerificationCodeViewModel(mockRepository, parentState, parentEventEmitter, clock = { fixedNow })
    testDispatcher.scheduler.advanceUntilIdle()
    emittedEvents.clear()

    val updatedSession = createSessionMetadata(nextCall = 90L)
    val initialState = VerificationCodeState(sessionMetadata = createSessionMetadata(), e164 = "+15551234567")

    coEvery { mockRepository.requestVerificationCode(any(), any(), eq(VerificationCodeTransport.VOICE)) } returns
      RequestResult.Success(updatedSession)

    clockedViewModel.applyEvent(initialState, VerificationCodeScreenEvents.CallMe, stateEmitter)

    assertThat(emittedEvents.filterIsInstance<RegistrationFlowEvent.VerificationCodeRequested>())
      .isEqualTo(listOf(RegistrationFlowEvent.VerificationCodeRequested("+15551234567", nextSmsAllowedTimestamp = null, nextCallAllowedTimestamp = fixedNow + 90_000)))
  }

  // ==================== applyEvent: Rate Limit Seeding Tests ====================

  @Test
  fun `ParentStateChanged seeds resend countdowns from the recorded request windows`() = runTest {
    val fixedNow = 1_000_000L
    val clockedViewModel = VerificationCodeViewModel(mockRepository, parentState, parentEventEmitter, clock = { fixedNow })
    testDispatcher.scheduler.advanceUntilIdle()

    val parentFlowState = RegistrationFlowState(
      sessionMetadata = createSessionMetadata(nextSms = 60L, nextCall = 60L),
      sessionE164 = "+15551234567",
      lastSmsVerificationCodeRequest = VerificationCodeRequest("+15551234567", fixedNow + 30_000),
      lastCallVerificationCodeRequest = VerificationCodeRequest("+15551234567", fixedNow + 10_000)
    )

    clockedViewModel.applyEvent(VerificationCodeState(), VerificationCodeScreenEvents.ParentStateChanged(parentFlowState), stateEmitter)

    assertThat(emittedStates.last().rateLimits).isEqualTo(
      SmsAndCallRateLimits(smsResendTimeRemaining = 30.seconds, callRequestTimeRemaining = 10.seconds)
    )
  }

  @Test
  fun `ParentStateChanged falls back to session metadata when no request windows are recorded`() = runTest {
    val fixedNow = 1_000_000L
    val clockedViewModel = VerificationCodeViewModel(mockRepository, parentState, parentEventEmitter, clock = { fixedNow })
    testDispatcher.scheduler.advanceUntilIdle()

    val parentFlowState = RegistrationFlowState(
      sessionMetadata = createSessionMetadata(nextSms = 60L, nextCall = 15L),
      sessionE164 = "+15551234567"
    )

    clockedViewModel.applyEvent(VerificationCodeState(), VerificationCodeScreenEvents.ParentStateChanged(parentFlowState), stateEmitter)

    assertThat(emittedStates.last().rateLimits).isEqualTo(
      SmsAndCallRateLimits(smsResendTimeRemaining = 60.seconds, callRequestTimeRemaining = 15.seconds)
    )
  }

  @Test
  fun `ParentStateChanged ignores request windows recorded for a different number`() = runTest {
    val fixedNow = 1_000_000L
    val clockedViewModel = VerificationCodeViewModel(mockRepository, parentState, parentEventEmitter, clock = { fixedNow })
    testDispatcher.scheduler.advanceUntilIdle()

    val parentFlowState = RegistrationFlowState(
      sessionMetadata = createSessionMetadata(nextSms = 5L),
      sessionE164 = "+15551234567",
      lastSmsVerificationCodeRequest = VerificationCodeRequest("+15559999999", fixedNow + 30_000)
    )

    clockedViewModel.applyEvent(VerificationCodeState(), VerificationCodeScreenEvents.ParentStateChanged(parentFlowState), stateEmitter)

    assertThat(emittedStates.last().rateLimits).isEqualTo(
      SmsAndCallRateLimits(smsResendTimeRemaining = 5.seconds, callRequestTimeRemaining = null)
    )
  }

  @Test
  fun `ParentStateChanged treats an expired request window as ready to resend`() = runTest {
    val fixedNow = 1_000_000L
    val clockedViewModel = VerificationCodeViewModel(mockRepository, parentState, parentEventEmitter, clock = { fixedNow })
    testDispatcher.scheduler.advanceUntilIdle()

    val parentFlowState = RegistrationFlowState(
      sessionMetadata = createSessionMetadata(),
      sessionE164 = "+15551234567",
      lastSmsVerificationCodeRequest = VerificationCodeRequest("+15551234567", fixedNow - 1_000)
    )

    clockedViewModel.applyEvent(VerificationCodeState(), VerificationCodeScreenEvents.ParentStateChanged(parentFlowState), stateEmitter)

    assertThat(emittedStates.last().rateLimits).isEqualTo(
      SmsAndCallRateLimits(smsResendTimeRemaining = 0.seconds, callRequestTimeRemaining = null)
    )
  }

  @Test
  fun `ResendSms passes registerSmsListener result as smsAutoRetrieveCodeSupported`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(sessionMetadata = sessionMetadata)

    coEvery { mockRepository.registerSmsListener() } returns true
    coEvery { mockRepository.requestVerificationCode(any(), any(), any()) } returns
      RequestResult.Success(sessionMetadata)

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.ResendSms, stateEmitter)

    coVerify {
      mockRepository.requestVerificationCode(
        sessionId = sessionMetadata.id,
        smsAutoRetrieveCodeSupported = true,
        transport = VerificationCodeTransport.SMS
      )
    }
  }

  @Test
  fun `ResendSms with rate limit returns RateLimited event`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(sessionMetadata = sessionMetadata)

    coEvery { mockRepository.requestVerificationCode(any(), any(), eq(VerificationCodeTransport.SMS)) } returns
      RequestResult.NonSuccess(
        RequestVerificationCodeError.RateLimited(45.seconds, sessionMetadata)
      )

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.ResendSms, stateEmitter)

    assertThat(emittedStates.last().dialogs.rateLimitedRetryAfter).isEqualTo(45.seconds)
  }

  @Test
  fun `ResendSms with InvalidRequest returns UnknownError event`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(sessionMetadata = sessionMetadata)

    coEvery { mockRepository.requestVerificationCode(any(), any(), eq(VerificationCodeTransport.SMS)) } returns
      RequestResult.NonSuccess(
        RequestVerificationCodeError.InvalidRequest("Bad request")
      )

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.ResendSms, stateEmitter)

    assertThat(emittedStates.last().dialogs.unknownError).isTrue()
  }

  @Test
  fun `ResendSms with CouldNotFulfillWithRequestedTransport returns appropriate event`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(sessionMetadata = sessionMetadata)

    coEvery { mockRepository.requestVerificationCode(any(), any(), eq(VerificationCodeTransport.SMS)) } returns
      RequestResult.NonSuccess(
        RequestVerificationCodeError.CouldNotFulfillWithRequestedTransport(sessionMetadata)
      )

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.ResendSms, stateEmitter)

    assertThat(emittedStates.last().dialogs.couldNotRequestCodeWithSelectedTransport).isTrue()
  }

  @Test
  fun `ResendSms with InvalidSessionId navigates back to phone number entry`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(sessionMetadata = sessionMetadata)

    coEvery { mockRepository.requestVerificationCode(any(), any(), eq(VerificationCodeTransport.SMS)) } returns
      RequestResult.NonSuccess(
        RequestVerificationCodeError.InvalidSessionId("Invalid session")
      )

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.ResendSms, stateEmitter)

    assertThat(emittedEvents).hasSize(1)
    assertThat(emittedEvents.first()).isEqualTo(RegistrationFlowEvent.NavigateBack)
  }

  @Test
  fun `ResendSms with SessionNotFound navigates back to phone number entry`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(sessionMetadata = sessionMetadata)

    coEvery { mockRepository.requestVerificationCode(any(), any(), eq(VerificationCodeTransport.SMS)) } returns
      RequestResult.NonSuccess(
        RequestVerificationCodeError.SessionNotFound("Session not found")
      )

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.ResendSms, stateEmitter)

    assertThat(emittedEvents).hasSize(1)
    assertThat(emittedEvents.first()).isEqualTo(RegistrationFlowEvent.NavigateBack)
  }

  @Test
  fun `ResendSms with MissingRequestInformationOrAlreadyVerified returns UnableToSendSms event`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(sessionMetadata = sessionMetadata)

    coEvery { mockRepository.requestVerificationCode(any(), any(), eq(VerificationCodeTransport.SMS)) } returns
      RequestResult.NonSuccess(
        RequestVerificationCodeError.MissingRequestInformationOrAlreadyVerified(sessionMetadata)
      )

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.ResendSms, stateEmitter)

    assertThat(emittedStates.last().dialogs.unableToSendSms).isTrue()
  }

  @Test
  fun `ResendSms with ThirdPartyServiceError shows provider rejected dialog for SMS`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(sessionMetadata = sessionMetadata)

    coEvery { mockRepository.requestVerificationCode(any(), any(), eq(VerificationCodeTransport.SMS)) } returns
      RequestResult.NonSuccess(
        RequestVerificationCodeError.ThirdPartyServiceError(
          ThirdPartyServiceErrorResponse("Provider error", false)
        )
      )

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.ResendSms, stateEmitter)

    assertThat(emittedStates.last().dialogs.providerRejectedTransport).isEqualTo(VerificationCodeTransport.SMS)
  }

  @Test
  fun `ResendSms with network error returns NetworkError event`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(sessionMetadata = sessionMetadata)

    coEvery { mockRepository.requestVerificationCode(any(), any(), eq(VerificationCodeTransport.SMS)) } returns
      RequestResult.RetryableNetworkError(java.io.IOException("Network error"))

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.ResendSms, stateEmitter)

    assertThat(emittedStates.last().dialogs.networkError).isTrue()
  }

  @Test
  fun `ResendSms with application error returns UnknownError event`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(sessionMetadata = sessionMetadata)

    coEvery { mockRepository.requestVerificationCode(any(), any(), eq(VerificationCodeTransport.SMS)) } returns
      RequestResult.ApplicationError(RuntimeException("Unexpected"))

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.ResendSms, stateEmitter)

    assertThat(emittedStates.last().dialogs.unknownError).isTrue()
  }

  // ==================== applyEvent: CallMe Tests ====================

  @Test
  fun `CallMe with null sessionMetadata emits ResetState`() = runTest {
    val initialState = VerificationCodeState(sessionMetadata = null)

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.CallMe, stateEmitter)

    assertThat(emittedEvents).hasSize(1)
    assertThat(emittedEvents.first()).isEqualTo(RegistrationFlowEvent.ResetState)
    assertThat(emittedStates.last()).isEqualTo(initialState)
  }

  @Test
  fun `CallMe with success updates sessionMetadata`() = runTest {
    val sessionMetadata = createSessionMetadata(id = "original-session")
    val updatedSession = createSessionMetadata(id = "updated-session")
    val initialState = VerificationCodeState(sessionMetadata = sessionMetadata)

    coEvery { mockRepository.requestVerificationCode(any(), any(), eq(VerificationCodeTransport.VOICE)) } returns
      RequestResult.Success(updatedSession)

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.CallMe, stateEmitter)

    assertThat(emittedStates.last().sessionMetadata).isEqualTo(updatedSession)
  }

  @Test
  fun `CallMe with rate limit returns RateLimited event`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(sessionMetadata = sessionMetadata)

    coEvery { mockRepository.requestVerificationCode(any(), any(), eq(VerificationCodeTransport.VOICE)) } returns
      RequestResult.NonSuccess(
        RequestVerificationCodeError.RateLimited(90.seconds, sessionMetadata)
      )

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.CallMe, stateEmitter)

    assertThat(emittedStates.last().dialogs.rateLimitedRetryAfter).isEqualTo(90.seconds)
  }

  @Test
  fun `CallMe with CouldNotFulfillWithRequestedTransport returns appropriate event`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(sessionMetadata = sessionMetadata)

    coEvery { mockRepository.requestVerificationCode(any(), any(), eq(VerificationCodeTransport.VOICE)) } returns
      RequestResult.NonSuccess(
        RequestVerificationCodeError.CouldNotFulfillWithRequestedTransport(sessionMetadata)
      )

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.CallMe, stateEmitter)

    assertThat(emittedStates.last().dialogs.couldNotRequestCodeWithSelectedTransport).isTrue()
  }

  @Test
  fun `CallMe with ThirdPartyServiceError shows provider rejected dialog for VOICE`() = runTest {
    val sessionMetadata = createSessionMetadata()
    val initialState = VerificationCodeState(sessionMetadata = sessionMetadata)

    coEvery { mockRepository.requestVerificationCode(any(), any(), eq(VerificationCodeTransport.VOICE)) } returns
      RequestResult.NonSuccess(
        RequestVerificationCodeError.ThirdPartyServiceError(
          ThirdPartyServiceErrorResponse("Voice provider error", true)
        )
      )

    viewModel.applyEvent(initialState, VerificationCodeScreenEvents.CallMe, stateEmitter)

    assertThat(emittedStates.last().dialogs.providerRejectedTransport).isEqualTo(VerificationCodeTransport.VOICE)
  }

  // ==================== applyEvent: Foregrounded Tests ====================

  @Test
  fun `Foregrounded emits ResetState when in-progress data is older than the timeout`() = runTest {
    val now = 100.minutes.inWholeMilliseconds
    coEvery { mockRepository.getInProgressRegistrationDataLastUpdated() } returns now - 16.minutes.inWholeMilliseconds

    val vm = VerificationCodeViewModel(mockRepository, parentState, parentEventEmitter, clock = { now })
    vm.applyEvent(VerificationCodeState(), VerificationCodeScreenEvents.Foregrounded, stateEmitter)

    assertThat(emittedEvents).hasSize(1)
    assertThat(emittedEvents.first()).isEqualTo(RegistrationFlowEvent.ResetState)
  }

  @Test
  fun `Foregrounded does not emit ResetState when in-progress data is within the timeout`() = runTest {
    val now = 100.minutes.inWholeMilliseconds
    coEvery { mockRepository.getInProgressRegistrationDataLastUpdated() } returns now - 14.minutes.inWholeMilliseconds

    val vm = VerificationCodeViewModel(mockRepository, parentState, parentEventEmitter, clock = { now })
    vm.applyEvent(VerificationCodeState(), VerificationCodeScreenEvents.Foregrounded, stateEmitter)

    assertThat(emittedEvents).hasSize(0)
  }

  @Test
  fun `Foregrounded does not emit ResetState when there is no in-progress data`() = runTest {
    coEvery { mockRepository.getInProgressRegistrationDataLastUpdated() } returns null

    viewModel.applyEvent(VerificationCodeState(), VerificationCodeScreenEvents.Foregrounded, stateEmitter)

    assertThat(emittedEvents).hasSize(0)
  }

  // ==================== Helper Functions ====================

  private fun createSessionMetadata(
    id: String = "test-session-id",
    requestedInformation: List<String> = emptyList(),
    verified: Boolean = false,
    nextSms: Long? = null,
    nextCall: Long? = null
  ) = SessionMetadata(
    id = id,
    nextSms = nextSms,
    nextCall = nextCall,
    nextVerificationAttempt = null,
    allowedToRequestCode = true,
    requestedInformation = requestedInformation,
    verified = verified
  )

  private fun createRegisterAccountResponse(
    aci: String = "test-aci",
    pni: String = "test-pni",
    e164: String = "+15551234567",
    storageCapable: Boolean = false,
    reregistration: Boolean = false
  ) = RegisterAccountResponse(
    aci = aci,
    pni = pni,
    e164 = e164,
    usernameHash = null,
    usernameLinkHandle = null,
    storageCapable = storageCapable,
    entitlements = null,
    reregistration = reregistration
  )

  private fun createPreExistingRegistrationData(e164: String) = PreExistingRegistrationData(
    e164 = e164,
    aci = testAci,
    pni = PNI.from(UUID.randomUUID()),
    servicePassword = "service-password",
    aep = AccountEntropyPool.generate(),
    registrationLockEnabled = false,
    unrestrictedUnidentifiedAccess = false,
    aciIdentityKeyPair = IdentityKeyPair.generate(),
    pniIdentityKeyPair = IdentityKeyPair.generate()
  )

  private fun givenIncorrectCodeSubmission(): SessionMetadata {
    val sessionMetadata = createSessionMetadata()
    parentState.value = RegistrationFlowState(
      sessionMetadata = sessionMetadata,
      sessionE164 = "+15551234567"
    )
    coEvery { mockRepository.submitVerificationCode(any(), any()) } returns
      RequestResult.NonSuccess(SubmitVerificationCodeError.InvalidSessionIdOrVerificationCode("Wrong code"))
    return sessionMetadata
  }
}
