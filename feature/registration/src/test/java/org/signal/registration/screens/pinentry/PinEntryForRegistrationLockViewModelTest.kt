/*
 * Copyright 2025 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.registration.screens.pinentry

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import assertk.assertions.prop
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.signal.core.models.AccountEntropyPool
import org.signal.core.models.MasterKey
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.PNI
import org.signal.libsignal.net.RequestResult
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.network.api.RegistrationApiV2.RegisterAccountError
import org.signal.network.api.RegistrationApiV2.RegisterAccountResponse
import org.signal.network.api.RegistrationApiV2.RegistrationLockResponse
import org.signal.network.api.RegistrationApiV2.SessionMetadata
import org.signal.network.api.RegistrationApiV2.SvrCredentials
import org.signal.registration.KeyMaterial
import org.signal.registration.NetworkController
import org.signal.registration.PendingRestoreOption
import org.signal.registration.PreExistingRegistrationData
import org.signal.registration.RegisteredAccountData
import org.signal.registration.RegistrationFlowEvent
import org.signal.registration.RegistrationFlowState
import org.signal.registration.RegistrationRepository
import org.signal.registration.RegistrationRoute
import java.util.UUID
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

class PinEntryForRegistrationLockViewModelTest {

  private val testAci = ACI.from(UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"))

  private lateinit var viewModel: PinEntryForRegistrationLockViewModel
  private lateinit var mockRepository: RegistrationRepository
  private lateinit var parentState: MutableStateFlow<RegistrationFlowState>
  private lateinit var emittedParentEvents: MutableList<RegistrationFlowEvent>
  private lateinit var parentEventEmitter: (RegistrationFlowEvent) -> Unit
  private lateinit var emittedStates: MutableList<PinEntryState>
  private lateinit var stateEmitter: (PinEntryState) -> Unit

  private val testTimeRemaining = 60000L

  @Before
  fun setup() {
    mockRepository = mockk(relaxed = true)
    parentState = MutableStateFlow(
      RegistrationFlowState(
        sessionMetadata = createSessionMetadata(),
        sessionE164 = "+15551234567"
      )
    )
    emittedParentEvents = mutableListOf()
    parentEventEmitter = { event -> emittedParentEvents.add(event) }
    emittedStates = mutableListOf()
    stateEmitter = { state -> emittedStates.add(state) }
    viewModel = PinEntryForRegistrationLockViewModel(
      repository = mockRepository,
      parentState = parentState,
      parentEventEmitter = parentEventEmitter,
      timeRemaining = testTimeRemaining,
      svrCredentials = SvrCredentials(
        username = "test-username",
        password = "test-password"
      )
    )
  }

  // ==================== PinEntered Tests ====================

  @Test
  fun `PinEntered with correct PIN restores master key and registers successfully`() = runTest {
    val masterKey = mockk<MasterKey>(relaxed = true)
    val keyMaterial = mockk<KeyMaterial>(relaxed = true)
    val registerResponse = createRegisterAccountResponse()
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(registerResponse, keyMaterial, testAci))

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents).hasSize(3)
    assertThat(emittedParentEvents[0]).isInstanceOf<RegistrationFlowEvent.MasterKeyRestoredFromSvr>()
    assertThat(emittedParentEvents[1]).isInstanceOf<RegistrationFlowEvent.Registered>()
    assertThat(emittedParentEvents[2]).isEqualTo(RegistrationFlowEvent.RegistrationComplete)
    coVerify { mockRepository.restoreAccountRecord(any()) }
    assertThat(emittedStates.last().loading).isEqualTo(true)
  }

  @Test
  fun `PinEntered with correct PIN on re-registration navigates to post-register restore selection`() = runTest {
    val masterKey = mockk<MasterKey>(relaxed = true)
    val keyMaterial = mockk<KeyMaterial>(relaxed = true)
    val registerResponse = createRegisterAccountResponse(reregistration = true)
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(registerResponse, keyMaterial, testAci))

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents).hasSize(3)
    assertThat(emittedParentEvents[0]).isInstanceOf<RegistrationFlowEvent.MasterKeyRestoredFromSvr>()
    assertThat(emittedParentEvents[1]).isInstanceOf<RegistrationFlowEvent.Registered>()
    assertThat(emittedParentEvents[2])
      .isInstanceOf<RegistrationFlowEvent.NavigateToScreen>()
      .prop(RegistrationFlowEvent.NavigateToScreen::route)
      .isEqualTo(RegistrationRoute.ArchiveRestoreSelection.forPostRegisterWithPinKnown())
    coVerify(exactly = 0) { mockRepository.restoreAccountRecord(any()) }
    assertThat(emittedStates.last().loading).isEqualTo(true)
  }

  @Test
  fun `PinEntered on re-registration with preExistingRegistrationData completes without restore selection`() = runTest {
    val masterKey = mockk<MasterKey>(relaxed = true)
    val keyMaterial = mockk<KeyMaterial>(relaxed = true)
    val registerResponse = createRegisterAccountResponse(reregistration = true)
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    parentState.value = parentState.value.copy(preExistingRegistrationData = mockk<PreExistingRegistrationData>(relaxed = true))

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(registerResponse, keyMaterial, testAci))

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents[2]).isEqualTo(RegistrationFlowEvent.RegistrationComplete)
  }

  @Test
  fun `PinEntered on re-registration after a backup was already restored completes without restore selection`() = runTest {
    val masterKey = mockk<MasterKey>(relaxed = true)
    val keyMaterial = mockk<KeyMaterial>(relaxed = true)
    val registerResponse = createRegisterAccountResponse(reregistration = true)
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    parentState.value = parentState.value.copy(hasRestoredBackup = true)

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(registerResponse, keyMaterial, testAci))

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents[2]).isEqualTo(RegistrationFlowEvent.RegistrationComplete)
  }

  @Test
  fun `PinEntered resumes a pending local backup restore after clearing the registration lock`() = runTest {
    val masterKey = mockk<MasterKey>(relaxed = true)
    val keyMaterial = mockk<KeyMaterial>(relaxed = true)
    val restoreAep = AccountEntropyPool.generate()
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    parentState.value = parentState.value.copy(
      pendingRestoreOption = PendingRestoreOption.LocalBackup,
      unverifiedRestoredAep = restoreAep
    )

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(createRegisterAccountResponse(), keyMaterial, testAci))

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents.last())
      .isInstanceOf<RegistrationFlowEvent.NavigateToScreen>()
      .prop(RegistrationFlowEvent.NavigateToScreen::route)
      .isInstanceOf<RegistrationRoute.LocalBackupRestore>()
      .prop(RegistrationRoute.LocalBackupRestore::aep)
      .isEqualTo(restoreAep)
  }

  @Test
  fun `PinEntered resumes a pending remote backup restore after clearing the registration lock`() = runTest {
    val masterKey = mockk<MasterKey>(relaxed = true)
    val keyMaterial = mockk<KeyMaterial>(relaxed = true)
    val restoreAep = AccountEntropyPool.generate()
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    parentState.value = parentState.value.copy(
      pendingRestoreOption = PendingRestoreOption.RemoteBackup,
      unverifiedRestoredAep = restoreAep
    )

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(createRegisterAccountResponse(), keyMaterial, testAci))

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents.last())
      .isInstanceOf<RegistrationFlowEvent.NavigateToScreen>()
      .prop(RegistrationFlowEvent.NavigateToScreen::route)
      .isInstanceOf<RegistrationRoute.RemoteRestore>()
      .prop(RegistrationRoute.RemoteRestore::aep)
      .isEqualTo(restoreAep)
  }

  @Test
  fun `PinEntered with wrong PIN returns state with tries remaining`() = runTest {
    val triesRemaining = 3
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.NonSuccess(
        NetworkController.RestoreMasterKeyError.WrongPin(triesRemaining)
      )

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("wrong-pin"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents).hasSize(0)
    assertThat(emittedStates.last().triesRemaining).isEqualTo(triesRemaining)
    assertThat(emittedStates.last().loading).isEqualTo(false)
  }

  @Test
  fun `PinEntered with wrong PIN and no tries remaining navigates to AccountLocked`() = runTest {
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.NonSuccess(
        NetworkController.RestoreMasterKeyError.WrongPin(0)
      )

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("wrong-pin"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents).hasSize(1)
    assertThat(emittedParentEvents.first())
      .isInstanceOf<RegistrationFlowEvent.NavigateToScreen>()
      .prop(RegistrationFlowEvent.NavigateToScreen::route)
      .isInstanceOf<RegistrationRoute.AccountLocked>()
      .prop(RegistrationRoute.AccountLocked::timeRemainingMs)
      .isEqualTo(testTimeRemaining)
  }

  @Test
  fun `PinEntered with no SVR data navigates to AccountLocked`() = runTest {
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.NonSuccess(
        NetworkController.RestoreMasterKeyError.NoDataFound
      )

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents).hasSize(1)
    assertThat(emittedParentEvents.first())
      .isInstanceOf<RegistrationFlowEvent.NavigateToScreen>()
      .prop(RegistrationFlowEvent.NavigateToScreen::route)
      .isInstanceOf<RegistrationRoute.AccountLocked>()
      .prop(RegistrationRoute.AccountLocked::timeRemainingMs)
      .isEqualTo(testTimeRemaining)
    assertThat(emittedStates.last().loading).isEqualTo(true)
  }

  @Test
  fun `PinEntered with network error when restoring master key returns NetworkError event`() = runTest {
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.RetryableNetworkError(java.io.IOException("Network error"))

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents).hasSize(0)
    assertThat(emittedStates.last().dialogs.networkError).isTrue()
    assertThat(emittedStates.last().loading).isEqualTo(false)
  }

  @Test
  fun `PinEntered with application error when restoring master key returns UnknownError event`() = runTest {
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.ApplicationError(RuntimeException("Unexpected"))

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents).hasSize(0)
    assertThat(emittedStates.last().dialogs.unknownError).isTrue()
    assertThat(emittedStates.last().loading).isEqualTo(false)
  }

  @Test
  fun `PinEntered with missing e164 emits ResetState`() = runTest {
    val masterKey = mockk<MasterKey>(relaxed = true)
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    parentState.value = RegistrationFlowState(
      sessionMetadata = createSessionMetadata(),
      sessionE164 = null
    )

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents).hasSize(2)
    assertThat(emittedParentEvents[0]).isInstanceOf<RegistrationFlowEvent.MasterKeyRestoredFromSvr>()
    assertThat(emittedParentEvents[1]).isEqualTo(RegistrationFlowEvent.ResetState)
  }

  @Test
  fun `PinEntered with missing sessionId registers with the recovery password from the restored master key`() = runTest {
    val masterKey = MasterKey(ByteArray(32) { it.toByte() })
    val keyMaterial = mockk<KeyMaterial>(relaxed = true)
    val registerResponse = createRegisterAccountResponse()
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    parentState.value = RegistrationFlowState(
      sessionMetadata = null,
      sessionE164 = "+15551234567"
    )

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithRecoveryPassword(any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(registerResponse, keyMaterial, testAci))

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    coVerify {
      mockRepository.registerAccountWithRecoveryPassword(
        e164 = "+15551234567",
        recoveryPassword = masterKey.deriveRegistrationRecoveryPassword(),
        registrationLock = masterKey.deriveRegistrationLock(),
        skipDeviceTransfer = true
      )
    }
    assertThat(emittedParentEvents).hasSize(3)
    assertThat(emittedParentEvents[0]).isInstanceOf<RegistrationFlowEvent.MasterKeyRestoredFromSvr>()
    assertThat(emittedParentEvents[1]).isInstanceOf<RegistrationFlowEvent.Registered>()
    assertThat(emittedParentEvents[2]).isEqualTo(RegistrationFlowEvent.RegistrationComplete)
  }

  @Test
  fun `PinEntered re-registering the same number with a session passes the pre-existing key material to the repository`() = runTest {
    val masterKey = MasterKey(ByteArray(32) { it.toByte() })
    val preExisting = createPreExistingRegistrationData(e164 = "+15551234567")
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    parentState.value = parentState.value.copy(preExistingRegistrationData = preExisting)

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(createRegisterAccountResponse(reregistration = true), mockk<KeyMaterial>(relaxed = true), testAci))

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    coVerify {
      mockRepository.registerAccountWithSession(
        e164 = "+15551234567",
        sessionId = "test-session-id",
        registrationLock = masterKey.deriveRegistrationLock(),
        skipDeviceTransfer = true,
        preExistingRegistrationData = preExisting
      )
    }
  }

  @Test
  fun `PinEntered re-registering the same number without a session passes the pre-existing key material to the recovery password registration`() = runTest {
    val masterKey = MasterKey(ByteArray(32) { it.toByte() })
    val preExisting = createPreExistingRegistrationData(e164 = "+15551234567")
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    parentState.value = RegistrationFlowState(
      sessionMetadata = null,
      sessionE164 = "+15551234567",
      preExistingRegistrationData = preExisting
    )

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithRecoveryPassword(any(), any(), any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(createRegisterAccountResponse(reregistration = true), mockk<KeyMaterial>(relaxed = true), testAci))

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    coVerify {
      mockRepository.registerAccountWithRecoveryPassword(
        e164 = "+15551234567",
        recoveryPassword = masterKey.deriveRegistrationRecoveryPassword(),
        registrationLock = masterKey.deriveRegistrationLock(),
        skipDeviceTransfer = true,
        preExistingRegistrationData = preExisting
      )
    }
  }

  @Test
  fun `PinEntered registering a different number than the pre-existing one does not pass the pre-existing key material`() = runTest {
    val masterKey = MasterKey(ByteArray(32) { it.toByte() })
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    parentState.value = parentState.value.copy(preExistingRegistrationData = createPreExistingRegistrationData(e164 = "+15557654321"))

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(createRegisterAccountResponse(reregistration = true), mockk<KeyMaterial>(relaxed = true), testAci))

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    coVerify {
      mockRepository.registerAccountWithSession(
        e164 = "+15551234567",
        sessionId = "test-session-id",
        registrationLock = masterKey.deriveRegistrationLock(),
        skipDeviceTransfer = true,
        preExistingRegistrationData = null
      )
    }
  }

  // ==================== Registration Error Tests ====================

  @Test
  fun `PinEntered with session not found during registration emits ResetState`() = runTest {
    val masterKey = mockk<MasterKey>(relaxed = true)
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.NonSuccess(
        RegisterAccountError.SessionNotFoundOrNotVerified("Session not found")
      )

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents).hasSize(2)
    assertThat(emittedParentEvents[0]).isInstanceOf<RegistrationFlowEvent.MasterKeyRestoredFromSvr>()
    assertThat(emittedParentEvents[1]).isEqualTo(RegistrationFlowEvent.ResetState)
  }

  @Test
  fun `PinEntered with recovery password incorrect during registration marks it invalid and navigates back`() = runTest {
    val masterKey = mockk<MasterKey>(relaxed = true)
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.NonSuccess(
        RegisterAccountError.RegistrationRecoveryPasswordIncorrect("Wrong password")
      )

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents).hasSize(3)
    assertThat(emittedParentEvents[0]).isInstanceOf<RegistrationFlowEvent.MasterKeyRestoredFromSvr>()
    assertThat(emittedParentEvents[1]).isEqualTo(RegistrationFlowEvent.RecoveryPasswordInvalid)
    assertThat(emittedParentEvents[2]).isEqualTo(RegistrationFlowEvent.NavigateBack)
  }

  @Test
  fun `PinEntered with registration lock error during registration navigates to AccountLocked`() = runTest {
    val masterKey = mockk<MasterKey>(relaxed = true)
    val registrationLockData = mockk<RegistrationLockResponse>(relaxed = true)
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.NonSuccess(
        RegisterAccountError.RegistrationLock(registrationLockData)
      )

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents).hasSize(2)
    assertThat(emittedParentEvents[0]).isInstanceOf<RegistrationFlowEvent.MasterKeyRestoredFromSvr>()
    assertThat(emittedParentEvents[1])
      .isInstanceOf<RegistrationFlowEvent.NavigateToScreen>()
      .prop(RegistrationFlowEvent.NavigateToScreen::route)
      .isInstanceOf<RegistrationRoute.AccountLocked>()
      .prop(RegistrationRoute.AccountLocked::timeRemainingMs)
      .isEqualTo(7.days.inWholeMilliseconds)
  }

  @Test
  fun `PinEntered with rate limit during registration returns RateLimited event`() = runTest {
    val masterKey = mockk<MasterKey>(relaxed = true)
    val retryAfter = 30.seconds
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.NonSuccess(
        RegisterAccountError.RateLimited(retryAfter)
      )

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents).hasSize(1)
    assertThat(emittedParentEvents[0]).isInstanceOf<RegistrationFlowEvent.MasterKeyRestoredFromSvr>()
    assertThat(emittedStates.last().dialogs.rateLimitedRetryAfter).isEqualTo(retryAfter)
    assertThat(emittedStates.last().loading).isEqualTo(false)
  }

  @Test
  fun `PinEntered with InvalidRequest during registration returns UnknownError event`() = runTest {
    val masterKey = mockk<MasterKey>(relaxed = true)
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.NonSuccess(
        RegisterAccountError.InvalidRequest("Bad request")
      )

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents).hasSize(1)
    assertThat(emittedParentEvents[0]).isInstanceOf<RegistrationFlowEvent.MasterKeyRestoredFromSvr>()
    assertThat(emittedStates.last().dialogs.unknownError).isTrue()
    assertThat(emittedStates.last().loading).isEqualTo(false)
  }

  @Test
  fun `PinEntered with DeviceTransferPossible during registration returns UnknownError event`() = runTest {
    val masterKey = mockk<MasterKey>(relaxed = true)
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.NonSuccess(
        RegisterAccountError.DeviceTransferPossible
      )

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents).hasSize(1)
    assertThat(emittedParentEvents[0]).isInstanceOf<RegistrationFlowEvent.MasterKeyRestoredFromSvr>()
    assertThat(emittedStates.last().dialogs.unknownError).isTrue()
    assertThat(emittedStates.last().loading).isEqualTo(false)
  }

  @Test
  fun `PinEntered with network error during registration returns NetworkError event`() = runTest {
    val masterKey = mockk<MasterKey>(relaxed = true)
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.RetryableNetworkError(java.io.IOException("Network error"))

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents).hasSize(1)
    assertThat(emittedParentEvents[0]).isInstanceOf<RegistrationFlowEvent.MasterKeyRestoredFromSvr>()
    assertThat(emittedStates.last().dialogs.networkError).isTrue()
    assertThat(emittedStates.last().loading).isEqualTo(false)
  }

  @Test
  fun `PinEntered with application error during registration returns UnknownError event`() = runTest {
    val masterKey = mockk<MasterKey>(relaxed = true)
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.ApplicationError(RuntimeException("Unexpected"))

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    assertThat(emittedParentEvents).hasSize(1)
    assertThat(emittedParentEvents[0]).isInstanceOf<RegistrationFlowEvent.MasterKeyRestoredFromSvr>()
    assertThat(emittedStates.last().dialogs.unknownError).isTrue()
    assertThat(emittedStates.last().loading).isEqualTo(false)
  }

  // ==================== Skip Tests ====================

  @Test
  fun `Skip throws because skipping is not valid during registration lock`() = runTest {
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    assertFailure {
      viewModel.applyEvent(initialState, PinEntryScreenEvents.Skip, parentEventEmitter, stateEmitter)
    }.isInstanceOf<NotImplementedError>()
  }

  // ==================== ToggleKeyboard Tests ====================

  @Test
  fun `ToggleKeyboard toggles isAlphanumericKeyboard from false to true`() = runTest {
    val initialState = PinEntryState(isAlphanumericKeyboard = false)

    viewModel.applyEvent(initialState, PinEntryScreenEvents.ToggleKeyboard, parentEventEmitter, stateEmitter)

    assertThat(emittedStates.last().isAlphanumericKeyboard).isEqualTo(true)
  }

  @Test
  fun `ToggleKeyboard toggles isAlphanumericKeyboard from true to false`() = runTest {
    val initialState = PinEntryState(isAlphanumericKeyboard = true)

    viewModel.applyEvent(initialState, PinEntryScreenEvents.ToggleKeyboard, parentEventEmitter, stateEmitter)

    assertThat(emittedStates.last().isAlphanumericKeyboard).isEqualTo(false)
  }

  // ==================== Helper Functions ====================

  private fun createSessionMetadata(
    id: String = "test-session-id",
    requestedInformation: List<String> = emptyList(),
    verified: Boolean = true
  ) = SessionMetadata(
    id = id,
    nextSms = null,
    nextCall = null,
    nextVerificationAttempt = null,
    allowedToRequestCode = true,
    requestedInformation = requestedInformation,
    verified = verified
  )

  private fun createRegisterAccountResponse(
    aci: String = "test-aci",
    pni: String = "test-pni",
    e164: String = "+15551234567",
    storageCapable: Boolean = true,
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

  @Test
  fun `PinEntered restores with isRegistered false because registration has not happened yet`() = runTest {
    val masterKey = mockk<MasterKey>(relaxed = true)
    val keyMaterial = mockk<KeyMaterial>(relaxed = true)
    val registerResponse = createRegisterAccountResponse()
    val initialState = PinEntryState(mode = PinEntryState.Mode.RegistrationLock)

    coEvery { mockRepository.restoreMasterKeyFromSvr(any(), any(), any(), any()) } returns
      RequestResult.Success(NetworkController.MasterKeyResponse(masterKey))
    coEvery { mockRepository.registerAccountWithSession(any(), any(), any(), any(), any()) } returns
      RequestResult.Success(RegisteredAccountData(registerResponse, keyMaterial, testAci))

    viewModel.applyEvent(initialState, PinEntryScreenEvents.PinEntered("123456"), parentEventEmitter, stateEmitter)

    coVerify { mockRepository.restoreMasterKeyFromSvr(any(), any(), forRegistrationLock = true, isRegistered = false) }
  }
}
