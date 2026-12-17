/*
 * Copyright 2024 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.dependencies

import android.app.Application
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import org.signal.core.util.logging.Log
import org.signal.core.util.orNull
import org.signal.core.util.resettableLazy
import org.signal.libsignal.net.Network
import org.signal.libsignal.zkgroup.receipts.ClientZkReceiptOperations
import org.signal.network.api.AccountApiV2
import org.signal.network.api.ArchiveApiV2
import org.signal.network.api.AttachmentApi
import org.signal.network.api.CallingApi
import org.signal.network.api.CdnApi
import org.signal.network.api.CdsApi
import org.signal.network.api.CertificateApi
import org.signal.network.api.KeysApiV2
import org.signal.network.api.LinkDeviceApi
import org.signal.network.api.MessageApiV2
import org.signal.network.api.PaymentsApi
import org.signal.network.api.ProfileApi
import org.signal.network.api.ProfileApiV2
import org.signal.network.api.ProvisioningApi
import org.signal.network.api.RateLimitChallengeApi
import org.signal.network.api.RegistrationApiV2
import org.signal.network.api.RemoteConfigApi
import org.signal.network.api.SvrBApi
import org.signal.network.api.UsernameApi
import org.signal.network.config.NetworkProxyState
import org.signal.network.config.TrustStore
import org.signal.network.rest.SignalRestClient
import org.signal.network.service.ArchiveService
import org.signal.network.service.CdnService
import org.signal.network.service.MessageService
import org.signal.network.service.ProfileServiceV2
import org.signal.network.service.StorageServiceService
import org.signal.network.service.TwoFactorMethodService
import org.signal.network.service.UsernameService
import org.signal.network.util.Tls12SocketFactory
import org.signal.network.util.TlsProxySocketFactory
import org.thoughtcrime.securesms.crypto.storage.SignalServiceDataStoreImpl
import org.thoughtcrime.securesms.groups.GroupsV2Authorization
import org.thoughtcrime.securesms.groups.GroupsV2AuthorizationMemoryValueCache
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.messages.ConnectionCooldown
import org.thoughtcrime.securesms.messages.IncomingMessageObserver
import org.thoughtcrime.securesms.payments.Payments
import org.thoughtcrime.securesms.push.SignalServiceNetworkAccess
import org.thoughtcrime.securesms.push.SignalServiceTrustStore
import org.whispersystems.signalservice.api.SignalServiceAccountManager
import org.whispersystems.signalservice.api.SignalServiceMessageReceiver
import org.whispersystems.signalservice.api.SignalServiceMessageSender
import org.whispersystems.signalservice.api.account.AccountApi
import org.whispersystems.signalservice.api.donations.DonationsApi
import org.whispersystems.signalservice.api.groupsv2.GroupsV2Operations
import org.whispersystems.signalservice.api.keys.KeysApi
import org.whispersystems.signalservice.api.message.MessageApi
import org.whispersystems.signalservice.api.registration.RegistrationApi
import org.whispersystems.signalservice.api.services.DonationsService
import org.whispersystems.signalservice.api.services.ProfileService
import org.whispersystems.signalservice.api.storage.StorageServiceApi
import org.whispersystems.signalservice.api.websocket.SignalWebSocket
import org.whispersystems.signalservice.api.websocket.WebSocketUnavailableException
import org.whispersystems.signalservice.internal.push.PushServiceSocket
import org.whispersystems.signalservice.internal.util.BlacklistingTrustManager
import org.whispersystems.signalservice.internal.util.Util
import java.security.KeyManagementException
import java.security.NoSuchAlgorithmException
import java.util.function.Supplier
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * A subset of [AppDependencies] that relies on the network. We bundle them together because when the network
 * needs to get reset, we just throw out the whole thing and recreate it.
 */
