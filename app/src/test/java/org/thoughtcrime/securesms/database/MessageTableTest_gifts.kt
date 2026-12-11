package org.thoughtcrime.securesms.database

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.database.model.databaseprotos.GiftBadge
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.TestRecipients
import org.thoughtcrime.securesms.testutil.RecipientTestRule

@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class MessageTableTest_gifts {

  @get:Rule
  val recipientTestRule = RecipientTestRule()

  private lateinit var messages: MessageTable

  private lateinit var recipients: List<RecipientId>

  @Before
  fun setUp() {
    messages = SignalDatabase.messages

    recipients = (0 until 5).map { TestRecipients.insertRegistered() }
  }

  @Test
  fun givenNoSentGifts_whenISetOutgoingGiftsRevealed_thenIExpectEmptyList() {
    val result = messages.setOutgoingGiftsRevealed(listOf(1))

    assertTrue(result.isEmpty())
  }

  @Test
  fun givenSentGift_whenISetOutgoingGiftsRevealed_thenIExpectNonEmptyListContainingThatGift() {
    val messageId = MessageTestHelper.insert(
      recipient = Recipient.resolved(recipients[0]),
      sentTimeMillis = 1,
      giftBadge = GiftBadge()
    )

    val result = messages.setOutgoingGiftsRevealed(listOf(messageId))

    assertTrue(result.isNotEmpty())
    assertEquals(messageId, result.first().messageId.id)
  }

  @Test
  fun givenViewedSentGift_whenISetOutgoingGiftsRevealed_thenIExpectEmptyList() {
    val messageId = MessageTestHelper.insert(
      recipient = Recipient.resolved(recipients[0]),
      sentTimeMillis = 1,
      giftBadge = GiftBadge()
    )
    messages.setOutgoingGiftsRevealed(listOf(messageId))

    val result = messages.setOutgoingGiftsRevealed(listOf(messageId))

    assertTrue(result.isEmpty())
  }

  @Test
  fun givenMultipleSentGift_whenISetOutgoingGiftsRevealedForOne_thenIExpectNonEmptyListContainingThatGift() {
    val messageId = MessageTestHelper.insert(
      recipient = Recipient.resolved(recipients[0]),
      sentTimeMillis = 1,
      giftBadge = GiftBadge()
    )

    MessageTestHelper.insert(
      recipient = Recipient.resolved(recipients[0]),
      sentTimeMillis = 2,
      giftBadge = GiftBadge()
    )

    val result = messages.setOutgoingGiftsRevealed(listOf(messageId))

    assertEquals(1, result.size)
    assertEquals(messageId, result.first().messageId.id)
  }

  @Test
  fun givenMultipleSentGift_whenISetOutgoingGiftsRevealedForBoth_thenIExpectNonEmptyListContainingThoseGifts() {
    val messageId = MessageTestHelper.insert(
      recipient = Recipient.resolved(recipients[0]),
      sentTimeMillis = 1,
      giftBadge = GiftBadge()
    )

    val messageId2 = MessageTestHelper.insert(
      recipient = Recipient.resolved(recipients[0]),
      sentTimeMillis = 2,
      giftBadge = GiftBadge()
    )

    val result = messages.setOutgoingGiftsRevealed(listOf(messageId, messageId2))

    assertEquals(listOf(messageId, messageId2), result.map { it.messageId.id })
  }

  @Test
  fun givenMultipleSentGiftAndNonGift_whenISetOutgoingGiftsRevealedForBothGifts_thenIExpectNonEmptyListContainingJustThoseGifts() {
    val messageId = MessageTestHelper.insert(
      recipient = Recipient.resolved(recipients[0]),
      sentTimeMillis = 1,
      giftBadge = GiftBadge()
    )

    val messageId2 = MessageTestHelper.insert(
      recipient = Recipient.resolved(recipients[0]),
      sentTimeMillis = 2,
      giftBadge = GiftBadge()
    )

    MessageTestHelper.insert(
      recipient = Recipient.resolved(recipients[0]),
      sentTimeMillis = 3,
      giftBadge = null
    )

    val result = messages.setOutgoingGiftsRevealed(listOf(messageId, messageId2))

    assertEquals(listOf(messageId, messageId2), result.map { it.messageId.id })
  }

  @Test
  fun givenMultipleSentGiftAndNonGift_whenISetOutgoingGiftsRevealedForAllThree_thenIExpectNonEmptyListContainingJustThoseGifts() {
    val messageId = MessageTestHelper.insert(
      recipient = Recipient.resolved(recipients[0]),
      sentTimeMillis = 1,
      giftBadge = GiftBadge()
    )

    val messageId2 = MessageTestHelper.insert(
      recipient = Recipient.resolved(recipients[0]),
      sentTimeMillis = 2,
      giftBadge = GiftBadge()
    )

    val messageId3 = MessageTestHelper.insert(
      recipient = Recipient.resolved(recipients[0]),
      sentTimeMillis = 3,
      giftBadge = null
    )

    val result = messages.setOutgoingGiftsRevealed(listOf(messageId, messageId2, messageId3))

    assertEquals(listOf(messageId, messageId2), result.map { it.messageId.id })
  }

  @Test
  fun givenMultipleSentGiftAndNonGift_whenISetOutgoingGiftsRevealedForNonGift_thenIExpectEmptyList() {
    MessageTestHelper.insert(
      recipient = Recipient.resolved(recipients[0]),
      sentTimeMillis = 1,
      giftBadge = GiftBadge()
    )

    MessageTestHelper.insert(
      recipient = Recipient.resolved(recipients[0]),
      sentTimeMillis = 2,
      giftBadge = GiftBadge()
    )

    val messageId3 = MessageTestHelper.insert(
      recipient = Recipient.resolved(recipients[0]),
      sentTimeMillis = 3,
      giftBadge = null
    )

    val result = messages.setOutgoingGiftsRevealed(listOf(messageId3))

    assertTrue(result.isEmpty())
  }
}
