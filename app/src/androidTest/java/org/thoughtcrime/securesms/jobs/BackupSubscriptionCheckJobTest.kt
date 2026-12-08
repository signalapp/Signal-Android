/*
 * Copyright 2025 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.jobs

import androidx.test.ext.junit.runners.AndroidJUnit4
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import okio.IOException
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.core.util.billing.BillingProduct
import org.signal.core.util.billing.BillingPurchaseResult
import org.signal.core.util.billing.BillingPurchaseState
import org.signal.core.util.billing.BillingResponseCode
import org.signal.core.util.money.FiatMoney
import org.signal.donations.InAppPaymentType
import org.signal.network.NetworkResult
import org.signal.network.exceptions.NonSuccessfulResponseCodeException
import org.signal.network.service.ArchiveError
import org.thoughtcrime.securesms.backup.DeletionState
import org.thoughtcrime.securesms.backup.v2.BackupRepository
import org.thoughtcrime.securesms.backup.v2.MessageBackupTier
import org.thoughtcrime.securesms.components.settings.app.backups.BackupStateObserver
import org.thoughtcrime.securesms.components.settings.app.subscription.RecurringInAppPaymentRepository
import org.thoughtcrime.securesms.database.InAppPaymentTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.InAppPaymentSubscriberRecord
import org.thoughtcrime.securesms.database.model.databaseprotos.InAppPaymentData
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.net.SignalNetwork
import org.thoughtcrime.securesms.testing.Flag
import org.thoughtcrime.securesms.testing.RemoteConfigForTest
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.thoughtcrime.securesms.testing.TestRemoteConfigFlag
import org.whispersystems.signalservice.api.storage.IAPSubscriptionId
import org.whispersystems.signalservice.api.subscriptions.ActiveSubscription
import org.whispersystems.signalservice.api.subscriptions.ActiveSubscription.ChargeFailure
import org.whispersystems.signalservice.api.subscriptions.SubscriberId
import org.whispersystems.signalservice.internal.push.SubscriptionsConfiguration
import org.whispersystems.signalservice.internal.push.WhoAmIResponse
import java.math.BigDecimal
import java.util.Currency
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds

@RemoteConfigForTest(flags = [Flag(TestRemoteConfigFlag.INTERNAL_USER, "true") ])
@RunWith(AndroidJUnit4::class)
class BackupSubscriptionCheckJobTest {

  companion object {
    const val IAP_TOKEN = "test_token"
  }

  @get:Rule
  val harness = SignalActivityRule()

  @Before
  fun setUp() {
    coEvery { AppDependencies.billingApi.getApiAvailability() } returns BillingResponseCode.OK

    coEvery { AppDependencies.billingApi.queryPurchases() } returns BillingPurchaseResult.Success(
      purchaseState = BillingPurchaseState.PURCHASED,
      purchaseToken = "test-token",
      isAcknowledged = true,
      isAutoRenewing = true,
      purchaseTime = System.currentTimeMillis()
    )

    coEvery { AppDependencies.billingApi.queryProduct() } returns BillingProduct(price = FiatMoney(BigDecimal.ONE, Currency.getInstance("USD")))

    SignalStore.backup.backupTier = MessageBackupTier.PAID
    SignalStore.backup.backupExpiredAndDowngraded = false

    mockkObject(RecurringInAppPaymentRepository)
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription()
    )
    every { RecurringInAppPaymentRepository.ensureSubscriberIdSync(any(), any(), any()) } returns Unit

    mockkObject(BackupRepository)
    every { BackupRepository.getBackupTier() } answers { currentTierResult() }

    every { BackupRepository.getBackupTierWithoutDowngrade() } answers { currentTierResult() }

    every { BackupRepository.resetInitializedStateAndAuthCredentials() } returns Unit
    every { BackupRepository.clearAuthCredentials() } returns Unit

    mockkObject(BackupStateObserver)
    every { BackupStateObserver.notifyBackupStateChanged() } returns Unit

    mockkObject(SignalNetwork)
    every { AppDependencies.accountApi.whoAmI() } returns NetworkResult.Success(
      WhoAmIResponse(
        number = "+1234567890"
      )
    )

    insertSubscriber()
  }

  @After
  fun tearDown() {
    unmockkAll()
  }

  @Test
  fun givenDefaultConfiguration_whenIRun_thenIExpectToQueryPurchases() {
    val job = BackupSubscriptionCheckJob.create()
    job.run()

    coVerify {
      AppDependencies.billingApi.queryPurchases()
    }
  }

  @Test
  fun givenUserIsNotRegistered_whenIRun_thenIExpectSuccessAndEarlyExit() {
    SignalStore.account.setRegistered(false)

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertEarlyExit(result)
  }

  @Test
  fun givenIsLinkedDevice_whenIRun_thenIExpectSuccessAndEarlyExit() {
    SignalStore.account.deviceId = 2

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertEarlyExit(result)
  }

  @Test
  fun givenBillingApiNotAvailable_whenIRun_thenIExpectSuccessAndEarlyExit() {
    coEvery { AppDependencies.billingApi.getApiAvailability() } returns BillingResponseCode.BILLING_UNAVAILABLE

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertEarlyExit(result)
  }

  @Test
  fun givenDeletionStateIsNotNone_whenIRun_thenIExpectSuccessAndEarlyExit() {
    DeletionState.entries.filter { it != DeletionState.NONE }.forEach { deletionState ->
      SignalStore.backup.deletionState = deletionState

      val job = BackupSubscriptionCheckJob.create()
      val result = job.run()

      assertEarlyExit(result)
    }
  }

  @Test
  fun givenBackupsAreNotEnabled_whenIRun_thenIExpectSuccessAndEarlyExit() {
    SignalStore.backup.backupTier = null

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertEarlyExit(result)
  }

  @Test
  fun givenPrePendingRecurringTransaction_whenIRun_thenIExpectSuccessAndEarlyExit() {
    insertPrePendingInAppPayment()

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertEarlyExit(result)
  }

  @Test
  fun givenAPendingPayment_whenIRun_thenIExpectSuccessAndEarlyExit() {
    insertPendingInAppPayment()

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isFalse()
  }

  @Test
  fun givenInactiveSubscription_whenIRun_thenIExpectStateMismatchDetected() {
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = false)
    )

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isTrue()
  }

  @Test
  fun givenAnApplicationErrorWhenAccessingTheActiveSubscription_whenIRun_thenIExpectAFailure() {
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.ApplicationError(
      RuntimeException("Application Error")
    )

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isFailure).isTrue()
  }

  @Test
  fun givenANetworkErrorWhenAccessingTheActiveSubscription_whenIRun_thenIExpectAFailure() {
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.NetworkError(
      IOException()
    )

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isFailure).isTrue()
  }

  @Test
  fun givenAStatusCodeErrorWhenAccessingTheActiveSubscription_whenIRun_thenIExpectAMismatch() {
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.StatusCodeError(
      NonSuccessfulResponseCodeException(404)
    )

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isTrue()
  }

  @Test
  fun givenBillingApiReturnsAFailure_whenIRun_thenIExpectSuccessAndEarlyExit() {
    coEvery { AppDependencies.billingApi.queryPurchases() } returns BillingPurchaseResult.BillingUnavailable

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isFalse()
  }

  @Test
  fun givenPastDueSubscription_whenIRun_thenIExpectStateMismatchDetected() {
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(
        isActive = false,
        billingPeriodEndSeconds = System.currentTimeMillis().milliseconds.inWholeSeconds - 1.days.inWholeSeconds,
        status = "past_due"
      )
    )

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isTrue()
  }

  @Test
  fun givenCancelledSubscription_whenIRun_thenIExpectStateMismatchDetected() {
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(
        isActive = false,
        status = "canceled",
        cancelled = true
      )
    )

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isTrue()
  }

  @Test
  fun givenFreeBackupTier_whenIRun_thenIExpectSuccessAndEarlyExit() {
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      ActiveSubscription.EMPTY
    )

    SignalStore.backup.backupTier = MessageBackupTier.FREE

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isFalse()
  }

  @Test
  fun givenActiveSignalSubscriptionWithTokenMismatch_whenIRun_thenIExpectTokenRedemption() {
    mockActivePurchase()
    insertSubscriber("mismatch")

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = true)
    )

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isFalse()
    verify {
      RecurringInAppPaymentRepository.ensureSubscriberIdSync(
        eq(InAppPaymentSubscriberRecord.Type.BACKUP),
        eq(true),
        eq(IAPSubscriptionId.GooglePlayBillingPurchaseToken(purchaseToken = "test_token"))
      )
    }
  }

  @Test
  fun givenActiveSubscriptionAndPurchaseWithoutEntitlement_whenIRun_thenIExpectRedemption() {
    mockActivePurchase()

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = true)
    )

    // Set backup tier to FREE (no paid entitlement)
    SignalStore.backup.backupTier = MessageBackupTier.FREE

    val job = BackupSubscriptionCheckJob.create()

    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isFalse()
    verify {
      RecurringInAppPaymentRepository.ensureSubscriberIdSync(
        eq(InAppPaymentSubscriberRecord.Type.BACKUP),
        eq(false),
        eq(IAPSubscriptionId.GooglePlayBillingPurchaseToken(purchaseToken = "test_token"))
      )
    }
  }

  @Test
  fun givenUnacknowledgedPurchaseAndAppleSubscriber_whenIRun_thenIExpectTokenRedemption() {
    mockUnacknowledgedPurchase()
    insertAppleSubscriber()

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = true)
    )

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isFalse()
    verify {
      RecurringInAppPaymentRepository.ensureSubscriberIdSync(
        eq(InAppPaymentSubscriberRecord.Type.BACKUP),
        eq(true),
        eq(IAPSubscriptionId.GooglePlayBillingPurchaseToken(purchaseToken = IAP_TOKEN))
      )
    }
  }

  @Test
  fun givenRotationThrows_whenIRun_thenIExpectSuccessAndStateMismatchDetected() {
    mockUnacknowledgedPurchase()
    insertAppleSubscriber()

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = true)
    )
    every { RecurringInAppPaymentRepository.ensureSubscriberIdSync(any(), any(), any()) } throws IllegalArgumentException("Rotation failed.")

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isTrue()
  }

  @Test
  fun givenDeferredPurchaseAndAppleSubscriber_whenIRun_thenIExpectNoRedemption() {
    mockDeferredPurchase()
    insertAppleSubscriber()

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = true)
    )

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isTrue()
    verify(exactly = 0) { RecurringInAppPaymentRepository.ensureSubscriberIdSync(any(), any(), any()) }
  }

  @Test
  fun givenUnacknowledgedRedeemedPurchaseMatchingSubscriber_whenIRun_thenIExpectSuccessAndNoMismatch() {
    mockUnacknowledgedPurchase()
    insertRedeemedInAppPayment(insertSubscriber())

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = true)
    )

    SignalStore.backup.backupTier = MessageBackupTier.PAID

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isFalse()
    verify(exactly = 0) { RecurringInAppPaymentRepository.ensureSubscriberIdSync(any(), any(), any()) }
  }

  @Test
  fun givenUnacknowledgedUnredeemedPurchaseMatchingSubscriber_whenIRun_thenIExpectStateMismatchDetected() {
    mockUnacknowledgedPurchase()
    insertSubscriber()

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = true)
    )

    SignalStore.backup.backupTier = MessageBackupTier.PAID

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isTrue()
    verify(exactly = 0) { RecurringInAppPaymentRepository.ensureSubscriberIdSync(any(), any(), any()) }
  }

  @Test
  fun givenUnacknowledgedRedeemedPurchaseMatchingSubscriberWithoutEntitlement_whenIRun_thenIExpectRedemption() {
    mockUnacknowledgedPurchase()
    insertRedeemedInAppPayment(insertSubscriber())

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = true)
    )

    SignalStore.backup.backupTier = MessageBackupTier.FREE

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isFalse()
    verify {
      RecurringInAppPaymentRepository.ensureSubscriberIdSync(
        eq(InAppPaymentSubscriberRecord.Type.BACKUP),
        eq(false),
        eq(IAPSubscriptionId.GooglePlayBillingPurchaseToken(purchaseToken = IAP_TOKEN))
      )
    }
  }

  @Test
  fun givenValidActiveState_whenIRun_thenIExpectSuccessAndNoMismatch() {
    mockActivePurchase()

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = true)
    )

    SignalStore.backup.backupTier = MessageBackupTier.PAID

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isFalse()
  }

  @Test
  fun givenValidInactiveState_whenIRun_thenIExpectSuccessAndNoMismatch() {
    mockInactivePurchase()

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = false)
    )

    // Set up valid inactive state: no paid tier + no active subscription + no active purchase
    SignalStore.backup.backupTier = MessageBackupTier.FREE

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isFalse()
  }

  @Test
  fun givenGooglePlayBillingCanceledWithoutActiveSignalSubscription_whenIRun_thenIExpectValidCancelState() {
    mockCanceledPurchase()

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = false)
    )

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isFalse()
  }

  @Test
  fun givenGooglePlayBillingCanceledWithFailedSignalSubscription_whenIRun_thenIExpectValidCancelState() {
    mockCanceledPurchase()

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = true, status = "past_due", chargeFailure = ChargeFailure("test", "", "", "", ""))
    )

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isFalse()
  }

  @Test
  fun givenInvalidStateConfiguration_whenIRun_thenIExpectStateMismatchDetected() {
    mockActivePurchase()

    // Create invalid state: active purchase but no active subscription, with paid tier
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = false)
    )

    SignalStore.backup.backupTier = MessageBackupTier.PAID

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isTrue()
  }

  @Test
  fun givenActiveSubscriptionWithMismatchedZkCredentials_whenIRun_thenIExpectCredentialRefresh() {
    mockActivePurchase()

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = true)
    )

    // Set up mismatched state: local tier is PAID but ZK tier is FREE
    SignalStore.backup.backupTier = MessageBackupTier.PAID
    every { BackupRepository.getBackupTierWithoutDowngrade() } returns MessageBackupTier.FREE.right()
    every { BackupRepository.resetInitializedStateAndAuthCredentials() } returns Unit

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    verify { BackupRepository.resetInitializedStateAndAuthCredentials() }
    verify { BackupRepository.getBackupTier() }
  }

  @Test
  fun givenActiveSubscriptionWithSyncedZkCredentials_whenIRun_thenIExpectNoCredentialRefresh() {
    mockActivePurchase()

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = true)
    )

    // Set up synced state: both local and ZK tiers are PAID
    SignalStore.backup.backupTier = MessageBackupTier.PAID
    every { BackupRepository.getBackupTierWithoutDowngrade() } returns MessageBackupTier.PAID.right()

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    verify(exactly = 0) { BackupRepository.resetInitializedStateAndAuthCredentials() }
  }

  @Test
  fun givenActiveSubscriptionWithZkCredentialFailure_whenIRun_thenIExpectCredentialRefresh() {
    mockActivePurchase()

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = true)
    )

    SignalStore.backup.backupTier = MessageBackupTier.PAID
    // ZK credential fetch fails, should trigger refresh
    every { BackupRepository.getBackupTierWithoutDowngrade() } returns ArchiveError.NetworkError(IOException("Server error: 500")).left()
    every { BackupRepository.resetInitializedStateAndAuthCredentials() } returns Unit

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    verify { BackupRepository.resetInitializedStateAndAuthCredentials() }
  }

  @Test
  fun givenLapsedPaidTierWithoutActiveSubscription_whenIRun_thenIExpectDowngradeToFree() {
    mockInactivePurchase()

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = false)
    )
    every { BackupRepository.getBackupTierWithoutDowngrade() } returns MessageBackupTier.FREE.right()

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.backupTier).isEqualTo(MessageBackupTier.FREE)
    assertThat(SignalStore.backup.backupExpiredAndDowngraded).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isFalse()
    verify { BackupRepository.clearAuthCredentials() }
    verify(exactly = 0) { BackupRepository.resetInitializedStateAndAuthCredentials() }
  }

  @Test
  fun givenLapsedPaidTierWithoutSubscriberAndBillingApiNotAvailable_whenIRun_thenIExpectDowngradeToFree() {
    coEvery { AppDependencies.billingApi.getApiAvailability() } returns BillingResponseCode.BILLING_UNAVAILABLE

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      ActiveSubscription.EMPTY
    )
    every { BackupRepository.getBackupTierWithoutDowngrade() } returns MessageBackupTier.FREE.right()

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertEarlyExit(result)
    assertThat(SignalStore.backup.backupTier).isEqualTo(MessageBackupTier.FREE)
    assertThat(SignalStore.backup.backupExpiredAndDowngraded).isTrue()
  }

  @Test
  fun givenFreeZkCredentialWithActiveSubscription_whenIRun_thenIExpectNoLapsedDowngrade() {
    mockActivePurchase()

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = true)
    )
    every { BackupRepository.getBackupTierWithoutDowngrade() } returns MessageBackupTier.FREE.right()

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.backupExpiredAndDowngraded).isFalse()
    verify(exactly = 0) { BackupRepository.clearAuthCredentials() }
  }

  @Test
  fun givenFreeZkCredentialAndStatusCodeErrorForSubscription_whenIRun_thenIExpectNoDowngrade() {
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.StatusCodeError(
      NonSuccessfulResponseCodeException(500)
    )
    every { BackupRepository.getBackupTierWithoutDowngrade() } returns MessageBackupTier.FREE.right()

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.backupTier).isEqualTo(MessageBackupTier.PAID)
    assertThat(SignalStore.backup.backupExpiredAndDowngraded).isFalse()
    verify(exactly = 0) { BackupRepository.clearAuthCredentials() }
  }

  @Test
  fun givenFreeZkCredentialAndSubscriptionNotFound_whenIRun_thenIExpectDowngradeToFree() {
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.ApplicationError(
      NonSuccessfulResponseCodeException(404)
    )
    every { BackupRepository.getBackupTierWithoutDowngrade() } returns MessageBackupTier.FREE.right()

    val job = BackupSubscriptionCheckJob.create()
    job.run()

    assertThat(SignalStore.backup.backupTier).isEqualTo(MessageBackupTier.FREE)
    assertThat(SignalStore.backup.backupExpiredAndDowngraded).isTrue()
    verify { BackupRepository.clearAuthCredentials() }
  }

  @Test
  fun givenFreeZkCredentialAndNotFoundStatusCodeForSubscription_whenIRun_thenIExpectDowngradeToFree() {
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.StatusCodeError(
      NonSuccessfulResponseCodeException(404)
    )
    every { BackupRepository.getBackupTierWithoutDowngrade() } returns MessageBackupTier.FREE.right()

    val job = BackupSubscriptionCheckJob.create()
    job.run()

    assertThat(SignalStore.backup.backupTier).isEqualTo(MessageBackupTier.FREE)
    assertThat(SignalStore.backup.backupExpiredAndDowngraded).isTrue()
    verify { BackupRepository.clearAuthCredentials() }
  }

  @Test
  fun givenFreeZkCredentialAndForbiddenSubscriptionLookup_whenIRun_thenIExpectNoDowngrade() {
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.ApplicationError(
      NonSuccessfulResponseCodeException(403)
    )
    every { BackupRepository.getBackupTierWithoutDowngrade() } returns MessageBackupTier.FREE.right()

    val job = BackupSubscriptionCheckJob.create()
    job.run()

    assertThat(SignalStore.backup.backupTier).isEqualTo(MessageBackupTier.PAID)
    assertThat(SignalStore.backup.backupExpiredAndDowngraded).isFalse()
    verify(exactly = 0) { BackupRepository.clearAuthCredentials() }
  }

  @Test
  fun givenStaleFreeZkCredentialWithoutActiveSubscription_whenIRun_thenIExpectNoDowngrade() {
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = false)
    )
    every { BackupRepository.getBackupTierWithoutDowngrade() } returnsMany listOf(MessageBackupTier.FREE.right(), MessageBackupTier.PAID.right())

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.backupTier).isEqualTo(MessageBackupTier.PAID)
    assertThat(SignalStore.backup.backupExpiredAndDowngraded).isFalse()
    verify { BackupRepository.clearAuthCredentials() }
  }

  @Test
  fun givenFreeZkCredentialAndFreshCredentialFailure_whenIRun_thenIExpectNoDowngrade() {
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = false)
    )
    every { BackupRepository.getBackupTierWithoutDowngrade() } returnsMany listOf(
      MessageBackupTier.FREE.right(),
      ArchiveError.NetworkError(IOException("Server error: 500")).left()
    )

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.backupTier).isEqualTo(MessageBackupTier.PAID)
    assertThat(SignalStore.backup.backupExpiredAndDowngraded).isFalse()
  }

  @Test
  fun givenZkCredentialFailureWithoutActiveSubscription_whenIRun_thenIExpectNoDowngradeAndNoCredentialReset() {
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = false)
    )
    every { BackupRepository.getBackupTierWithoutDowngrade() } returns ArchiveError.NetworkError(IOException("Server error: 500")).left()

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.backupTier).isEqualTo(MessageBackupTier.PAID)
    assertThat(SignalStore.backup.backupExpiredAndDowngraded).isFalse()
    verify(exactly = 0) { BackupRepository.clearAuthCredentials() }
    verify(exactly = 0) { BackupRepository.resetInitializedStateAndAuthCredentials() }
  }

  @Test
  fun givenSubscriptionWillCancelAtPeriodEnd_whenIRun_thenIExpectValidCancelState() {
    mockCanceledPurchase()

    // Create subscription that will cancel at period end
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = true, cancelled = true) // cancelled = true means willCancelAtPeriodEnd
    )

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isFalse()
  }

  @Test
  fun givenActiveSubscriptionNotWillCancelAtPeriodEnd_whenIRun_thenIExpectZkSynchronization() {
    mockActivePurchase()

    // Create active subscription that won't cancel at period end
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(isActive = true, cancelled = false)
    )

    SignalStore.backup.backupTier = MessageBackupTier.PAID

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    // Once for the lapsed-tier check, once for ZK synchronization since subscription is active and not canceling
    verify(exactly = 2) { BackupRepository.getBackupTierWithoutDowngrade() }
  }

  @Test
  fun givenSubscriptionWillCancelWithValidEntitlement_whenIRun_thenIExpectBackupStateNotification() {
    mockCanceledPurchase()

    every { AppDependencies.accountApi.whoAmI() } returns NetworkResult.Success(
      WhoAmIResponse(
        number = "+1234567890",
        entitlements = WhoAmIResponse.Entitlements(
          backup = WhoAmIResponse.BackupEntitlement(
            backupLevel = 201,
            expirationSeconds = System.currentTimeMillis() / 1000 + 3600 // 1 hour from now
          )
        )
      )
    )

    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(
      createActiveSubscription(
        isActive = true,
        cancelled = true,
        chargeFailure = ChargeFailure("test", "", "", "", "")
      )
    )

    val job = BackupSubscriptionCheckJob.create()
    val result = job.run()

    assertThat(result.isSuccess).isTrue()
    verify { BackupStateObserver.notifyBackupStateChanged() }
  }

  private fun createActiveSubscription(
    isActive: Boolean = true,
    billingPeriodEndSeconds: Long = 2147472000,
    status: String = "active",
    cancelled: Boolean = false,
    chargeFailure: ChargeFailure? = null
  ): ActiveSubscription {
    return ActiveSubscription(
      ActiveSubscription.Subscription(
        SubscriptionsConfiguration.BACKUPS_LEVEL,
        "USD",
        BigDecimal(42),
        billingPeriodEndSeconds,
        isActive,
        2147472000,
        cancelled,
        status,
        "USA",
        "credit-card",
        false
      ),
      chargeFailure
    )
  }

  private fun insertSubscriber(token: String = IAP_TOKEN): SubscriberId {
    val subscriberId = SubscriberId.generate()

    SignalDatabase.inAppPaymentSubscribers.insertOrReplace(
      InAppPaymentSubscriberRecord(
        type = InAppPaymentSubscriberRecord.Type.BACKUP,
        iapSubscriptionId = IAPSubscriptionId.GooglePlayBillingPurchaseToken(token),
        requiresCancel = false,
        paymentMethodType = InAppPaymentData.PaymentMethodType.GOOGLE_PLAY_BILLING,
        currency = null,
        subscriberId = subscriberId
      )
    )

    return subscriberId
  }

  private fun insertRedeemedInAppPayment(subscriberId: SubscriberId) {
    SignalDatabase.inAppPayments.insert(
      type = InAppPaymentType.RECURRING_BACKUP,
      state = InAppPaymentTable.State.END,
      subscriberId = subscriberId,
      endOfPeriod = null,
      inAppPaymentData = InAppPaymentData(
        redemption = InAppPaymentData.RedemptionState(stage = InAppPaymentData.RedemptionState.Stage.REDEEMED)
      )
    )
  }

  private fun insertAppleSubscriber() {
    SignalDatabase.inAppPaymentSubscribers.insertOrReplace(
      InAppPaymentSubscriberRecord(
        type = InAppPaymentSubscriberRecord.Type.BACKUP,
        iapSubscriptionId = IAPSubscriptionId.AppleIAPOriginalTransactionId(1000L),
        requiresCancel = false,
        paymentMethodType = InAppPaymentData.PaymentMethodType.GOOGLE_PLAY_BILLING,
        currency = null,
        subscriberId = SubscriberId.generate()
      )
    )
  }

  private fun insertPrePendingInAppPayment() {
    SignalDatabase.inAppPayments.insert(
      type = InAppPaymentType.RECURRING_BACKUP,
      state = InAppPaymentTable.State.TRANSACTING,
      subscriberId = null,
      endOfPeriod = null,
      inAppPaymentData = InAppPaymentData()
    )
  }

  private fun insertPendingInAppPayment() {
    SignalDatabase.inAppPayments.insert(
      type = InAppPaymentType.RECURRING_BACKUP,
      state = InAppPaymentTable.State.PENDING,
      subscriberId = null,
      endOfPeriod = null,
      inAppPaymentData = InAppPaymentData()
    )
  }

  private fun assertEarlyExit(result: Job.Result) {
    assertThat(result.isSuccess).isTrue()
    assertThat(SignalStore.backup.subscriptionStateMismatchDetected).isFalse()
    coVerify(atLeast = 0, atMost = 0) {
      AppDependencies.billingApi.queryPurchases()
    }
  }

  private fun mockActivePurchase() {
    coEvery { AppDependencies.billingApi.queryPurchases() } returns BillingPurchaseResult.Success(
      purchaseState = BillingPurchaseState.PURCHASED,
      purchaseToken = IAP_TOKEN,
      isAcknowledged = true,
      purchaseTime = System.currentTimeMillis(),
      isAutoRenewing = true
    )
  }

  private fun mockUnacknowledgedPurchase() {
    coEvery { AppDependencies.billingApi.queryPurchases() } returns BillingPurchaseResult.Success(
      purchaseState = BillingPurchaseState.PURCHASED,
      purchaseToken = IAP_TOKEN,
      isAcknowledged = false,
      purchaseTime = System.currentTimeMillis(),
      isAutoRenewing = true
    )
  }

  private fun mockDeferredPurchase() {
    coEvery { AppDependencies.billingApi.queryPurchases() } returns BillingPurchaseResult.Success(
      purchaseState = BillingPurchaseState.PENDING,
      purchaseToken = IAP_TOKEN,
      isAcknowledged = false,
      purchaseTime = System.currentTimeMillis(),
      isAutoRenewing = true
    )
  }

  private fun mockInactivePurchase() {
    coEvery { AppDependencies.billingApi.queryPurchases() } returns BillingPurchaseResult.None
  }

  private fun mockCanceledPurchase() {
    coEvery { AppDependencies.billingApi.queryPurchases() } returns BillingPurchaseResult.Success(
      purchaseState = BillingPurchaseState.PURCHASED,
      purchaseToken = IAP_TOKEN,
      isAcknowledged = true,
      purchaseTime = System.currentTimeMillis(),
      isAutoRenewing = false // Not auto-renewing means canceled
    )
  }

  private fun currentTierResult(): Either<ArchiveError.CredentialError, MessageBackupTier> {
    return SignalStore.backup.backupTier?.right() ?: ArchiveError.CredentialError.NotFound(NonSuccessfulResponseCodeException(404)).left()
  }
}
