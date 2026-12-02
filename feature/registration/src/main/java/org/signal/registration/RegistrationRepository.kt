/*
 * Copyright 2025 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.registration

import android.Manifest
import android.annotation.SuppressLint
import android.app.backup.BackupManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import com.google.android.gms.auth.api.phone.SmsRetriever
import com.google.android.gms.common.GoogleApiAvailability
import com.google.i18n.phonenumbers.PhoneNumberUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.signal.archive.LocalBackupRestoreProgress
import org.signal.billing.BillingFactory
import org.signal.core.models.AccountEntropyPool
import org.signal.core.models.MasterKey
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.PNI
import org.signal.core.util.Base64
import org.signal.core.util.Hex
import org.signal.core.util.Util
import org.signal.core.util.billing.BillingPurchaseState
import org.signal.core.util.billing.BillingResponseCode
import org.signal.core.util.billing.OneTimeProductId
import org.signal.core.util.billing.OneTimeProductResult
import org.signal.core.util.billing.OneTimePurchase
import org.signal.core.util.billing.OneTimePurchaseApi
import org.signal.core.util.billing.OneTimePurchasePreparation
import org.signal.core.util.billing.OneTimePurchaseResult
import org.signal.core.util.crypto.DeviceNameCipher
import org.signal.core.util.isDebuggableBuild
import org.signal.core.util.logging.Log
import org.signal.libsignal.net.RequestResult
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.usernames.Username
import org.signal.libsignal.zkgroup.InvalidInputException
import org.signal.libsignal.zkgroup.profiles.ProfileKey
import org.signal.libsignal.zkgroup.receipts.ReceiptCredential
import org.signal.libsignal.zkgroup.receipts.ReceiptCredentialPresentation
import org.signal.libsignal.zkgroup.receipts.ReceiptCredentialRequestContext
import org.signal.network.api.RegistrationApiV2.AccountAttributes
import org.signal.network.api.RegistrationApiV2.CheckSvrCredentialsError
import org.signal.network.api.RegistrationApiV2.CheckSvrCredentialsResponse
import org.signal.network.api.RegistrationApiV2.CreateLoginReceiptCredentialResult
import org.signal.network.api.RegistrationApiV2.CreateSessionError
import org.signal.network.api.RegistrationApiV2.DeviceAttributes
import org.signal.network.api.RegistrationApiV2.LoginConfiguration
import org.signal.network.api.RegistrationApiV2.LoginPurchasePaymentProvider
import org.signal.network.api.RegistrationApiV2.PreKeyCollection
import org.signal.network.api.RegistrationApiV2.RegisterAccountError
import org.signal.network.api.RegistrationApiV2.RegisterAccountResponse
import org.signal.network.api.RegistrationApiV2.RegisterAsLinkedDeviceError
import org.signal.network.api.RegistrationApiV2.RequestVerificationCodeError
import org.signal.network.api.RegistrationApiV2.RestoreMethod
import org.signal.network.api.RegistrationApiV2.SessionMetadata
import org.signal.network.api.RegistrationApiV2.SetRestoreMethodError
import org.signal.network.api.RegistrationApiV2.SubmitVerificationCodeError
import org.signal.network.api.RegistrationApiV2.SvrCredentials
import org.signal.network.api.RegistrationApiV2.UpdateSessionError
import org.signal.network.api.RegistrationApiV2.VerificationCodeTransport
import org.signal.network.service.UsernameService.ConfirmUsernameError
import org.signal.network.service.UsernameService.ReserveUsernameError
import org.signal.registration.NetworkController.MasterKeyResponse
import org.signal.registration.NetworkController.ProvisioningEvent
import org.signal.registration.NetworkController.RestoreMasterKeyError
import org.signal.registration.proto.AccountData
import org.signal.registration.proto.LinkedDeviceData
import org.signal.registration.proto.ProvisioningData
import org.signal.registration.proto.SignalLoginPurchase
import org.signal.registration.proto.SvrCredential
import org.signal.registration.screens.countrycode.CountryUtils
import org.signal.registration.screens.localbackuprestore.LocalBackupInfo
import org.signal.registration.screens.messagesync.LinkAndSyncProgress
import org.signal.registration.screens.remotebackuprestore.RemoteBackupRestoreProgress
import org.signal.registration.screens.signalloginpayment.PaymentAvailability
import org.signal.registration.util.SensitiveLog
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class RegistrationRepository(
  val context: Context,
  val networkController: NetworkController,
  val storageController: StorageController,
  val isLinkAndSyncAvailable: Boolean,
  val isPhoneNumberlessRegistrationAvailable: Boolean = false,
  private val isGooglePlayBillingAvailable: Boolean = false,
  private val isAdminRemoveAndDeleteCapable: Boolean = false,
  private val signalLoginPurchaseApi: OneTimePurchaseApi,
  private val googlePlayServicesStatus: () -> PaymentAvailability = { PaymentAvailability.fromConnectionResult(GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)) }
) {

  /** Gates debug-only affordances, like the manual receipt credential entry field on the Signal Login purchase screen. */
  val isDebugBuild: Boolean = context.isDebuggableBuild

  private val signalLoginConfigurationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val signalLoginConfigurationLock = Mutex()

  /**
   * In-flight or completed fetch of [requestSignalLoginConfiguration], so that concurrent callers share one request
   * rather than each hitting the service. Cleared again when the fetch fails, so a failure stays retryable.
   */
  private var signalLoginConfigurationRequest: Deferred<LoginConfiguration?>? = null

  companion object {
    private val TAG = Log.tag(RegistrationRepository::class)
    private val json = Json { ignoreUnknownKeys = true }

    private val SIGNAL_LOGIN_RECEIPT_LIFESPAN = (5 * 366).days
    private val SIGNAL_LOGIN_RECEIPT_CLOCK_SKEW_BUFFER = 2.days
    private val SIGNAL_LOGIN_RECEIPT_MAX_LIFESPAN = SIGNAL_LOGIN_RECEIPT_LIFESPAN + SIGNAL_LOGIN_RECEIPT_CLOCK_SKEW_BUFFER

    /** Builds a repository from the module's injected [RegistrationDependencies]. */
    fun create(context: Context): RegistrationRepository {
      val dependencies = RegistrationDependencies.get()
      val application = context.applicationContext

      return RegistrationRepository(
        context = application,
        networkController = dependencies.networkController,
        storageController = dependencies.storageController,
        isLinkAndSyncAvailable = dependencies.isLinkAndSyncAvailable,
        isPhoneNumberlessRegistrationAvailable = dependencies.isPhoneNumberlessRegistrationAvailable,
        isGooglePlayBillingAvailable = dependencies.isGooglePlayBillingAvailable,
        isAdminRemoveAndDeleteCapable = dependencies.isAdminRemoveAndDeleteCapable,
        signalLoginPurchaseApi = BillingFactory.createOneTimePurchaseApi(
          context = application,
          isAvailable = dependencies.isGooglePlayBillingAvailable
        )
      )
    }

    /**
     * The purchase option to buy within the service-provided Signal Login product. The service names the product but
     * not the option within it, so this half stays a client constant.
     */
    internal const val SIGNAL_LOGIN_PURCHASE_OPTION_ID = "nonumber"
  }

  suspend fun createSession(e164: String): RequestResult<SessionMetadata, CreateSessionError> = withContext(Dispatchers.IO) {
    val fcmToken = networkController.getFcmToken()
    networkController.createSession(
      e164 = e164,
      fcmToken = fcmToken,
      mcc = null,
      mnc = null
    )
  }

  suspend fun requestVerificationCode(
    sessionId: String,
    smsAutoRetrieveCodeSupported: Boolean,
    transport: VerificationCodeTransport
  ): RequestResult<SessionMetadata, RequestVerificationCodeError> = withContext(Dispatchers.IO) {
    networkController.requestVerificationCode(
      sessionId = sessionId,
      locale = Locale.getDefault(),
      androidSmsRetrieverSupported = smsAutoRetrieveCodeSupported,
      transport = transport
    )
  }

  /**
   * Starts the Play Services SMS retriever so an incoming verification code can be automatically entered.
   *
   * The listener [lives for 5 minutes](https://developers.google.com/android/reference/com/google/android/gms/auth/api/phone/SmsRetrieverApi).
   * Callers should pass the result as `smsAutoRetrieveCodeSupported` when requesting a code so the server formats the
   * SMS for retrieval.
   *
   * @return whether the Play Services SMS retriever was successfully started.
   */
  suspend fun registerSmsListener(): Boolean {
    Log.d(TAG, "Attempting to start verification code SMS retriever.")
    val started = withTimeoutOrNull(5.seconds.inWholeMilliseconds) {
      try {
        SmsRetriever.getClient(context).startSmsRetriever().await()
        Log.d(TAG, "Successfully started verification code SMS retriever.")
        true
      } catch (ex: Exception) {
        Log.w(TAG, "Could not start verification code SMS retriever due to exception.", ex)
        false
      }
    }

    if (started == null) {
      Log.w(TAG, "Could not start verification code SMS retriever due to timeout.")
    }

    return started == true
  }

  fun getCaptchaUrl(): String = networkController.getCaptchaUrl()

  suspend fun submitCaptchaToken(
    sessionId: String,
    captchaToken: String
  ): RequestResult<SessionMetadata, UpdateSessionError> = withContext(Dispatchers.IO) {
    networkController.updateSession(
      sessionId = sessionId,
      pushChallengeToken = null,
      captchaToken = captchaToken
    )
  }

  suspend fun awaitPushChallengeToken(): String? = withContext(Dispatchers.IO) {
    networkController.awaitPushChallengeToken()
  }

  suspend fun submitPushChallengeToken(
    sessionId: String,
    pushChallengeToken: String
  ): RequestResult<SessionMetadata, UpdateSessionError> = withContext(Dispatchers.IO) {
    networkController.updateSession(
      sessionId = sessionId,
      pushChallengeToken = pushChallengeToken,
      captchaToken = null
    )
  }

  suspend fun submitVerificationCode(
    sessionId: String,
    verificationCode: String
  ): RequestResult<SessionMetadata, SubmitVerificationCodeError> = withContext(Dispatchers.IO) {
    networkController.submitVerificationCode(
      sessionId = sessionId,
      verificationCode = verificationCode
    )
  }

  suspend fun getSvrCredentials(): RequestResult<SvrCredentials, NetworkController.GetSvrCredentialsError> = withContext(Dispatchers.IO) {
    networkController.getSvrCredentials().also {
      if (it is RequestResult.Success) {
        storageController.updateInProgressRegistrationData {
          svrCredentials = svrCredentials + SvrCredential(username = it.result.username, password = it.result.password)
        }
        BackupManager(context).dataChanged()
      }
    }
  }

  /**
   * Determines the region code to default the country picker to. In priority order:
   * 1. The region of the device's own phone number, if the phone permission is granted and the number is readable.
   * 2. The network operator's country.
   * 3. The SIM's home country.
   * 4. A best-guess region derived from the device locale.
   * 5. US, as a last resort.
   */
  fun getDefaultRegionCode(): String {
    return deviceNumberRegionCode()
      ?: Util.getNetworkCountryIso(context).takeIfValidRegion()
      ?: Util.getSimCountryIso(context).orElse(null).takeIfValidRegion()
      ?: CountryUtils.localeToRegionCode(Locale.getDefault()).takeIfValidRegion()
      ?: run {
        Log.w(TAG, "No usable region from telephony or locale. Defaulting to US.")
        "US"
      }
  }

  @SuppressLint("MissingPermission")
  private fun deviceNumberRegionCode(): String? {
    val hasPhonePermission = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED ||
      ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_NUMBERS) == PackageManager.PERMISSION_GRANTED

    if (!hasPhonePermission) {
      return null
    }

    val deviceNumber = Util.getDeviceNumber(context).orElse(null) ?: return null
    val phoneNumberUtil = PhoneNumberUtil.getInstance()
    return (phoneNumberUtil.getRegionCodeForNumber(deviceNumber) ?: phoneNumberUtil.getRegionCodeForCountryCode(deviceNumber.countryCode)).takeIfValidRegion()
  }

  private fun String?.takeIfValidRegion(): String? {
    return this?.takeIf { it.isNotEmpty() && PhoneNumberUtil.getInstance().getCountryCodeForRegion(it) != 0 }
  }

  suspend fun getRestoredSvrCredentials(): List<SvrCredentials> = withContext(Dispatchers.IO) {
    val data = storageController.readInProgressRegistrationData()
    data.svrCredentials.map { SvrCredentials(username = it.username, password = it.password) }
  }

  suspend fun checkSvrCredentials(e164: String, credentials: List<SvrCredentials>): RequestResult<CheckSvrCredentialsResponse, CheckSvrCredentialsError> = withContext(Dispatchers.IO) {
    networkController.checkSvrCredentials(e164, credentials)
  }

  /**
   * @param isRegistered Whether the account is already registered. This can be called before registration (e.g. to unlock a reglocked account), and in that
   *   case we must not commit the restored data to persistent storage yet.
   */
  suspend fun restoreMasterKeyFromSvr(
    svrCredentials: SvrCredentials,
    pin: String,
    forRegistrationLock: Boolean,
    isRegistered: Boolean
  ): RequestResult<MasterKeyResponse, RestoreMasterKeyError> = withContext(Dispatchers.IO) {
    networkController.restoreMasterKeyFromSvr(
      svrCredentials = svrCredentials,
      pin = pin
    ).also {
      if (it is RequestResult.Success) {
        storageController.updateInProgressRegistrationData {
          this.pin = pin
          this.masterKeyForInitialDataRestore = it.result.masterKey.serialize().toByteString()
          this.registrationLockEnabled = forRegistrationLock
          this.svrCredentials += SvrCredential(username = svrCredentials.username, password = svrCredentials.password)
        }

        if (isRegistered) {
          storageController.commitRegistrationData()
        } else {
          Log.i(TAG, "[restoreMasterKeyFromSvr] Not yet registered. Skipping commit of registration data.")
        }
      }
    }
  }

  /**
   * See [NetworkController.enqueueSvrGuessResetJobIfPossible]
   */
  suspend fun enqueueSvrResetGuessCountJob() {
    check(networkController.enqueueSvrGuessResetJobIfPossible()) { "Failed to enqueue SVR guess! Should not happen in this flow." }
  }

  /**
   * Registers a new account using a recovery password derived from the user's [MasterKey].
   *
   * This method:
   * 1. Generates and stores all required cryptographic key material
   * 2. Creates account attributes with registration IDs and capabilities
   * 3. Calls the network controller to register the account
   * 4. On success, saves the registration data to persistent storage
   *
   * @param e164 The phone number in E.164 format (used for basic auth)
   * @param recoveryPassword The recovery password, derived from the user's [MasterKey], which allows us to forgo session creation.
   * @param registrationLock The registration lock token derived from the master key, if unlocking a reglocked account. Must be null if the account is not reglocked.
   * @param skipDeviceTransfer Whether to skip device transfer flow
   * @return The registration result containing account information or an error
   */
  suspend fun registerAccountWithRecoveryPassword(
    e164: String,
    recoveryPassword: String,
    registrationLock: String? = null,
    skipDeviceTransfer: Boolean = true,
    preExistingRegistrationData: PreExistingRegistrationData? = null,
    existingAccountEntropyPool: AccountEntropyPool? = null
  ): RequestResult<RegisteredAccountData, RegisterAccountError> = withContext(Dispatchers.IO) {
    registerAccount(
      e164 = e164,
      sessionId = null,
      recoveryPassword = recoveryPassword,
      registrationLock = registrationLock,
      skipDeviceTransfer = skipDeviceTransfer,
      existingAccountEntropyPool = existingAccountEntropyPool ?: preExistingRegistrationData?.aep,
      existingAciIdentityKeyPair = preExistingRegistrationData?.aciIdentityKeyPair,
      existingPniIdentityKeyPair = preExistingRegistrationData?.pniIdentityKeyPair,
      unrestrictedUnidentifiedAccess = preExistingRegistrationData?.unrestrictedUnidentifiedAccess ?: false
    )
  }

  /**
   * Registers a new account after successful phone number verification.
   *
   * This method:
   * 1. Generates and stores all required cryptographic key material
   * 2. Creates account attributes with registration IDs and capabilities
   * 3. Calls the network controller to register the account
   * 4. On success, saves the registration data to persistent storage
   *
   * @param e164 The phone number in E.164 format (used for basic auth)
   * @param sessionId The verified session ID from phone number verification
   * @param registrationLock The registration lock token derived from the master key (if unlocking a reglocked account)
   * @param skipDeviceTransfer Whether to skip device transfer flow
   * @param preExistingRegistrationData The key material from this install's previous registration of the same number. When present, that AEP and
   *   those identity keys are re-used rather than generating new ones. Note that this is a rare occurrence -- re-registers *should* be able to
   *   register with a RRP (see [registerAccountWithRecoveryPassword]), but it's not a guaranteed thing. RRP's can theoretically fall out of sync.
   * @return The registration result containing account information or an error
   */
  suspend fun registerAccountWithSession(
    e164: String,
    sessionId: String,
    registrationLock: String? = null,
    skipDeviceTransfer: Boolean = true,
    preExistingRegistrationData: PreExistingRegistrationData? = null
  ): RequestResult<RegisteredAccountData, RegisterAccountError> = withContext(Dispatchers.IO) {
    registerAccount(
      e164 = e164,
      sessionId = sessionId,
      recoveryPassword = null,
      registrationLock = registrationLock,
      skipDeviceTransfer = skipDeviceTransfer,
      existingAccountEntropyPool = preExistingRegistrationData?.aep,
      existingAciIdentityKeyPair = preExistingRegistrationData?.aciIdentityKeyPair,
      existingPniIdentityKeyPair = preExistingRegistrationData?.pniIdentityKeyPair,
      unrestrictedUnidentifiedAccess = preExistingRegistrationData?.unrestrictedUnidentifiedAccess ?: false
    )
  }

  /**
   * Builds the presentation for [receiptCredential] that [registerAccountWithoutPhoneNumber] redeems.
   * See [NetworkController.createReceiptCredentialPresentation].
   */
  fun createReceiptCredentialPresentation(receiptCredential: ReceiptCredential): ReceiptCredentialResult<ReceiptCredentialPresentation> {
    return networkController.createReceiptCredentialPresentation(receiptCredential)
  }

  /**
   * Registers a brand new account that has no phone number, by redeeming [receiptCredentialPresentation] (issued for a
   * completed Signal Login purchase) as proof of payment.
   *
   * @return The registration result containing account information or an error
   */
  suspend fun registerAccountWithoutPhoneNumber(
    receiptCredentialPresentation: ReceiptCredentialPresentation,
    skipDeviceTransfer: Boolean = true
  ): RequestResult<RegisteredAccountData, RegisterAccountError> = withContext(Dispatchers.IO) {
    val result = registerAccount(
      e164 = null,
      sessionId = null,
      recoveryPassword = null,
      receiptCredentialPresentation = receiptCredentialPresentation,
      aci = null,
      registrationLock = null,
      skipDeviceTransfer = skipDeviceTransfer,
      existingAccountEntropyPool = null
    )

    if (result is RequestResult.Success) {
      if (result.result.response.authCredentialSalt == null) {
        Log.w(TAG, "[registerAccountWithoutPhoneNumber] The service did not return an authCredentialSalt!")
      }

      // Redeeming a receipt credential always creates a brand-new account, so there is nothing to restore.
      setRestoreDecision(RestoreDecision.NEW_ACCOUNT)
    }

    result
  }

  /**
   * Localized price of a Signal Login, as reported by Google Play.
   *
   * A failure to reach the service is reported as [SignalLoginPriceResult.TransientError] rather than
   * [SignalLoginPriceResult.Unavailable], since the configuration fetch is not cached on failure and so a retry can
   * still succeed.
   */
  /** Whether Google Play can take a payment for a Signal Login right now, and if not, what is wrong with it. */
  suspend fun getPaymentAvailability(): PaymentAvailability = withContext(Dispatchers.IO) {
    val services = googlePlayServicesStatus()
    if (!services.isAvailable) {
      Log.w(TAG, "[getPaymentAvailability] Google Play services cannot be used: $services")
      return@withContext services
    }

    if (!isGooglePlayBillingAvailable) {
      Log.w(TAG, "[getPaymentAvailability] This build has no Google Play billing, so nothing can be bought here.")
      return@withContext PaymentAvailability.PurchasesUnavailable
    }

    when (val billing = signalLoginPurchaseApi.getApiAvailability()) {
      BillingResponseCode.OK -> PaymentAvailability.Available
      BillingResponseCode.BILLING_UNAVAILABLE -> {
        Log.w(TAG, "[getPaymentAvailability] Google Play services works but billing does not, most likely because nobody is signed into the Play Store.")
        PaymentAvailability.NotSignedIn
      }
      else -> {
        Log.w(TAG, "[getPaymentAvailability] Unexpected billing availability: $billing. Letting the purchase attempt speak for itself.")
        PaymentAvailability.Available
      }
    }
  }

  suspend fun getSignalLoginPrice(): SignalLoginPriceResult = withContext(Dispatchers.IO) {
    val product = fetchSignalLoginConfiguration()?.toProductId()
    if (product == null) {
      return@withContext SignalLoginPriceResult.TransientError
    }

    when (val result = signalLoginPurchaseApi.queryProduct(product)) {
      is OneTimeProductResult.Success -> SignalLoginPriceResult.Available(result.product.formattedPrice)
      OneTimeProductResult.Unavailable -> SignalLoginPriceResult.Unavailable
      OneTimeProductResult.TransientError -> SignalLoginPriceResult.TransientError
    }
  }

  /**
   * Whether the user has already paid for a Signal Login that has not been redeemed yet, meaning
   * [startOrCompleteSignalLoginPurchase] will finish the job rather than charge them again.
   */
  suspend fun hasUnredeemedSignalLoginPurchase(): Boolean = withContext(Dispatchers.IO) {
    val product = fetchSignalLoginConfiguration()?.toProductId() ?: return@withContext false
    signalLoginPurchaseApi.queryUnconsumedPurchase(product) != null
  }

  /**
   * The service's Signal Login configuration, cached for the life of this repository since it changes rarely and the
   * purchase screen asks for it repeatedly. Null if the service would not give it to us.
   *
   * The fetch runs on [signalLoginConfigurationScope] rather than the caller's, so that a caller giving up (the user
   * leaving the payment screen) doesn't cancel the request another caller is waiting on.
   */
  private suspend fun fetchSignalLoginConfiguration(): LoginConfiguration? {
    val request = signalLoginConfigurationLock.withLock {
      signalLoginConfigurationRequest ?: signalLoginConfigurationScope
        .async { requestSignalLoginConfiguration() }
        .also { signalLoginConfigurationRequest = it }
    }

    val configuration = request.await()

    if (configuration == null) {
      signalLoginConfigurationLock.withLock {
        if (signalLoginConfigurationRequest === request) {
          signalLoginConfigurationRequest = null
        }
      }
    }

    return configuration
  }

  private suspend fun requestSignalLoginConfiguration(): LoginConfiguration? {
    return when (val result = networkController.getLoginConfiguration()) {
      is RequestResult.Success -> result.result
      is RequestResult.NonSuccess -> {
        Log.w(TAG, "[requestSignalLoginConfiguration] The service would not return a Signal Login configuration: ${result.error}")
        null
      }
      is RequestResult.RetryableNetworkError -> {
        Log.w(TAG, "[requestSignalLoginConfiguration] Network error fetching the Signal Login configuration.", result.networkError)
        null
      }
      is RequestResult.ApplicationError -> {
        Log.w(TAG, "[requestSignalLoginConfiguration] Application error fetching the Signal Login configuration.", result.cause)
        null
      }
    }
  }

  private fun LoginConfiguration.toProductId(): OneTimeProductId {
    return OneTimeProductId(productId = playProductId, purchaseOptionId = SIGNAL_LOGIN_PURCHASE_OPTION_ID)
  }

  /**
   * Begins buying a Signal Login: works out what to sell and gets Google Play ready to sell it.
   *
   * Stops short of showing the purchase sheet, since that needs an activity. A
   * [SignalLoginPurchaseStep.LaunchRequired] must be launched by the UI layer and its outcome handed to
   * [completeSignalLoginPurchase].
   *
   * Important: It's possible that we find out during this process that a user has an unconsumed purchased, likely from a prior failure.
   * If this is the case, we'll use it to register here.
   */
  suspend fun startOrCompleteSignalLoginPurchase(): SignalLoginPurchaseStep = withContext(Dispatchers.IO) {
    val configuration = fetchSignalLoginConfiguration()
    if (configuration == null) {
      Log.w(TAG, "[startOrCompleteSignalLoginPurchase] No Signal Login configuration, so we do not know what to sell.")
      return@withContext SignalLoginPurchaseStep.Finished(SignalLoginPurchaseResult.NetworkError)
    }

    when (val preparation = signalLoginPurchaseApi.preparePurchase(configuration.toProductId())) {
      is OneTimePurchasePreparation.Ready -> {
        SignalLoginPurchaseStep.LaunchRequired(preparation.launcher)
      }
      is OneTimePurchasePreparation.AlreadyOwned -> {
        Log.i(TAG, "[startOrCompleteSignalLoginPurchase] The user already paid for a Signal Login. Redeeming it rather than charging again.")
        SignalLoginPurchaseStep.Finished(redeemSignalLoginPurchaseAndRegister(preparation.purchase))
      }
      is OneTimePurchasePreparation.Unavailable -> {
        Log.w(TAG, "[startOrCompleteSignalLoginPurchase] Google Play cannot sell a Signal Login here.")
        SignalLoginPurchaseStep.Finished(SignalLoginPurchaseResult.PurchaseUnavailable)
      }
      is OneTimePurchasePreparation.NetworkError -> {
        Log.w(TAG, "[startOrCompleteSignalLoginPurchase] Network error talking to Google Play.")
        SignalLoginPurchaseStep.Finished(SignalLoginPurchaseResult.NetworkError)
      }
      is OneTimePurchasePreparation.GenericError -> {
        Log.w(TAG, "[startOrCompleteSignalLoginPurchase] Google Play could not prepare the purchase.")
        SignalLoginPurchaseStep.Finished(SignalLoginPurchaseResult.PurchaseFailed)
      }
    }
  }

  /**
   * Redeems the outcome of a purchase sheet launched for [startOrCompleteSignalLoginPurchase] into a brand new account with no
   * phone number.
   *
   * The purchase is persisted before it is redeemed, so a failure anywhere after payment leaves something to resume
   * from: starting again picks the existing purchase back up instead of charging a second time.
   */
  suspend fun completeSignalLoginPurchase(purchaseResult: OneTimePurchaseResult): SignalLoginPurchaseResult = withContext(Dispatchers.IO) {
    when (purchaseResult) {
      is OneTimePurchaseResult.Success -> {
        redeemSignalLoginPurchaseAndRegister(purchaseResult.purchase)
      }
      is OneTimePurchaseResult.UserCancelled -> {
        Log.i(TAG, "[completeSignalLoginPurchase] The user cancelled the purchase.")
        SignalLoginPurchaseResult.Cancelled
      }
      is OneTimePurchaseResult.Unavailable -> {
        Log.w(TAG, "[completeSignalLoginPurchase] Google Play cannot sell a Signal Login here.")
        SignalLoginPurchaseResult.PurchaseUnavailable
      }
      is OneTimePurchaseResult.NetworkError -> {
        Log.w(TAG, "[completeSignalLoginPurchase] Network error talking to Google Play.")
        SignalLoginPurchaseResult.NetworkError
      }
      is OneTimePurchaseResult.GenericError -> {
        Log.w(TAG, "[completeSignalLoginPurchase] Google Play failed to complete the purchase.")
        SignalLoginPurchaseResult.PurchaseFailed
      }
    }
  }

  /** Releases the Google Play billing connection and any in-flight configuration fetch. Call when the registration flow is done with it. */
  fun close() {
    signalLoginPurchaseApi.close()
    signalLoginConfigurationScope.cancel()
  }

  /**
   * Turns a paid-for [purchase] into a registered account.
   */
  private suspend fun redeemSignalLoginPurchaseAndRegister(purchase: OneTimePurchase): SignalLoginPurchaseResult {
    if (purchase.state == BillingPurchaseState.PENDING) {
      Log.i(TAG, "[redeemSignalLoginPurchaseAndRegister] The purchase has not settled with Google Play yet.")
      loadOrCreateReceiptCredentialRequestContext(purchase.purchaseToken)
      return SignalLoginPurchaseResult.PurchasePending
    }

    if (purchase.state != BillingPurchaseState.PURCHASED) {
      Log.w(TAG, "[redeemSignalLoginPurchaseAndRegister] Unexpected purchase state: ${purchase.state}")
      return SignalLoginPurchaseResult.PurchaseFailed
    }

    val requestContext = loadOrCreateReceiptCredentialRequestContext(purchase.purchaseToken)

    val credentialResult = networkController.createLoginPurchaseReceiptCredential(
      purchaseIdentifier = purchase.purchaseToken,
      receiptCredentialRequest = requestContext.request,
      paymentProvider = LoginPurchasePaymentProvider.GOOGLE_PLAY_BILLING
    )

    val credentialResponse = when (credentialResult) {
      is RequestResult.Success -> when (val issued = credentialResult.result) {
        is CreateLoginReceiptCredentialResult.Issued -> {
          issued.receiptCredentialResponse
        }
        CreateLoginReceiptCredentialResult.PurchasePending -> {
          Log.i(TAG, "[redeemSignalLoginPurchaseAndRegister] The service says the purchase is still pending.")
          return SignalLoginPurchaseResult.PurchasePending
        }
      }
      is RequestResult.NonSuccess -> {
        Log.w(TAG, "[redeemSignalLoginPurchaseAndRegister] The service would not issue a receipt credential: ${credentialResult.error}")
        return SignalLoginPurchaseResult.RedemptionFailed(credentialResult.error)
      }
      is RequestResult.RetryableNetworkError -> {
        Log.w(TAG, "[redeemSignalLoginPurchaseAndRegister] Network error requesting the receipt credential.", credentialResult.networkError)
        return SignalLoginPurchaseResult.NetworkError
      }
      is RequestResult.ApplicationError -> {
        Log.w(TAG, "[redeemSignalLoginPurchaseAndRegister] Application error requesting the receipt credential.", credentialResult.cause)
        return SignalLoginPurchaseResult.UnknownError
      }
    }

    val credential = when (val received = networkController.receiveReceiptCredential(requestContext, credentialResponse)) {
      is ReceiptCredentialResult.Success -> received.value
      ReceiptCredentialResult.VerificationFailed -> {
        Log.w(TAG, "[redeemSignalLoginPurchaseAndRegister] The service issued a credential we could not verify.")
        return SignalLoginPurchaseResult.UnknownError
      }
    }

    val configuration = fetchSignalLoginConfiguration()
    if (configuration == null) {
      Log.w(TAG, "[redeemSignalLoginPurchaseAndRegister] No Signal Login configuration, so we cannot validate the issued credential.")
      return SignalLoginPurchaseResult.NetworkError
    }

    if (!isSignalLoginReceiptCredentialValid(credential, configuration.level)) {
      Log.w(TAG, "[redeemSignalLoginPurchaseAndRegister] The service issued a credential that failed validation.")
      return SignalLoginPurchaseResult.UnknownError
    }

    val presentation = when (val built = networkController.createReceiptCredentialPresentation(credential)) {
      is ReceiptCredentialResult.Success -> built.value
      ReceiptCredentialResult.VerificationFailed -> {
        Log.w(TAG, "[redeemSignalLoginPurchaseAndRegister] Could not build a presentation for the issued credential.")
        return SignalLoginPurchaseResult.UnknownError
      }
    }

    return when (val registration = registerAccountWithoutPhoneNumber(presentation)) {
      is RequestResult.Success -> {
        Log.i(TAG, "[redeemSignalLoginPurchaseAndRegister] Registered without a phone number. Consuming the purchase.")
        consumeSignalLoginPurchase(purchase.purchaseToken)
        SignalLoginPurchaseResult.Registered(registration.result)
      }
      is RequestResult.NonSuccess -> {
        Log.w(TAG, "[redeemSignalLoginPurchaseAndRegister] Failed to register with the receipt credential: ${registration.error}")
        SignalLoginPurchaseResult.RegistrationFailed(registration.error)
      }
      is RequestResult.RetryableNetworkError -> {
        Log.w(TAG, "[redeemSignalLoginPurchaseAndRegister] Network error registering.", registration.networkError)
        SignalLoginPurchaseResult.NetworkError
      }
      is RequestResult.ApplicationError -> {
        Log.w(TAG, "[redeemSignalLoginPurchaseAndRegister] Application error registering.", registration.cause)
        SignalLoginPurchaseResult.UnknownError
      }
    }
  }

  /**
   * Guards against the service tagging a credential with a distinctive level or expiration that would let it link the
   * purchase to the account that redeems it.
   */
  private fun isSignalLoginReceiptCredentialValid(credential: ReceiptCredential, expectedLevel: Long): Boolean {
    val now = System.currentTimeMillis().milliseconds
    val maxExpirationTime = now + SIGNAL_LOGIN_RECEIPT_MAX_LIFESPAN
    val isCorrectLevel = credential.receiptLevel == expectedLevel
    val isExpiration86400 = credential.receiptExpirationTime % 86400 == 0L
    val isExpirationInTheFuture = credential.receiptExpirationTime.seconds > now
    val isExpirationWithinMax = credential.receiptExpirationTime.seconds <= maxExpirationTime

    Log.i(
      TAG,
      "[isSignalLoginReceiptCredentialValid] isCorrectLevel: $isCorrectLevel (actual: ${credential.receiptLevel}, expected: $expectedLevel), " +
        "isExpiration86400: $isExpiration86400, isExpirationInTheFuture: $isExpirationInTheFuture, isExpirationWithinMax: $isExpirationWithinMax"
    )

    return isCorrectLevel && isExpiration86400 && isExpirationInTheFuture && isExpirationWithinMax
  }

  /**
   * The service rejects a retry that redeems the same purchase with a different request, so we reuse the context we
   * persisted for this purchase if there is one.
   */
  private suspend fun loadOrCreateReceiptCredentialRequestContext(purchaseToken: String): ReceiptCredentialRequestContext {
    val persisted = storageController.readInProgressRegistrationData().signalLoginPurchase

    if (persisted != null && persisted.purchaseToken == purchaseToken) {
      val restored = try {
        ReceiptCredentialRequestContext(persisted.receiptCredentialRequestContext.toByteArray())
      } catch (e: InvalidInputException) {
        Log.w(TAG, "[loadOrCreateReceiptCredentialRequestContext] The persisted request context was unreadable. Starting over.", e)
        null
      }

      if (restored != null) {
        Log.i(TAG, "[loadOrCreateReceiptCredentialRequestContext] Reusing the request context persisted for this purchase.")
        return restored
      }
    }

    val created = networkController.createReceiptCredentialRequestContext()
    persistSignalLoginPurchase(purchaseToken, created)
    return created
  }

  private suspend fun persistSignalLoginPurchase(purchaseToken: String, requestContext: ReceiptCredentialRequestContext) {
    storageController.updateInProgressRegistrationData {
      signalLoginPurchase = SignalLoginPurchase(
        purchaseToken = purchaseToken,
        receiptCredentialRequestContext = requestContext.serialize().toByteString()
      )
    }
  }

  /**
   * Consuming makes the product purchasable again, which is what lets someone buy a second Signal Login for a second
   * account. It must happen only after the purchase has been redeemed, because Google Play can no longer verify a
   * consumed token.
   */
  private suspend fun consumeSignalLoginPurchase(purchaseToken: String) {
    if (!signalLoginPurchaseApi.consumePurchase(purchaseToken)) {
      // Google Play still reports the purchase as unconsumed, so we keep the persisted request context. Minting a new
      // one for a purchase the service already redeemed would earn a permanent AlreadyRedeemed.
      Log.w(TAG, "[consumeSignalLoginPurchase] Google Play would not consume the purchase. Keeping the persisted purchase so a later retry reuses its request context.")
      return
    }

    storageController.updateInProgressRegistrationData {
      signalLoginPurchase = null
    }
  }

  /**
   * Logs back in to the account with no phone number identified by [aci], using the [recoveryPassword] and [aep]
   * behind it.
   */
  suspend fun reRegisterAccountWithoutPhoneNumber(
    aci: ACI,
    recoveryPassword: String,
    aep: AccountEntropyPool,
    registrationLock: String? = null,
    skipDeviceTransfer: Boolean = true,
    totp: Int? = null,
    webAuthnResponse: String? = null
  ): RequestResult<RegisteredAccountData, RegisterAccountError> = withContext(Dispatchers.IO) {
    val result = registerAccount(
      e164 = null,
      sessionId = null,
      recoveryPassword = recoveryPassword,
      receiptCredentialPresentation = null,
      aci = aci,
      registrationLock = registrationLock,
      skipDeviceTransfer = skipDeviceTransfer,
      existingAccountEntropyPool = aep,
      totp = totp,
      webAuthnResponse = webAuthnResponse
    )

    if (result is RequestResult.Success && result.result.response.authCredentialSalt == null) {
      Log.w(TAG, "[reRegisterAccountWithoutPhoneNumber] The service did not return an authCredentialSalt!")
    }

    if (result is RequestResult.Success && (totp != null || webAuthnResponse != null)) {
      storageController.markHasTwoFactorMethods()
    }

    result
  }

  /**
   * Starts a provisioning session for QR-based quick restore.
   * See [NetworkController.startProvisioning].
   */
  fun startProvisioning(): Flow<ProvisioningEvent> {
    return networkController.startProvisioning()
  }

  /**
   * Starts a provisioning session for QR-based device linking.
   * See [NetworkController.startLinkDeviceProvisioning].
   */
  fun startLinkDeviceProvisioning(): Flow<NetworkController.LinkDeviceProvisioningEvent> = flow {
    emitAll(networkController.startLinkDeviceProvisioning(allowLinkAndSync = isCleanStart()))
  }

  /**
   * True if this device is linked to a different account (different ACI) than the one advertised in
   * [message]. Returns false for a fresh (never-registered) device.
   */
  suspend fun isProvisioningForDifferentAccount(message: NetworkController.LinkDeviceProvisioningMessage): Boolean {
    val previousAci = storageController.getPreExistingRegistrationData()?.aci ?: return false
    return previousAci != ACI.parseOrThrow(message.aci)
  }

  /**
   * True if this device has no pre-existing registration (a fresh, never-registered device).
   */
  suspend fun isCleanStart(): Boolean {
    return storageController.getPreExistingRegistrationData() == null
  }

  /**
   * Registers this device as a linked (secondary) device using data from the primary.
   * See [NetworkController.registerAsLinkedDevice].
   */
  suspend fun registerAsLinkedDevice(
    message: NetworkController.LinkDeviceProvisioningMessage,
    deviceName: String
  ): RequestResult<LinkedDeviceResult, RegisterAsLinkedDeviceError> = withContext(Dispatchers.IO) {
    checkNotNull(message.accountEntropyPool) { "Link provisioning message missing account entropy pool" }

    val phoneNumberData = message.phoneNumberData
    if (phoneNumberData == null) {
      check(isPhoneNumberlessRegistrationAvailable) { "Primary sent no phone number data, but linking to an account with no phone number isn't supported!" }
      Log.i(TAG, "[registerAsLinkedDevice] Primary sent no phone number data. Linking to an account with no phone number.")
      if (message.authCredentialSalt == null) {
        Log.w(TAG, "[registerAsLinkedDevice] Primary did not send an authCredentialSalt!")
      }
    }

    val e164 = phoneNumberData?.e164
    val accountEntropyPool = AccountEntropyPool(message.accountEntropyPool)
    val aci = ACI.parseOrThrow(message.aci)
    val pni = phoneNumberData?.let { PNI.parseOrThrow(it.pni) }
    val aciIdentityKeyPair = message.aciIdentityKeyPair
    val profileKey = ProfileKey(message.profileKey)
    val provisioningCode = message.provisioningCode

    val keyMaterial = generateKeyMaterial(
      existingAccountEntropyPool = accountEntropyPool,
      existingAciIdentityKeyPair = aciIdentityKeyPair,
      existingPniIdentityKeyPair = phoneNumberData?.pniIdentityKeyPair,
      profileKey = profileKey,
      includePniKeyMaterial = phoneNumberData != null
    )

    storageController.updateInProgressRegistrationData {
      this.profileKey = keyMaterial.profileKey.toByteString()
      this.accountEntropyPool = keyMaterial.accountEntropyPool.value
    }
    updateAccountData {
      this.aciIdentityKeyPair = keyMaterial.aciIdentityKeyPair.serialize().toByteString()
      this.aciSignedPreKey = keyMaterial.aciSignedPreKey.serialize().toByteString()
      this.aciLastResortKyberPreKey = keyMaterial.aciLastResortKyberPreKey.serialize().toByteString()
      this.aciRegistrationId = keyMaterial.aciRegistrationId
      this.unidentifiedAccessKey = keyMaterial.unidentifiedAccessKey.toByteString()
      this.servicePassword = keyMaterial.servicePassword

      keyMaterial.pni?.let { pniKeyMaterial ->
        this.pniIdentityKeyPair = pniKeyMaterial.identityKeyPair.serialize().toByteString()
        this.pniSignedPreKey = pniKeyMaterial.signedPreKey.serialize().toByteString()
        this.pniLastResortKyberPreKey = pniKeyMaterial.lastResortKyberPreKey.serialize().toByteString()
        this.pniRegistrationId = pniKeyMaterial.registrationId
      }
    }

    val fcmToken = networkController.getFcmToken()

    updateAccountData {
      this.fetchesMessages = fcmToken == null
    }

    val encryptedDeviceName = DeviceNameCipher.encryptDeviceName(deviceName.toByteArray(StandardCharsets.UTF_8), aciIdentityKeyPair)

    val deviceAttributes = DeviceAttributes(
      fetchesMessages = fcmToken == null,
      registrationId = keyMaterial.aciRegistrationId,
      pniRegistrationId = keyMaterial.pni?.registrationId,
      name = Base64.encodeWithPadding(encryptedDeviceName),
      capabilities = getAccountCapabilities().copy(optionalPhoneNumber = phoneNumberData == null)
    )

    val aciPreKeys = PreKeyCollection(
      identityKey = keyMaterial.aciIdentityKeyPair.publicKey,
      signedPreKey = keyMaterial.aciSignedPreKey,
      lastResortKyberPreKey = keyMaterial.aciLastResortKyberPreKey
    )

    val pniPreKeys = keyMaterial.pni?.let {
      PreKeyCollection(
        identityKey = it.identityKeyPair.publicKey,
        signedPreKey = it.signedPreKey,
        lastResortKyberPreKey = it.lastResortKyberPreKey
      )
    }

    val result = networkController.registerAsLinkedDevice(
      aci = aci,
      password = keyMaterial.servicePassword,
      provisioningCode = provisioningCode,
      deviceAttributes = deviceAttributes,
      aciPreKeys = aciPreKeys,
      pniPreKeys = pniPreKeys,
      fcmToken = fcmToken
    )

    if (result is RequestResult.Success) {
      updateAccountData {
        this.aci = aci.toString()

        if (e164 != null) {
          this.e164 = e164
        }

        if (pni != null) {
          this.pni = pni.toString()
        }

        if (message.authCredentialSalt != null) {
          this.authCredentialSalt = message.authCredentialSalt
        }

        this.linkedDeviceData = LinkedDeviceData(
          deviceId = result.result.deviceId.toInt(),
          deviceName = deviceName,
          ephemeralBackupKey = message.ephemeralBackupKey,
          mediaRootBackupKey = message.mediaRootBackupKey,
          readReceipts = message.readReceipts
        )
      }

      // Commits the account locally (writes keys, identity, the LinkedDeviceInfo and read-receipts pref built from linkedDeviceData).
      storageController.commitRegistrationData()

      // Network post-registration work: refresh remote config and request the initial sync from the primary.
      // The link-and-sync backup restore and storage-service restore are sequenced separately by the caller.
      networkController.onLinkedDeviceRegistered()
    }

    result.map { LinkedDeviceResult(hasLinkAndSyncBackup = message.ephemeralBackupKey != null) }
  }

  /**
   * Restores the link-and-sync message backup made available by the primary device, surfacing progress.
   * See [StorageController.restoreLinkAndSyncBackup].
   */
  fun restoreLinkAndSyncBackup(): Flow<LinkAndSyncProgress> = flow {
    emit(LinkAndSyncProgress.Waiting)
    when (val result = networkController.awaitLinkAndSyncArchive()) {
      is LinkAndSyncWaitResult.ArchiveAvailable -> emitAll(storageController.restoreLinkAndSyncBackup(result.cdn, result.key))
      LinkAndSyncWaitResult.ContinueWithoutBackup -> {
        Log.w(TAG, "[restoreLinkAndSyncBackup] Primary declined to provide a backup; continuing without one.")
        emit(LinkAndSyncProgress.Complete)
      }
      LinkAndSyncWaitResult.RelinkRequired -> {
        Log.w(TAG, "[restoreLinkAndSyncBackup] Primary requested re-link; local registration is invalid.")
        emit(LinkAndSyncProgress.RelinkRequired)
      }
    }
  }

  /**
   * Waits for the primary to make a link-and-sync archive available.
   */
  suspend fun awaitLinkAndSyncArchive(): LinkAndSyncWaitResult = withContext(Dispatchers.IO) {
    val ephemeralBackupKey = storageController.readInProgressRegistrationData().accountData?.linkedDeviceData?.ephemeralBackupKey
    if (ephemeralBackupKey == null) {
      Log.i(TAG, "[awaitLinkAndSyncArchive] No ephemeral backup key in registration data; no archive expected.")
      return@withContext LinkAndSyncWaitResult.ContinueWithoutBackup
    }
    networkController.awaitLinkAndSyncArchive()
  }

  /**
   * Restores account data from the storage service after linking. Call immediately after linking when there
   * is no link-and-sync backup, or only after the backup has been applied when there is one.
   *
   * See [NetworkController.restoreLinkedDeviceFromStorageService].
   */
  suspend fun restoreLinkedDeviceFromStorageService() = withContext(Dispatchers.IO) {
    networkController.restoreLinkedDeviceFromStorageService()
    setRestoreDecision(RestoreDecision.NEW_ACCOUNT)
  }

  /**
   * Reports the user's chosen restore method to the server so the old (quick-restore) device's UI can update.
   * See [NetworkController.setRestoreMethod].
   */
  suspend fun setRestoreMethod(
    token: String,
    method: RestoreMethod
  ): RequestResult<Unit, SetRestoreMethodError> = withContext(Dispatchers.IO) {
    networkController.setRestoreMethod(token, method)
  }

  /**
   * Registers an account using data received from the old device via QR provisioning.
   *
   * This method:
   * 1. Saves provisioning metadata (restore token, backup info) to storage
   * 2. Re-uses the identity key pairs and AEP from the old device
   * 3. Derives the recovery password from the provisioned AEP
   * 4. Registers the account
   *
   * @param provideRegistrationLock Whether to include the reglock token derived from the provisioned AEP, if unlocking a reglocked account.
   */
  suspend fun registerAccountWithProvisioningData(
    provisioningMessage: NetworkController.ProvisioningMessage,
    provideRegistrationLock: Boolean = false
  ): RequestResult<RegisteredAccountData, RegisterAccountError> = withContext(Dispatchers.IO) {
    storageController.updateInProgressRegistrationData {
      provisioningData = ProvisioningData(
        restoreMethodToken = provisioningMessage.restoreMethodToken,
        platform = when (provisioningMessage.platform) {
          NetworkController.ProvisioningMessage.Platform.ANDROID -> ProvisioningData.Platform.ANDROID
          NetworkController.ProvisioningMessage.Platform.IOS -> ProvisioningData.Platform.IOS
        },
        tier = when (provisioningMessage.tier) {
          NetworkController.ProvisioningMessage.Tier.FREE -> ProvisioningData.Tier.FREE
          NetworkController.ProvisioningMessage.Tier.PAID -> ProvisioningData.Tier.PAID
          null -> ProvisioningData.Tier.TIER_UNKNOWN
        },
        backupTimestampMs = provisioningMessage.backupTimestampMs ?: 0,
        backupSizeBytes = provisioningMessage.backupSizeBytes ?: 0,
        backupVersion = provisioningMessage.backupVersion
      )
      pin = provisioningMessage.pin ?: ""
    }

    val aep = AccountEntropyPool(provisioningMessage.accountEntropyPool)
    val masterKey = aep.deriveMasterKey()
    val recoveryPassword = masterKey.deriveRegistrationRecoveryPassword()

    registerAccount(
      e164 = provisioningMessage.e164,
      sessionId = null,
      recoveryPassword = recoveryPassword,
      aci = provisioningMessage.aci.takeIf { provisioningMessage.e164 == null },
      registrationLock = masterKey.deriveRegistrationLock().takeIf { provideRegistrationLock },
      skipDeviceTransfer = true,
      existingAccountEntropyPool = aep,
      existingAciIdentityKeyPair = provisioningMessage.aciIdentityKeyPair,
      existingPniIdentityKeyPair = provisioningMessage.pniIdentityKeyPair
    )
  }

  /**
   * Registers a new account.
   *
   * This method:
   * 1. Generates and stores all required cryptographic key material
   * 2. Creates account attributes with registration IDs and capabilities
   * 3. Calls the network controller to register the account
   * 4. On success, saves the registration data to persistent storage
   *
   * Must provide exactly one of [sessionId], [recoveryPassword], or [receiptCredentialPresentation]. Providing a
   * [receiptCredentialPresentation] or an [aci] registers an account that has no phone number, so [e164] must be null.
   * A [receiptCredentialPresentation] sends no PNI key material at all, while an [aci] always sends throwaway PNI key
   * material, which the service requires of any recovery-by-identifier. That material is only kept locally if the
   * response says the reclaimed account has a phone number, meaning the service kept it too.
   *
   * @param e164 The phone number in E.164 format (used for basic auth). Null when registering without a phone number.
   * @param sessionId The verified session ID from phone number verification.
   * @param recoveryPassword The recovery password, derived from the user's [MasterKey], which allows us to forgo session creation.
   * @param receiptCredentialPresentation Proof of payment for a completed Signal Login purchase, redeemed to register without a phone number.
   * @param registrationLock The registration lock token derived from the master key (if unlocking a reglocked account). Important: if you provide this, the user will be registered with reglock enabled.
   * @param skipDeviceTransfer Whether to skip device transfer flow
   * @param preExistingRegistrationData If present, we will use the pre-existing key material from this pre-existing registration rather than generating new key material.
   * @param aci The ACI of the existing phone-numberless account being logged back in to. Requires a [recoveryPassword], and implies there is no [e164].
   * @return The registration result containing account information or an error
   */
  private suspend fun registerAccount(
    e164: String?,
    sessionId: String?,
    recoveryPassword: String?,
    receiptCredentialPresentation: ReceiptCredentialPresentation? = null,
    aci: ACI? = null,
    registrationLock: String? = null,
    skipDeviceTransfer: Boolean = true,
    existingAccountEntropyPool: AccountEntropyPool? = null,
    existingAciIdentityKeyPair: IdentityKeyPair? = null,
    existingPniIdentityKeyPair: IdentityKeyPair? = null,
    unrestrictedUnidentifiedAccess: Boolean = false,
    totp: Int? = null,
    webAuthnResponse: String? = null
  ): RequestResult<RegisteredAccountData, RegisterAccountError> = withContext(Dispatchers.IO) {
    val phoneNumberless = receiptCredentialPresentation != null || aci != null

    check(listOfNotNull(sessionId, recoveryPassword, receiptCredentialPresentation).size == 1) { "Must provide exactly one of: sessionId, recoveryPassword, receiptCredentialPresentation" }
    check(aci == null || recoveryPassword != null) { "Must provide a recoveryPassword alongside an aci" }
    if (phoneNumberless) {
      check(e164 == null) { "Must not provide an e164 when registering without a phone number" }
    } else {
      check(e164 != null) { "Must provide an e164 when registering with a phone number" }
    }

    Log.i(TAG, "[registerAccount] Starting registration for $e164. sessionId: ${sessionId != null}, recoveryPassword: ${recoveryPassword != null}, receiptCredentialPresentation: ${receiptCredentialPresentation != null}, aci: ${aci != null}, phoneNumberless: $phoneNumberless, registrationLock: ${registrationLock != null}, skipDeviceTransfer: $skipDeviceTransfer, existingAep: ${existingAccountEntropyPool != null}, totp: ${totp != null}, webAuthn: ${webAuthnResponse != null}")

    val inProgressData = storageController.readInProgressRegistrationData()
    val resumedAciIdentityKeyPair = inProgressData.accountData?.aciIdentityKeyPair?.takeIf { it.size > 0 }?.let { IdentityKeyPair(it.toByteArray()) }
    val resumedPniIdentityKeyPair = inProgressData.accountData?.pniIdentityKeyPair?.takeIf { it.size > 0 }?.let { IdentityKeyPair(it.toByteArray()) }
    val resumedProfileKey = inProgressData.profileKey.takeIf { it.size > 0 }?.let { ProfileKey(it.toByteArray()) }

    val keyMaterial = generateKeyMaterial(
      existingAccountEntropyPool = existingAccountEntropyPool,
      existingAciIdentityKeyPair = existingAciIdentityKeyPair ?: resumedAciIdentityKeyPair,
      existingPniIdentityKeyPair = existingPniIdentityKeyPair ?: resumedPniIdentityKeyPair,
      profileKey = resumedProfileKey,
      includePniKeyMaterial = !phoneNumberless
    )

    storageController.updateInProgressRegistrationData {
      this.profileKey = keyMaterial.profileKey.toByteString()
      this.accountEntropyPool = keyMaterial.accountEntropyPool.value
    }
    updateAccountData {
      this.aciIdentityKeyPair = keyMaterial.aciIdentityKeyPair.serialize().toByteString()
      this.aciSignedPreKey = keyMaterial.aciSignedPreKey.serialize().toByteString()
      this.aciLastResortKyberPreKey = keyMaterial.aciLastResortKyberPreKey.serialize().toByteString()
      this.aciRegistrationId = keyMaterial.aciRegistrationId
      this.unidentifiedAccessKey = keyMaterial.unidentifiedAccessKey.toByteString()
      this.servicePassword = keyMaterial.servicePassword

      keyMaterial.pni?.let { pniKeyMaterial ->
        this.pniIdentityKeyPair = pniKeyMaterial.identityKeyPair.serialize().toByteString()
        this.pniSignedPreKey = pniKeyMaterial.signedPreKey.serialize().toByteString()
        this.pniLastResortKyberPreKey = pniKeyMaterial.lastResortKyberPreKey.serialize().toByteString()
        this.pniRegistrationId = pniKeyMaterial.registrationId
      }
    }

    val fcmToken = networkController.getFcmToken()

    updateAccountData {
      this.fetchesMessages = fcmToken == null
    }

    val newMasterKey = keyMaterial.accountEntropyPool.deriveMasterKey()
    val newRecoveryPassword = newMasterKey.deriveRegistrationRecoveryPassword()

    SensitiveLog.d(TAG, "[registerAccount] Using master key [${Hex.toStringCondensed(newMasterKey.serialize())}] and RRP [$newRecoveryPassword]")

    val pniKeyMaterialForRequest = when {
      // Traditional registration with a number requires PNI material
      !phoneNumberless -> checkNotNull(keyMaterial.pni) { "Missing PNI key material for a primary registration!" }
      // Numberless re-registration requires PNI material just in case, and the response tells us if we should keep it
      aci != null -> generatePniKeyMaterial()
      // Fresh numberless registration requires null PNI material
      receiptCredentialPresentation != null -> null
      else -> error("Invalid state! numberless: $phoneNumberless, hasAci: ${aci != null}, hasReceiptCredential: ${receiptCredentialPresentation != null}")
    }

    val accountAttributes = AccountAttributes(
      signalingKey = null,
      registrationId = keyMaterial.aciRegistrationId,
      voice = true,
      video = true,
      fetchesMessages = fcmToken == null,
      registrationLock = registrationLock,
      unidentifiedAccessKey = keyMaterial.unidentifiedAccessKey,
      unrestrictedUnidentifiedAccess = unrestrictedUnidentifiedAccess,
      discoverableByPhoneNumber = if (phoneNumberless) null else false, // Important -- this should be false initially, and then the user should be given a choice as to whether to turn it on later
      capabilities = getAccountCapabilities().copy(optionalPhoneNumber = phoneNumberless),
      pniRegistrationId = pniKeyMaterialForRequest?.registrationId,
      recoveryPassword = newRecoveryPassword
    )

    val pniPreKeys = pniKeyMaterialForRequest?.let {
      PreKeyCollection(
        identityKey = it.identityKeyPair.publicKey,
        signedPreKey = it.signedPreKey,
        lastResortKyberPreKey = it.lastResortKyberPreKey
      )
    }

    val result = networkController.registerAccount(
      e164 = e164,
      password = keyMaterial.servicePassword,
      sessionId = sessionId,
      recoveryPassword = recoveryPassword,
      receiptCredentialPresentation = receiptCredentialPresentation,
      attributes = accountAttributes,
      aciPreKeys = keyMaterial.toAciPreKeyCollection(),
      pniPreKeys = pniPreKeys,
      fcmToken = fcmToken,
      skipDeviceTransfer = skipDeviceTransfer,
      aci = aci,
      totp = totp,
      webAuthnResponse = webAuthnResponse
    )

    when (result) {
      is RequestResult.Success -> {
        if (!isPhoneNumberlessRegistrationAvailable) {
          checkNotNull(result.result.e164) { "Missing e164 in the response for a primary registration!" }
          checkNotNull(result.result.pni) { "Missing PNI in the response for a primary registration!" }
        }

        // Numberless re-reg sends throwaway PNI material, and the response tells us if we had a phone number or not.
        // Only keep the PNI material if it turns out there was a number associated with the account.
        val pniKeyMaterialToKeep = keyMaterial.pni ?: pniKeyMaterialForRequest?.takeIf { result.result.pni != null }

        if (aci != null) {
          Log.i(TAG, "[registerAccount] Reclaimed an account that ${if (result.result.pni != null) "has" else "does not have"} a phone number. Keeping the PNI key material we sent: ${pniKeyMaterialToKeep != null}")
        }

        storageController.updateInProgressRegistrationData {
          this.accountEntropyPool = keyMaterial.accountEntropyPool.value
        }
        updateAccountData {
          this.e164 = result.result.e164
          this.aci = result.result.aci
          this.pni = result.result.pni
          this.servicePassword = keyMaterial.servicePassword
          this.reRegistration = result.result.reregistration
          this.authCredentialSalt = result.result.authCredentialSalt?.let { Base64.decode(it).toByteString() }

          if (pniKeyMaterialToKeep != null) {
            this.pniIdentityKeyPair = pniKeyMaterialToKeep.identityKeyPair.serialize().toByteString()
            this.pniSignedPreKey = pniKeyMaterialToKeep.signedPreKey.serialize().toByteString()
            this.pniLastResortKyberPreKey = pniKeyMaterialToKeep.lastResortKyberPreKey.serialize().toByteString()
            this.pniRegistrationId = pniKeyMaterialToKeep.registrationId
          } else {
            // An earlier, abandoned attempt in this same registration may have left PNI material behind, and an
            // account with no PNI must not be committed holding on to it.
            this.pniIdentityKeyPair = ByteString.EMPTY
            this.pniSignedPreKey = ByteString.EMPTY
            this.pniLastResortKyberPreKey = ByteString.EMPTY
            this.pniRegistrationId = 0
          }
        }
        storageController.commitRegistrationData()

        RequestResult.Success(RegisteredAccountData(result.result, keyMaterial.copy(pni = pniKeyMaterialToKeep), ACI.parseOrThrow(result.result.aci)))
      }
      is RequestResult.NonSuccess -> result
      is RequestResult.RetryableNetworkError -> result
      is RequestResult.ApplicationError -> result
    }
  }

  private fun KeyMaterial.toAciPreKeyCollection(): PreKeyCollection {
    return PreKeyCollection(
      identityKey = aciIdentityKeyPair.publicKey,
      signedPreKey = aciSignedPreKey,
      lastResortKyberPreKey = aciLastResortKyberPreKey
    )
  }

  /**
   * Reads any locally-cached profile data (given/family name, avatar) so the create-profile screen
   * can pre-seed itself or skip outright when the user is re-registering with profile data still on
   * disk. See [StorageController.getStoredProfileData].
   */
  suspend fun getStoredProfileData(): StoredProfileData = withContext(Dispatchers.IO) {
    storageController.getStoredProfileData()
  }

  /**
   * Best-effort restore of the AccountRecord from the storage service, with a timeout for the UI.
   * The work continues in the background even if [timeout] elapses. See [NetworkController.restoreAccountRecord].
   */
  suspend fun restoreAccountRecord(
    timeout: Duration = 10.seconds
  ): RequestResult<Unit, NetworkController.RestoreAccountRecordError> = withContext(Dispatchers.IO) {
    networkController.restoreAccountRecord(timeout)
  }

  /**
   * Persists the freshly-created profile to local storage and arranges for it to be uploaded.
   * See [NetworkController.setProfile].
   */
  suspend fun setProfile(
    givenName: String,
    familyName: String,
    avatar: ByteArray?,
    discoverableByPhoneNumber: Boolean
  ): RequestResult<Unit, NetworkController.SetProfileError> = withContext(Dispatchers.IO) {
    networkController.setProfile(givenName, familyName, avatar, discoverableByPhoneNumber)
  }

  /**
   * Reserves a username made from [nickname] plus [discriminator], or a server-assigned discriminator if none is given.
   * See [NetworkController.reserveUsername].
   */
  suspend fun reserveUsername(nickname: String, discriminator: String? = null): RequestResult<Username, ReserveUsernameError> = withContext(Dispatchers.IO) {
    networkController.reserveUsername(nickname, discriminator)
  }

  /**
   * Confirms a previously-reserved username on the service and persists it locally as the account's username.
   * See [NetworkController.confirmUsername].
   */
  suspend fun confirmUsername(username: Username): RequestResult<Unit, ConfirmUsernameError> = withContext(Dispatchers.IO) {
    val result = networkController.confirmUsername(username)

    if (result is RequestResult.Success) {
      storageController.saveUsername(result.result.username.username, result.result.link)
    }

    // Drop the success type
    result.map { }
  }

  suspend fun setNewlyCreatedPin(
    pin: String,
    isAlphanumeric: Boolean,
    masterKey: MasterKey
  ): RequestResult<SvrCredentials?, NetworkController.BackupMasterKeyError> = withContext(Dispatchers.IO) {
    val result = networkController.setPinAndMasterKeyOnSvr(pin, masterKey)

    if (result is RequestResult.Success) {
      storageController.updateInProgressRegistrationData {
        this.pin = pin
        result.result?.let { credential ->
          this.svrCredentials += SvrCredential(username = credential.username, password = credential.password)
        }
      }
      storageController.commitRegistrationData()
    }

    result
  }

  /**
   * Records that the user has chosen not to create a PIN.
   *
   * This does not perform the opt-out itself -- it simply notes the user's choice in the in-progress
   * registration data and commits it. The app applies the actual opt-out (clearing PIN/registration lock
   * state, refreshing attributes, etc.) when it persists the committed [org.signal.registration.proto.RegistrationData].
   *
   * Any previously-recorded PIN state is cleared so the persisted blob stays internally consistent.
   */
  suspend fun setPinOptedOut(): Unit = withContext(Dispatchers.IO) {
    Log.i(TAG, "[setPinOptedOut] Recording PIN opt-out in registration data.")
    storageController.updateInProgressRegistrationData {
      this.pinOptedOut = true
      this.pin = ""
      this.registrationLockEnabled = false
    }
    storageController.commitRegistrationData()
  }

  /**
   * Persist any data in our scratch storage that was restored as part of a backup (remote or local) so that we don't
   * accidentally overwrite it when we commit it.
   */
  suspend fun persistRestoredBackupState(restoredPin: String?, restoredProfileKey: ProfileKey?) {
    storageController.updateInProgressRegistrationData {
      pin = restoredPin ?: pin
      profileKey = restoredProfileKey?.serialize()?.toByteString() ?: profileKey
    }
  }

  /**
   * Persists identity key pairs restored from a pre-registration local backup into our scratch storage, so that the
   * upcoming registration reuses the device's existing identity rather than generating a fresh one.
   */
  suspend fun persistRestoredIdentityKeys(restoredAciIdentityKey: IdentityKeyPair?, restoredPniIdentityKey: IdentityKeyPair?) {
    updateAccountData {
      aciIdentityKeyPair = restoredAciIdentityKey?.serialize()?.toByteString() ?: aciIdentityKeyPair
      pniIdentityKeyPair = restoredPniIdentityKey?.serialize()?.toByteString() ?: pniIdentityKeyPair
    }
  }

  /**
   * Records the terminal restore decision the user reached (new account, skipped a restore, or successfully restored)
   * and commits it. The app translates this into its own restore-decision state so the rest of the app knows what
   * happened during registration.
   */
  suspend fun setRestoreDecision(decision: RestoreDecision): Unit = withContext(Dispatchers.Default) {
    Log.i(TAG, "[setRestoreDecision] Recording restore decision: $decision")
    storageController.setRestoreDecision(decision)
  }

  suspend fun getPreExistingRegistrationData(): PreExistingRegistrationData? {
    return storageController.getPreExistingRegistrationData()
  }

  /**
   * Persists the current flow state as JSON in the in-progress registration data proto.
   */
  suspend fun saveFlowState(state: RegistrationFlowState) = withContext(Dispatchers.IO) {
    Log.d(TAG, "[saveFlowState] Saving flow state: $state")
    try {
      val json = json.encodeToString(PersistedFlowState.serializer(), state.toPersistedFlowState())
      storageController.updateInProgressRegistrationData {
        flowStateJson = json
      }
    } catch (e: Exception) {
      Log.w(TAG, "[saveFlowState] Failed to save flow state.", e)
    }
  }

  /**
   * Restores the flow state from disk. Returns null if no state is saved or deserialization fails.
   * Reconstructs [RegistrationFlowState.accountEntropyPool] and [RegistrationFlowState.temporaryMasterKey]
   * from their dedicated proto fields, and loads [RegistrationFlowState.preExistingRegistrationData]
   * from permanent storage.
   */
  suspend fun restoreFlowState(): RegistrationFlowState? = withContext(Dispatchers.IO) {
    try {
      val data = storageController.readInProgressRegistrationData()
      if (data.flowStateJson.isEmpty()) return@withContext null

      val persisted = json.decodeFromString(PersistedFlowState.serializer(), data.flowStateJson)

      val aep = data.accountEntropyPool.takeIf { it.isNotEmpty() }?.let { AccountEntropyPool(it) }
      val masterKey = data.masterKeyForInitialDataRestore.takeIf { it.size > 0 }?.let { MasterKey(it.toByteArray()) }
      val preExisting = storageController.getPreExistingRegistrationData()

      persisted.toRegistrationFlowState(
        accountEntropyPool = aep,
        temporaryMasterKey = masterKey,
        preExistingRegistrationData = preExisting
      )
    } catch (e: Exception) {
      Log.w(TAG, "Failed to restore flow state", e)
      null
    }
  }

  /**
   * Wipes all local app data and relaunches the app. Used when the primary asks a freshly-linked device to
   * re-link, which leaves this device's partial local registration invalid.
   */
  suspend fun clearLocalDataAndRestart() {
    storageController.clearLocalDataAndRestart()
  }

  /**
   * Deletes all in-progress registration data. Called once registration is fully complete, so the scratch data is
   * never reused by a later flow.
   */
  suspend fun clearInProgressRegistrationData() = withContext(Dispatchers.IO) {
    storageController.clearAllData()
  }

  /**
   * The time the in-progress registration data was last written, as epoch milliseconds, or null if nothing has been
   * written yet. Read from the in-progress data's `lastUpdatedMillis`, which is stamped on every write.
   */
  suspend fun getInProgressRegistrationDataLastUpdated(): Long? = withContext(Dispatchers.IO) {
    storageController.readInProgressRegistrationData().lastUpdatedMillis.takeIf { it > 0 }
  }

  /**
   * True if a PIN is already known for this registration -- restored from a backup or provided by the old device
   * during a quick restore -- and persisted in the in-progress registration data.
   */
  suspend fun hasKnownPin(): Boolean = withContext(Dispatchers.IO) {
    storageController.readInProgressRegistrationData().pin.isNotEmpty()
  }

  /**
   * Clears any persisted flow state JSON from the in-progress registration data.
   */
  suspend fun clearFlowState() = withContext(Dispatchers.IO) {
    try {
      storageController.updateInProgressRegistrationData {
        flowStateJson = ""
      }
    } catch (e: Exception) {
      Log.w(TAG, "Failed to clear flow state", e)
    }
  }

  /**
   * Validates a registration session by fetching its current status from the server.
   * Returns fresh [SessionMetadata] on success, or null if the session is expired/invalid.
   */
  suspend fun validateSession(sessionId: String): SessionMetadata? = withContext(Dispatchers.IO) {
    when (val result = networkController.getSession(sessionId)) {
      is RequestResult.Success -> result.result
      else -> null
    }
  }

  /**
   * Checks whether the in-progress registration data indicates a completed registration
   * (i.e. both ACI and PNI have been saved).
   */
  suspend fun isRegistered(): Boolean = withContext(Dispatchers.IO) {
    val accountData = storageController.readInProgressRegistrationData().accountData
    accountData != null && accountData.aci.isNotEmpty() && !accountData.pni.isNullOrEmpty()
  }

  fun restoreV1Backup(rootUri: Uri, backupUri: Uri, passphrase: String): Flow<LocalBackupRestoreProgress> {
    return storageController.restoreLocalBackupV1(rootUri, backupUri, passphrase)
  }

  fun restoreV2Backup(rootUri: Uri, backupUri: Uri, aep: AccountEntropyPool): Flow<LocalBackupRestoreProgress> {
    return storageController.restoreLocalBackupV2(rootUri, backupUri, aep)
  }

  /** Verifies that [aep] can decrypt the V2 local backup at [backupUri] without restoring anything. */
  suspend fun verifyLocalBackupKey(backupUri: Uri, aep: AccountEntropyPool): Boolean = withContext(Dispatchers.IO) {
    storageController.verifyLocalBackupKey(backupUri, aep)
  }

  suspend fun scanLocalBackupFolder(folderUri: Uri): List<LocalBackupInfo> = withContext(Dispatchers.IO) {
    storageController.scanLocalBackupFolder(folderUri)
  }

  /**
   * Fetches metadata about the remote backup that [aep] unlocks, re-initializing the backupId and retrying once if we fail
   * to verify our credentials.
   */
  suspend fun getAndMaybeHealRemoteBackupInfo(aep: AccountEntropyPool): RequestResult<NetworkController.GetBackupInfoResponse, NetworkController.GetBackupInfoError> = withContext(Dispatchers.IO) {
    val result = networkController.getRemoteBackupInfo(aep)

    if (result !is RequestResult.NonSuccess || result.error !is NetworkController.GetBackupInfoError.CredentialVerificationFailed) {
      return@withContext result
    }

    Log.w(TAG, "[getAndMaybeHealRemoteBackupInfo] Credential failed zk verification. Re-committing the backup-id and retrying.")

    when (val reserveResult = networkController.reserveBackupId(aep)) {
      is RequestResult.Success -> {
        Log.i(TAG, "[getAndMaybeHealRemoteBackupInfo] Backup-id re-committed. Retrying.")
        networkController.getRemoteBackupInfo(aep)
      }
      is RequestResult.NonSuccess -> {
        Log.w(TAG, "[getAndMaybeHealRemoteBackupInfo] Could not re-commit the backup-id: ${reserveResult.error}")
        result
      }
      is RequestResult.RetryableNetworkError -> {
        Log.w(TAG, "[getAndMaybeHealRemoteBackupInfo] Network error re-committing the backup-id.", reserveResult.networkError)
        RequestResult.RetryableNetworkError(reserveResult.networkError)
      }
      is RequestResult.ApplicationError -> {
        Log.w(TAG, "[getAndMaybeHealRemoteBackupInfo] Application error re-committing the backup-id.", reserveResult.cause)
        RequestResult.ApplicationError(reserveResult.cause)
      }
    }
  }

  suspend fun getBackupFileLastModified(aep: AccountEntropyPool, backupInfo: NetworkController.GetBackupInfoResponse): RequestResult<Long, NetworkController.GetBackupInfoError> = withContext(Dispatchers.IO) {
    networkController.getBackupFileLastModified(aep, backupInfo)
  }

  suspend fun verifyBackupKeyAssociatedWithAccount(aep: AccountEntropyPool): RequestResult<Unit, NetworkController.VerifyBackupKeyError> = withContext(Dispatchers.IO) {
    networkController.verifyBackupKeyAssociatedWithAccount(aep)
  }

  fun restoreRemoteBackup(aep: AccountEntropyPool): Flow<RemoteBackupRestoreProgress> {
    return storageController.restoreRemoteBackup(aep)
  }

  suspend fun saveVerifiedUserSuppliedAep(aep: AccountEntropyPool): Unit = withContext(Dispatchers.IO) {
    storageController.updateInProgressRegistrationData {
      this.accountEntropyPool = aep.value
    }
    storageController.commitRegistrationData()
  }

  suspend fun commitFinalRegistrationData(): Unit = withContext(Dispatchers.IO) {
    storageController.commitRegistrationData()
    networkController.enqueueAccountAttributesSyncJob()
    networkController.enqueueSvrGuessResetJobIfPossible()
    storageController.onRegistrationFlowFinished()
  }

  /**
   * Applies [updater] to the one-time [AccountData] within the in-progress registration data. Only the registration
   * process itself should write account data -- it is frozen once committed.
   */
  private suspend fun updateAccountData(updater: AccountData.Builder.() -> Unit) {
    storageController.updateInProgressRegistrationData {
      accountData = (accountData ?: AccountData()).newBuilder().apply(updater).build()
    }
  }

  /**
   * @param includePniKeyMaterial Whether to generate PNI key material at all. False for an account with no phone number,
   *   which has no PNI to attach the keys to. See [generatePniKeyMaterial] for the material such a registration sends
   *   without keeping.
   */
  private fun generateKeyMaterial(
    existingAccountEntropyPool: AccountEntropyPool? = null,
    existingAciIdentityKeyPair: IdentityKeyPair? = null,
    existingPniIdentityKeyPair: IdentityKeyPair? = null,
    profileKey: ProfileKey? = null,
    includePniKeyMaterial: Boolean = true
  ): KeyMaterial {
    val accountEntropyPool = existingAccountEntropyPool ?: AccountEntropyPool.generate()
    val aciIdentityKeyPair = existingAciIdentityKeyPair ?: IdentityKeyPair.generate()

    val timestamp = System.currentTimeMillis()

    val aciSignedPreKey = generateSignedPreKey(generatePreKeyId(), timestamp, aciIdentityKeyPair)
    val aciLastResortKyberPreKey = generateKyberPreKey(generatePreKeyId(), timestamp, aciIdentityKeyPair)

    val pniKeyMaterial = if (includePniKeyMaterial) generatePniKeyMaterial(existingPniIdentityKeyPair) else null

    val profileKey = profileKey ?: generateProfileKey()

    return KeyMaterial(
      aciIdentityKeyPair = aciIdentityKeyPair,
      aciSignedPreKey = aciSignedPreKey,
      aciLastResortKyberPreKey = aciLastResortKyberPreKey,
      pni = pniKeyMaterial,
      aciRegistrationId = generateRegistrationId(),
      profileKey = profileKey.serialize(),
      unidentifiedAccessKey = deriveUnidentifiedAccessKey(profileKey),
      servicePassword = generatePassword(),
      accountEntropyPool = accountEntropyPool
    )
  }

  /** A self-consistent set of PNI key material: the pre-keys are signed by the identity key returned alongside them. */
  private fun generatePniKeyMaterial(existingPniIdentityKeyPair: IdentityKeyPair? = null): KeyMaterial.PniKeyMaterial {
    val pniIdentityKeyPair = existingPniIdentityKeyPair ?: IdentityKeyPair.generate()
    val timestamp = System.currentTimeMillis()

    return KeyMaterial.PniKeyMaterial(
      identityKeyPair = pniIdentityKeyPair,
      signedPreKey = generateSignedPreKey(generatePreKeyId(), timestamp, pniIdentityKeyPair),
      lastResortKyberPreKey = generateKyberPreKey(generatePreKeyId(), timestamp, pniIdentityKeyPair),
      registrationId = generateRegistrationId()
    )
  }

  private fun generateSignedPreKey(id: Int, timestamp: Long, identityKeyPair: IdentityKeyPair): SignedPreKeyRecord {
    val keyPair = ECKeyPair.generate()
    val signature = identityKeyPair.privateKey.calculateSignature(keyPair.publicKey.serialize())
    return SignedPreKeyRecord(id, timestamp, keyPair, signature)
  }

  private fun generateKyberPreKey(id: Int, timestamp: Long, identityKeyPair: IdentityKeyPair): KyberPreKeyRecord {
    val kemKeyPair = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
    val signature = identityKeyPair.privateKey.calculateSignature(kemKeyPair.publicKey.serialize())
    return KyberPreKeyRecord(id, timestamp, kemKeyPair, signature)
  }

  private fun generatePreKeyId(): Int {
    return SecureRandom().nextInt(Int.MAX_VALUE - 1) + 1
  }

  private fun generateRegistrationId(): Int {
    return SecureRandom().nextInt(16380) + 1
  }

  private fun generateProfileKey(): ProfileKey {
    val keyBytes = ByteArray(32)
    SecureRandom().nextBytes(keyBytes)
    return ProfileKey(keyBytes)
  }

  private fun generatePassword(): String {
    val passwordBytes = ByteArray(18)
    SecureRandom().nextBytes(passwordBytes)
    return Base64.encodeWithPadding(passwordBytes)
  }

  fun getAccountCapabilities(): AccountAttributes.Capabilities {
    return AccountAttributes.Capabilities(
      storage = true, // True initially -- can turn off later if users opt-out
      versionedExpirationTimer = true,
      attachmentBackfill = true,
      spqr = true,
      usernameChangeSyncMessage = true,
      optionalPhoneNumber = false,
      replyPrivately = true,
      adminRemoveAndDelete = isAdminRemoveAndDeleteCapable
    )
  }

  private fun deriveUnidentifiedAccessKey(profileKey: ProfileKey): ByteArray {
    val nonce = ByteArray(12)
    val input = ByteArray(16)

    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(profileKey.serialize(), "AES"), GCMParameterSpec(128, nonce))

    val ciphertext = cipher.doFinal(input)
    return ciphertext.copyOf(16)
  }
}

/**
 * Result of registering as a linked (secondary) device.
 *
 * @param hasLinkAndSyncBackup Whether the primary provided an ephemeral backup key, meaning the caller should
 *   wait for and apply a link-and-sync message backup before finishing.
 */
data class LinkedDeviceResult(
  val hasLinkAndSyncBackup: Boolean
)

/**
 * Result of successfully registering an account.
 *
 * @param response The raw response from the registration endpoint.
 * @param keyMaterial The key material the account was registered with.
 * @param aci The account identifier from [RegisterAccountResponse.aci], parsed.
 */
data class RegisteredAccountData(
  val response: RegisterAccountResponse,
  val keyMaterial: KeyMaterial,
  val aci: ACI
)
