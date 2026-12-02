/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEmpty
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isTrue
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockkObject
import io.mockk.unmockkObject
import okio.ByteString
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.database.withinTransaction
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.PNI
import org.signal.core.models.recipients.RecipientId
import org.signal.remoteconfig.RemoteConfig
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobs.ContactDeleteJob
import org.thoughtcrime.securesms.jobs.MultiDeviceDeleteContactSyncJob
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.whispersystems.signalservice.api.crypto.EnvelopeMetadata
import org.whispersystems.signalservice.internal.push.Content
import org.whispersystems.signalservice.internal.push.Envelope
import org.whispersystems.signalservice.internal.push.SyncMessage
import java.util.UUID

@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class SyncMessageProcessorTest_deleteContact {

  @get:Rule
  val recipients = RecipientTestRule()

  private val addedJobs = mutableListOf<Job>()

  private lateinit var target: RecipientId
  private lateinit var targetAci: ACI

  @Before
  fun setUp() {
    mockkObject(RemoteConfig)
    every { RemoteConfig.contactDelete } returns true

    every { AppDependencies.jobManager.add(capture(addedJobs)) } just Runs
    every { recipients.signalStore.account.isMultiDevice } returns true

    target = recipients.createRecipient("Target Person")
    targetAci = SignalDatabase.recipients.getRecord(target).aci!!
  }

  @After
  fun tearDown() {
    unmockkObject(RemoteConfig)
  }

  @Test
  fun `a contact is left alone when the flag is off`() {
    every { RemoteConfig.contactDelete } returns false

    process(SyncMessage.DeleteContact(serviceId = targetAci.toByteString()))

    assertThat(SignalDatabase.recipients.getByAci(targetAci).isPresent).isTrue()
    assertThat(SignalDatabase.recipients.isClearedContact(target)).isFalse()
    assertThat(deleteJobRecipients()).isEmpty()
  }

  @Test
  fun `a contact matched by aci is deleted`() {
    recipients.insertIncomingMessage(target)
    val threadId = SignalDatabase.threads.getThreadIdFor(target)!!

    process(SyncMessage.DeleteContact(serviceId = targetAci.toByteString()))

    assertThat(SignalDatabase.recipients.getByAci(targetAci).isPresent).isFalse()
    assertThat(SignalDatabase.recipients.isClearedContact(target)).isTrue()
    assertThat(SignalDatabase.threads.getThreadRecord(threadId)).isNotNull()
    assertThat(deleteJobRecipients()).containsExactlyInAnyOrder(target)
  }

  @Test
  fun `a contact matched by pni is deleted`() {
    val pni = PNI.from(UUID.randomUUID())
    val pniOnly = SignalDatabase.recipients.getOrInsertFromServiceId(pni)

    process(SyncMessage.DeleteContact(serviceId = pni.toByteString()))

    assertThat(SignalDatabase.recipients.isClearedContact(pniOnly)).isTrue()
    assertThat(SignalDatabase.recipients.isClearedContact(target)).isFalse()
    assertThat(deleteJobRecipients()).containsExactlyInAnyOrder(pniOnly)
  }

  @Test
  fun `a service id that matches nobody changes nothing and creates nobody`() {
    val unknownAci = ACI.from(UUID.randomUUID())

    process(SyncMessage.DeleteContact(serviceId = unknownAci.toByteString()))

    assertThat(SignalDatabase.recipients.getByAci(unknownAci).isPresent).isFalse()
    assertThat(SignalDatabase.recipients.isClearedContact(target)).isFalse()
    assertThat(deleteJobRecipients()).isEmpty()
  }

  @Test
  fun `a message with no service id changes nothing`() {
    process(SyncMessage.DeleteContact())

    assertThat(SignalDatabase.recipients.isClearedContact(target)).isFalse()
    assertThat(deleteJobRecipients()).isEmpty()
  }

  @Test
  fun `a message with a malformed service id changes nothing`() {
    process(SyncMessage.DeleteContact(serviceId = ByteString.of(1, 2, 3)))

    assertThat(SignalDatabase.recipients.isClearedContact(target)).isFalse()
    assertThat(deleteJobRecipients()).isEmpty()
  }

  @Test
  fun `a contact we still share a group with is deleted anyway`() {
    recipients.createGroup(target)

    process(SyncMessage.DeleteContact(serviceId = targetAci.toByteString()))

    assertThat(SignalDatabase.recipients.getByAci(targetAci).isPresent).isFalse()
    assertThat(SignalDatabase.recipients.isClearedContact(target)).isTrue()
    assertThat(deleteJobRecipients()).containsExactlyInAnyOrder(target)
  }

  @Test
  fun `our own identifiers delete nothing`() {
    process(SyncMessage.DeleteContact(serviceId = recipients.selfAci.toByteString()))

    assertThat(SignalDatabase.recipients.getByAci(recipients.selfAci).isPresent).isTrue()
    assertThat(deleteJobRecipients()).isEmpty()
  }

  @Test
  fun `the delete is not synced back to linked devices`() {
    process(SyncMessage.DeleteContact(serviceId = targetAci.toByteString()))

    assertThat(addedJobs.filterIsInstance<MultiDeviceDeleteContactSyncJob>()).isEmpty()
  }

  private fun deleteJobRecipients(): List<RecipientId> {
    return addedJobs.filterIsInstance<ContactDeleteJob>().map { it.recipientId }
  }

  private fun process(deleteContact: SyncMessage.DeleteContact) {
    val self = Recipient.resolved(recipients.self)

    SignalDatabase.writableDatabase.withinTransaction {
      SyncMessageProcessor.process(
        context = ApplicationProvider.getApplicationContext(),
        senderRecipient = self,
        threadRecipient = self,
        envelope = Envelope(clientTimestamp = 1000, serverTimestamp = 1000),
        content = Content(syncMessage = SyncMessage(deleteContact = deleteContact)),
        metadata = EnvelopeMetadata(
          sourceServiceId = recipients.selfAci,
          sourceE164 = null,
          sourceDeviceId = 2,
          sealedSender = true,
          groupId = null,
          destinationServiceId = recipients.selfAci,
          ciphertextMessageType = 0
        ),
        earlyMessageCacheEntry = null,
        batchCache = OneTimeBatchCache()
      )
    }
  }
}
