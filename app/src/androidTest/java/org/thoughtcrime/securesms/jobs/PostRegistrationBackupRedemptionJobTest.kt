/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.jobs

import androidx.test.ext.junit.runners.AndroidJUnit4
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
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
import org.signal.network.NetworkResult
import org.thoughtcrime.securesms.backup.v2.MessageBackupTier
import org.thoughtcrime.securesms.components.settings.app.subscription.RecurringInAppPaymentRepository
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.InAppPaymentSubscriberRecord
import org.thoughtcrime.securesms.database.model.databaseprotos.InAppPaymentData
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobmanager.JobManager
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.whispersystems.signalservice.api.storage.IAPSubscriptionId
import org.whispersystems.signalservice.api.subscriptions.ActiveSubscription
import org.whispersystems.signalservice.api.subscriptions.SubscriberId
import org.whispersystems.signalservice.internal.push.SubscriptionsConfiguration
import java.io.IOException
import java.math.BigDecimal
import java.util.Currency

@RunWith(AndroidJUnit4::class)
class PostRegistrationBackupRedemptionJobTest {

  @get:Rule
  val harness = SignalActivityRule()

  @Before
  fun setUp() {
    coEvery { AppDependencies.billingApi.getApiAvailability() } returns BillingResponseCode.OK
    coEvery { AppDependencies.billingApi.queryPurchases() } returns BillingPurchaseResult.None
    coEvery { AppDependencies.billingApi.queryProduct() } returns BillingProduct(price = FiatMoney(BigDecimal.ONE, Currency.getInstance("USD")))

    SignalStore.backup.backupTier = MessageBackupTier.PAID

    mockkObject(RecurringInAppPaymentRepository)
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(ActiveSubscription.EMPTY)

    mockkObject(InAppPaymentPurchaseTokenJob.Companion)
    every { InAppPaymentPurchaseTokenJob.createJobChain(any()) } returns mockk<JobManager.Chain>(relaxed = true)

    SignalDatabase.inAppPaymentSubscribers.insertOrReplace(
      InAppPaymentSubscriberRecord(
        type = InAppPaymentSubscriberRecord.Type.BACKUP,
        iapSubscriptionId = IAPSubscriptionId.GooglePlayBillingPurchaseToken("test_token"),
        requiresCancel = false,
        paymentMethodType = InAppPaymentData.PaymentMethodType.GOOGLE_PLAY_BILLING,
        currency = null,
        subscriberId = SubscriberId.generate()
      )
    )
  }

  @After
  fun tearDown() {
    unmockkAll()
  }

  @Test
  fun givenNoPurchaseAndInactiveSubscription_whenIRun_thenIExpectNoPendingPayment() {
    val result = PostRegistrationBackupRedemptionJob().run()

    assertThat(result.isSuccess).isTrue()
    assertNoRedemption()
  }

  @Test
  fun givenNoPurchaseAndActiveSubscription_whenIRun_thenIExpectNoPendingPayment() {
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.Success(createActiveSubscription())

    val result = PostRegistrationBackupRedemptionJob().run()

    assertThat(result.isSuccess).isTrue()
    assertNoRedemption()
  }

  @Test
  fun givenNoPurchaseAndSubscriptionLookupFailure_whenIRun_thenIExpectNoPendingPayment() {
    every { RecurringInAppPaymentRepository.getActiveSubscriptionSync(InAppPaymentSubscriberRecord.Type.BACKUP) } returns NetworkResult.NetworkError(IOException())

    val result = PostRegistrationBackupRedemptionJob().run()

    assertThat(result.isSuccess).isTrue()
    assertNoRedemption()
  }

  @Test
  fun givenPurchase_whenIRun_thenIExpectPendingPayment() {
    mockPurchase()

    val result = PostRegistrationBackupRedemptionJob().run()

    assertThat(result.isSuccess).isTrue()
    assertRedemption()
  }

  @Test
  fun givenBillingQueryError_whenIRun_thenIExpectPendingPayment() {
    coEvery { AppDependencies.billingApi.queryPurchases() } returns BillingPurchaseResult.NetworkError

    val result = PostRegistrationBackupRedemptionJob().run()

    assertThat(result.isSuccess).isTrue()
    assertRedemption()
  }

  @Test
  fun givenBillingApiUnavailable_whenIRun_thenIExpectPendingPayment() {
    coEvery { AppDependencies.billingApi.getApiAvailability() } returns BillingResponseCode.BILLING_UNAVAILABLE

    val result = PostRegistrationBackupRedemptionJob().run()

    assertThat(result.isSuccess).isTrue()
    assertRedemption()
  }

  @Test
  fun givenFreeTier_whenIRun_thenIExpectNoPendingPayment() {
    mockPurchase()
    SignalStore.backup.backupTier = MessageBackupTier.FREE

    val result = PostRegistrationBackupRedemptionJob().run()

    assertThat(result.isSuccess).isTrue()
    assertNoRedemption()
  }

  private fun assertRedemption() {
    assertThat(SignalDatabase.inAppPayments.hasPendingBackupRedemption()).isTrue()
    verify(exactly = 1) { InAppPaymentPurchaseTokenJob.createJobChain(any()) }
  }

  private fun assertNoRedemption() {
    assertThat(SignalDatabase.inAppPayments.hasPendingBackupRedemption()).isFalse()
    verify(exactly = 0) { InAppPaymentPurchaseTokenJob.createJobChain(any()) }
  }

  private fun mockPurchase() {
    coEvery { AppDependencies.billingApi.queryPurchases() } returns BillingPurchaseResult.Success(
      purchaseState = BillingPurchaseState.PURCHASED,
      purchaseToken = "test_token",
      isAcknowledged = true,
      purchaseTime = System.currentTimeMillis(),
      isAutoRenewing = true
    )
  }

  private fun createActiveSubscription(): ActiveSubscription {
    return ActiveSubscription(
      ActiveSubscription.Subscription(
        SubscriptionsConfiguration.BACKUPS_LEVEL,
        "USD",
        BigDecimal(42),
        2147472000,
        true,
        2147472000,
        false,
        "active",
        "USA",
        "credit-card",
        false
      ),
      null
    )
  }
}
