package org.thoughtcrime.securesms.components.settings.app.subscription

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.util.CoreUtilDependencies
import org.signal.network.util.JsonUtil
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.whispersystems.signalservice.internal.push.SubscriptionsConfiguration
import java.util.Currency

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SubscriptionsConfigurationExtensionsKtTest {

  private val testData: String = javaClass.classLoader!!.getResourceAsStream("donations_configuration_test_data.json").bufferedReader().readText()
  private val testSubject = JsonUtil.fromJson(testData, SubscriptionsConfiguration::class.java)

  @Before
  fun setUp() {
    CoreUtilDependencies.init(ApplicationProvider.getApplicationContext(), mockk(relaxed = true), CoreUtilDependencies.BuildInfo(0, 0, false))
  }

  @Test
  fun `Given all methods are available, when I getSubscriptionAmounts, then I expect all currencies`() {
    val subscriptionPrices = testSubject.getSubscriptionAmounts(SubscriptionsConfiguration.SUBSCRIPTION_LEVELS.first(), AllPaymentMethodsAvailability)

    assertEquals(3, subscriptionPrices.size)
    assertTrue(subscriptionPrices.map { it.currency.currencyCode }.containsAll(setOf("JPY", "BIF", "USD")))
  }

  @Test
  fun `Given only PayPal available, when I getSubscriptionAmounts, then I expect BIF and JPY`() {
    val subscriptionPrices = testSubject.getSubscriptionAmounts(SubscriptionsConfiguration.SUBSCRIPTION_LEVELS.first(), PayPalOnly)

    assertEquals(2, subscriptionPrices.size)
    assertTrue(subscriptionPrices.map { it.currency.currencyCode }.containsAll(setOf("JPY", "BIF")))
  }

  @Test
  fun `Given only Card available, when I getSubscriptionAmounts, then I expect BIF and USD`() {
    val subscriptionPrices = testSubject.getSubscriptionAmounts(SubscriptionsConfiguration.SUBSCRIPTION_LEVELS.first(), CardOnly)

    assertEquals(2, subscriptionPrices.size)
    assertTrue(subscriptionPrices.map { it.currency.currencyCode }.containsAll(setOf("USD", "BIF")))
  }

  @Test
  fun `When I getGiftBadges, then I expect exactly 1 badge with the id GIFT`() {
    mockkStatic(AppDependencies::class) {
      every { AppDependencies.application } returns ApplicationProvider.getApplicationContext()

      val giftBadges = testSubject.getGiftBadges()

      assertEquals(1, giftBadges.size)
      assertTrue(giftBadges.first().isGift())
    }
  }

  @Test
  fun `When I getBoostBadges, then I expect exactly 1 badge with the id BOOST`() {
    mockkStatic(AppDependencies::class) {
      every { AppDependencies.application } returns ApplicationProvider.getApplicationContext()

      val boostBadges = testSubject.getBoostBadges()

      assertEquals(1, boostBadges.size)
      assertTrue(boostBadges.first().isBoost())
    }
  }

  @Test
  fun `When I getSubscriptionLevels, then I expect the exact 3 defined subscription levels`() {
    val subscriptionLevels = testSubject.getSubscriptionLevels()

    assertEquals(3, subscriptionLevels.size)
    assertEquals(SubscriptionsConfiguration.SUBSCRIPTION_LEVELS, subscriptionLevels.keys)
    subscriptionLevels.keys.fold(0) { acc, i ->
      assertTrue(acc < i)
      i
    }
  }

  @Test
  fun `Given all methods are available, when I getGiftAmounts, then I expect BIF and JPY and USD`() {
    val giftAmounts = testSubject.getGiftBadgeAmounts(AllPaymentMethodsAvailability)

    assertEquals(3, giftAmounts.size)
    assertNotNull(giftAmounts[Currency.getInstance("BIF")])
    assertNotNull(giftAmounts[Currency.getInstance("JPY")])
    assertNotNull(giftAmounts[Currency.getInstance("USD")])
  }

  @Test
  fun `Given only PayPal available, when I getGiftAmounts, then I expect BIF and JPY`() {
    val giftAmounts = testSubject.getGiftBadgeAmounts(PayPalOnly)

    assertEquals(2, giftAmounts.size)
    assertTrue(giftAmounts.map { it.key.currencyCode }.containsAll(setOf("JPY", "BIF")))
  }

  @Test
  fun `Given only Card available, when I getGiftAmounts, then I expect BIF and USD`() {
    val giftAmounts = testSubject.getGiftBadgeAmounts(CardOnly)

    assertEquals(2, giftAmounts.size)
    assertTrue(giftAmounts.map { it.key.currencyCode }.containsAll(setOf("USD", "BIF")))
  }

  @Test
  fun `Given all methods are available, when I getBoostAmounts, then I expect BIF and JPY and USD`() {
    val boostAmounts = testSubject.getBoostAmounts(AllPaymentMethodsAvailability)

    assertEquals(3, boostAmounts.size)
    assertNotNull(boostAmounts[Currency.getInstance("BIF")])
    assertNotNull(boostAmounts[Currency.getInstance("JPY")])
    assertNotNull(boostAmounts[Currency.getInstance("USD")])
  }

  @Test
  fun `Given only PayPal available, when I getBoostAmounts, then I expect BIF and JPY`() {
    val boostAmounts = testSubject.getBoostAmounts(PayPalOnly)

    assertEquals(2, boostAmounts.size)
    assertTrue(boostAmounts.map { it.key.currencyCode }.containsAll(setOf("JPY", "BIF")))
  }

  @Test
  fun `Given only Card available, when I getBoostAmounts, then I expect BIF and USD`() {
    val boostAmounts = testSubject.getBoostAmounts(CardOnly)

    assertEquals(2, boostAmounts.size)
    assertTrue(boostAmounts.map { it.key.currencyCode }.containsAll(setOf("USD", "BIF")))
  }

  @Test
  fun `Given all methods are available, when I getMinimumDonationAmounts, then I expect BIF and JPY and USD`() {
    val minimumDonationAmounts = testSubject.getMinimumDonationAmounts(AllPaymentMethodsAvailability)

    assertEquals(3, minimumDonationAmounts.size)
    assertNotNull(minimumDonationAmounts[Currency.getInstance("BIF")])
    assertNotNull(minimumDonationAmounts[Currency.getInstance("JPY")])
    assertNotNull(minimumDonationAmounts[Currency.getInstance("USD")])
  }

  @Test
  fun `Given only PayPal available, when I getMinimumDonationAmounts, then I expect BIF and JPY`() {
    val minimumDonationAmounts = testSubject.getMinimumDonationAmounts(PayPalOnly)

    assertEquals(2, minimumDonationAmounts.size)
    assertTrue(minimumDonationAmounts.map { it.key.currencyCode }.containsAll(setOf("JPY", "BIF")))
  }

  @Test
  fun `Given only Card available, when I getMinimumDonationAmounts, then I expect BIF and USD`() {
    val minimumDonationAmounts = testSubject.getMinimumDonationAmounts(CardOnly)

    assertEquals(2, minimumDonationAmounts.size)
    assertTrue(minimumDonationAmounts.map { it.key.currencyCode }.containsAll(setOf("USD", "BIF")))
  }

  @Test
  fun `Given GIFT_LEVEL, When I getBadge, then I expect the gift badge`() {
    mockkStatic(AppDependencies::class) {
      every { AppDependencies.application } returns ApplicationProvider.getApplicationContext()
      val badge = testSubject.getBadge(SubscriptionsConfiguration.GIFT_LEVEL)

      assertTrue(badge.isGift())
    }
  }

  @Test
  fun `Given BOOST_LEVEL, When I getBadge, then I expect the boost badge`() {
    mockkStatic(AppDependencies::class) {
      every { AppDependencies.application } returns ApplicationProvider.getApplicationContext()
      val badge = testSubject.getBadge(SubscriptionsConfiguration.BOOST_LEVEL)

      assertTrue(badge.isBoost())
    }
  }

  @Test
  fun `Given a sub level, When I getBadge, then I expect a sub badge`() {
    mockkStatic(AppDependencies::class) {
      every { AppDependencies.application } returns ApplicationProvider.getApplicationContext()
      val badge = testSubject.getBadge(SubscriptionsConfiguration.SUBSCRIPTION_LEVELS.first())

      assertTrue(badge.isSubscription())
    }
  }

  @Test
  fun `Given I want to pay in USD, when I getAvailablePaymentMethods, then I expect CARD`() {
    val availablePaymentMethods = testSubject.getAvailablePaymentMethods("UsD")

    assertEquals(1, availablePaymentMethods.size)
    assertTrue("CARD" in availablePaymentMethods)
  }

  @Test
  fun `Given I want to pay in BIF, when I getAvailablePaymentMethods, then I expect CARD and PAYPAL`() {
    val availablePaymentMethods = testSubject.getAvailablePaymentMethods("bIF")

    println(testSubject.currencies)
    assertEquals(2, availablePaymentMethods.size)
    assertTrue("CARD" in availablePaymentMethods)
    assertTrue("PAYPAL" in availablePaymentMethods)
  }

  private object AllPaymentMethodsAvailability : PaymentMethodAvailability {
    override fun isPayPalAvailable(): Boolean = true
    override fun isGooglePayOrCreditCardAvailable(): Boolean = true
    override fun isSEPADebitAvailable(): Boolean = false
  }

  private object PayPalOnly : PaymentMethodAvailability {
    override fun isPayPalAvailable(): Boolean = true
    override fun isGooglePayOrCreditCardAvailable(): Boolean = false
    override fun isSEPADebitAvailable(): Boolean = false
  }

  private object CardOnly : PaymentMethodAvailability {
    override fun isPayPalAvailable(): Boolean = false
    override fun isGooglePayOrCreditCardAvailable(): Boolean = true
    override fun isSEPADebitAvailable(): Boolean = false
  }
}