class NetworkDependenciesModule(
  private val application: Application,
  private val provider: AppDependencies.Provider,
  private val authWebSocket: SignalWebSocket.AuthenticatedWebSocket,
  private val unauthWebSocket: SignalWebSocket.UnauthenticatedWebSocket,
  private val libsignalNetworkSupplier: Supplier<Network>
) {

  companion object {
    private val TAG = "NetworkDependencies"
  }

  val signalServiceNetworkAccess: SignalServiceNetworkAccess by lazy {
    provider.provideSignalServiceNetworkAccess()
  }

  private val _protocolStore = resettableLazy {
    provider.provideProtocolStore()
  }
  val protocolStore: SignalServiceDataStoreImpl by _protocolStore

  private val _signalServiceMessageSender = resettableLazy {
    provider.provideSignalServiceMessageSender(protocolStore, pushServiceSocket, messageApi, keysApi, cdnService)
  }
  val signalServiceMessageSender: SignalServiceMessageSender by _signalServiceMessageSender

  val messageApiV2: MessageApiV2 by lazy { provider.provideMessageApiV2(authWebSocket, unauthWebSocket) }

  val keysApiV2: KeysApiV2 by lazy { provider.provideKeysApiV2(authWebSocket, unauthWebSocket) }

  val messageService: MessageService by lazy { provider.provideMessageService(protocolStore, messageApiV2, keysApiV2) }

  val incomingMessageObserver: IncomingMessageObserver by lazy {
    provider.provideIncomingMessageObserver(authWebSocket, unauthWebSocket)
  }

  val pushServiceSocket: PushServiceSocket by lazy {
    provider.providePushServiceSocket(signalServiceNetworkAccess.getConfiguration(), signalServiceNetworkAccess.uncensoredConfiguration, ::preferDirectRoute, groupsV2Operations)
  }

  private val _signalRestClient = lazy {
    provider.provideSignalRestClient(signalServiceNetworkAccess.getConfiguration(), signalServiceNetworkAccess.uncensoredConfiguration, ::preferDirectRoute)
  }
  val signalRestClient: SignalRestClient by _signalRestClient

  /**
   * Whether CDN and storage requests should go direct even with censorship circumvention enabled. A direct chat connection
   * is a strong hint that the other services are reachable directly too, unless a direct request recently failed.
   */
  private fun preferDirectRoute(): Boolean {
    return (authWebSocket.isConnectedDirectly || unauthWebSocket.isConnectedDirectly) &&
      !signalServiceNetworkAccess.hasRecentDirectTransportFailure()
  }

  val signalServiceAccountManager: SignalServiceAccountManager by lazy {
    provider.provideSignalServiceAccountManager(authWebSocket, accountApi, pushServiceSocket, cdnService, groupsV2Operations)
  }

  val networkProxyState: NetworkProxyState = NetworkProxyState()

  val groupsV2Authorization: GroupsV2Authorization by lazy {
    val authCache: GroupsV2Authorization.ValueCache = GroupsV2AuthorizationMemoryValueCache(SignalStore.groupsV2AciAuthorizationCache)
    GroupsV2Authorization(signalServiceAccountManager.groupsV2Api, authCache)
  }

  val groupsV2Operations: GroupsV2Operations by lazy {
    provider.provideGroupsV2Operations(signalServiceNetworkAccess.getConfiguration())
  }

  val clientZkReceiptOperations: ClientZkReceiptOperations by lazy {
    provider.provideClientZkReceiptOperations(signalServiceNetworkAccess.getConfiguration())
  }

  val signalServiceMessageReceiver: SignalServiceMessageReceiver by lazy {
    provider.provideSignalServiceMessageReceiver(pushServiceSocket)
  }

  val payments: Payments by lazy {
    provider.providePayments(paymentsApi)
  }

  val profileService: ProfileService by lazy {
    provider.provideProfileService(groupsV2Operations.profileOperations, authWebSocket, unauthWebSocket)
  }

  val donationsService: DonationsService by lazy {
    provider.provideDonationsService(donationsApi)
  }

  val archiveApiV2: ArchiveApiV2 by lazy { provider.provideArchiveApiV2(authWebSocket, unauthWebSocket, signalServiceNetworkAccess.getConfiguration()) }

  val archiveService: ArchiveService by lazy { provider.provideArchiveService(archiveApiV2) }

  val keysApi: KeysApi by lazy {
    provider.provideKeysApi(authWebSocket, unauthWebSocket)
  }

  val attachmentApi: AttachmentApi by lazy {
    provider.provideAttachmentApi(authWebSocket)
  }

  val cdnApi: CdnApi by lazy { provider.provideCdnApi(signalRestClient) }

  val cdnService: CdnService by lazy { provider.provideCdnService(cdnApi, attachmentApi) }

  val linkDeviceApi: LinkDeviceApi by lazy {
    provider.provideLinkDeviceApi(authWebSocket)
  }

  val registrationApi: RegistrationApi by lazy {
    provider.provideRegistrationApi(pushServiceSocket)
  }

  val registrationApiV2: RegistrationApiV2 by lazy { provider.provideRegistrationApiV2(signalRestClient) }

  val storageServiceApi: StorageServiceApi by lazy {
    provider.provideStorageServiceApi(authWebSocket, pushServiceSocket)
  }

  val storageService: StorageServiceService by lazy { provider.provideStorageService(storageServiceApi) }

  val accountApi: AccountApi by lazy {
    provider.provideAccountApi(authWebSocket)
  }

  val accountApiV2: AccountApiV2 by lazy {
    provider.provideAccountApiV2(authWebSocket)
  }

  val usernameService: UsernameService by lazy { provider.provideUsernameService(accountApiV2) }

  val profileApiV2: ProfileApiV2 by lazy { provider.provideProfileApiV2(authWebSocket, unauthWebSocket, signalServiceNetworkAccess.getConfiguration()) }

  val profileServiceV2: ProfileServiceV2 by lazy { provider.provideProfileServiceV2(profileApiV2, cdnApi) }

  val twoFactorMethodService: TwoFactorMethodService by lazy { provider.provideTwoFactorMethodService(accountApiV2) }

  val usernameApi: UsernameApi by lazy {
    provider.provideUsernameApi(unauthWebSocket)
  }

  val callingApi: CallingApi by lazy {
    provider.provideCallingApi(authWebSocket, unauthWebSocket, pushServiceSocket)
  }

  val paymentsApi: PaymentsApi by lazy {
    provider.providePaymentsApi(authWebSocket)
  }

  val cdsApi: CdsApi by lazy {
    provider.provideCdsApi(authWebSocket)
  }

  val rateLimitChallengeApi: RateLimitChallengeApi by lazy {
    provider.provideRateLimitChallengeApi(authWebSocket)
  }

  val messageApi: MessageApi by lazy {
    provider.provideMessageApi(authWebSocket, unauthWebSocket)
  }

  val provisioningApi: ProvisioningApi by lazy {
    provider.provideProvisioningApi(authWebSocket, unauthWebSocket)
  }

  val certificateApi: CertificateApi by lazy {
    provider.provideCertificateApi(authWebSocket)
  }

  val profileApi: ProfileApi by lazy {
    provider.provideProfileApi(authWebSocket, unauthWebSocket, cdnApi, groupsV2Operations.profileOperations)
  }

  val remoteConfigApi: RemoteConfigApi by lazy {
    provider.provideRemoteConfigApi(authWebSocket)
  }

  val donationsApi: DonationsApi by lazy {
    provider.provideDonationsApi(authWebSocket, unauthWebSocket)
  }

  val svrBApi: SvrBApi by lazy {
    provider.provideSvrBApi(libsignalNetworkSupplier.get())
  }

  val keyTransparencyApi: KeyTransparencyApi by lazy {
    provider.provideKeyTransparencyApi(unauthWebSocket)
  }

  val okHttpClient: OkHttpClient by lazy {
    provider.provideOkHttpClient()
  }

  val signalOkHttpClient: OkHttpClient by lazy {
    try {
      val baseClient = okHttpClient
      val sslContext = SSLContext.getInstance("TLS")
      val trustStore: TrustStore = SignalServiceTrustStore(application)
      val trustManagers = BlacklistingTrustManager.createFor(trustStore)

      sslContext.init(null, trustManagers, null)

      val builder = baseClient.newBuilder()
        .sslSocketFactory(Tls12SocketFactory(sslContext.socketFactory), trustManagers[0] as X509TrustManager)
        .connectionSpecs(Util.immutableList(ConnectionSpec.RESTRICTED_TLS))

      val proxy = signalServiceNetworkAccess.getConfiguration().signalProxy.orNull()
      if (proxy != null) {
        builder.socketFactory(TlsProxySocketFactory(proxy.host, proxy.port, signalServiceNetworkAccess.getConfiguration().dns))
      }

      builder.build()
    } catch (e: NoSuchAlgorithmException) {
      throw AssertionError(e)
    } catch (e: KeyManagementException) {
      throw AssertionError(e)
    }
  }

  fun closeConnections() {
    Log.i(TAG, "Closing connections.")
    incomingMessageObserver.terminate()
    if (_signalServiceMessageSender.isInitialized()) {
      signalServiceMessageSender.cancelInFlightRequests()
    }
    if (_signalRestClient.isInitialized()) {
      signalRestClient.cancelInFlightRequests()
    }
    unauthWebSocket.disconnect()
  }

  fun openConnections() {
    val cooldown = ConnectionCooldown.deferConnectionStart(application)
    if (cooldown.isPositive()) {
      Log.w(TAG, "Not starting auth websocket during connection cooldown ($cooldown left)")
    } else {
      try {
        authWebSocket.connect()
      } catch (e: WebSocketUnavailableException) {
        Log.w(TAG, "Not allowed to start auth websocket", e)
      }
    }

    try {
      unauthWebSocket.connect()
    } catch (e: WebSocketUnavailableException) {
      Log.w(TAG, "Not allowed to start unauth websocket", e)
    }

    incomingMessageObserver
  }

  fun resetProtocolStores() {
    _protocolStore.reset()
    _signalServiceMessageSender.reset()
  }
}
