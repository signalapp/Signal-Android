/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import io.mockk.every
import io.mockk.mockk
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.recipients.RecipientId
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.thoughtcrime.securesms.crypto.storage.SignalBaseIdentityKeyStore
import org.thoughtcrime.securesms.crypto.storage.SignalIdentityKeyStore
import org.thoughtcrime.securesms.database.IdentityTable.VerifiedStatus
import org.thoughtcrime.securesms.database.PendingPniSignatureMessageTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.RecipientIds
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.whispersystems.signalservice.api.messages.SendMessageResult
import java.util.UUID

@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class IncomingMessageObserverTest_rollbackCaches {

  companion object {
    private const val SENT_TIMESTAMP = 1000L
  }

  @get:Rule
  val recipients = RecipientTestRule()

  private val aci = ACI.from(UUID.randomUUID())

  @Test
  fun `recipient and thread created in a rolled back transaction are not returned from the caches`() {
    assertFailure {
      IncomingMessageObserver.runInTransactionOrClearCaches {
        createRecipientAndThread()
        throw IllegalStateException()
      }
    }

    val recipientId = RecipientIds.from(aci)

    assertThat(SignalDatabase.recipients.getByAci(aci).orElse(null)).isEqualTo(recipientId)
    assertThat(SignalDatabase.threads.getThreadIdFor(recipientId)).isNull()
  }

  @Test
  fun `recipient resolved in a rolled back transaction is not returned for a new recipient that reuses its id`() {
    var rolledBackId: RecipientId? = null
    runCatching {
      IncomingMessageObserver.runInTransactionOrClearCaches {
        rolledBackId = RecipientIds.from(aci)
        Recipient.resolved(rolledBackId!!)
        throw IllegalStateException()
      }
    }

    val otherAci = ACI.from(UUID.randomUUID())
    val otherId = RecipientIds.from(otherAci)

    assertThat(otherId).isEqualTo(rolledBackId)
    assertThat(Recipient.resolved(otherId).requireAci()).isEqualTo(otherAci)
  }

  @Test
  fun `recipient and thread created in a committed transaction are kept`() {
    var threadId: Long? = null
    val committed = IncomingMessageObserver.runInTransactionOrClearCaches {
      threadId = createRecipientAndThread()
    }

    val recipientId = RecipientIds.from(aci)

    assertThat(committed).isTrue()
    assertThat(SignalDatabase.recipients.getByAci(aci).orElse(null)).isEqualTo(recipientId)
    assertThat(threadId).isNotNull()
    assertThat(SignalDatabase.threads.getThreadIdFor(recipientId)).isEqualTo(threadId)
  }

  @Test
  fun `pending PNI signature acknowledged in a rolled back transaction is cleared by a later receipt`() {
    val recipientId = recipients.createRecipient("Contact")
    SignalDatabase.pendingPniSignatureMessages.insertIfNecessary(recipientId, SENT_TIMESTAMP, successfulSend(deviceId = 1))

    runCatching {
      IncomingMessageObserver.runInTransactionOrClearCaches {
        SignalDatabase.pendingPniSignatureMessages.acknowledgeReceipts(recipientId, listOf(SENT_TIMESTAMP), 1)
        throw IllegalStateException()
      }
    }

    SignalDatabase.pendingPniSignatureMessages.acknowledgeReceipts(recipientId, listOf(SENT_TIMESTAMP), 1)

    assertThat(pendingPniSignatureCount()).isEqualTo(0)
  }

  @Test
  fun `identity key saved in a rolled back transaction is not returned from the cache`() {
    val identityStore = SignalIdentityKeyStore(SignalBaseIdentityKeyStore(ApplicationProvider.getApplicationContext())) { IdentityKeyPair.generate() }
    every { AppDependencies.protocolStore.aci().identities() } returns identityStore

    val recipientId = recipients.createRecipient("Contact")
    val serviceId = Recipient.resolved(recipientId).requireServiceId()
    val address = SignalProtocolAddress(serviceId.toString(), 1)
    val committedKey = IdentityKeyPair.generate().publicKey
    val rolledBackKey = IdentityKeyPair.generate().publicKey

    identityStore.saveIdentityWithoutSideEffects(recipientId, serviceId, committedKey, VerifiedStatus.DEFAULT, true, 0, true)

    runCatching {
      IncomingMessageObserver.runInTransactionOrClearCaches {
        identityStore.saveIdentityWithoutSideEffects(recipientId, serviceId, rolledBackKey, VerifiedStatus.DEFAULT, false, 0, true)
        throw IllegalStateException()
      }
    }

    assertThat(identityStore.getIdentity(address)).isEqualTo(committedKey)
  }

  private fun successfulSend(deviceId: Int): SendMessageResult {
    return mockk {
      every { isSuccess } returns true
      every { success.devices } returns listOf(deviceId)
    }
  }

  private fun pendingPniSignatureCount(): Int {
    return recipients.signalDatabase.readableDatabase.rawQuery("SELECT COUNT(*) FROM ${PendingPniSignatureMessageTable.TABLE_NAME}", null).use {
      it.moveToFirst()
      it.getInt(0)
    }
  }

  private fun createRecipientAndThread(): Long {
    val recipientId = RecipientIds.from(aci)
    val threadId = SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(recipientId))
    SignalDatabase.threads.getThreadIdFor(recipientId)
    return threadId
  }
}
