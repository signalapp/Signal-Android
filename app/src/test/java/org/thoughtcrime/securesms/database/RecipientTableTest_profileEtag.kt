/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import android.app.Application
import assertk.assertThat
import assertk.assertions.containsOnly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import okio.ByteString.Companion.toByteString
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.signal.libsignal.zkgroup.profiles.ProfileKey
import org.thoughtcrime.securesms.database.RecipientTable.SealedSenderAccessMode
import org.thoughtcrime.securesms.storage.StorageRecordUpdate
import org.thoughtcrime.securesms.storage.StorageSyncModels
import org.thoughtcrime.securesms.testutil.RecipientTestRule
import org.whispersystems.signalservice.api.storage.SignalContactRecord
import org.whispersystems.signalservice.api.storage.toSignalContactRecord
import org.whispersystems.signalservice.internal.storage.protos.ContactRecord
import kotlin.random.Random

@Suppress("ClassName")
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class RecipientTableTest_profileEtag {

  companion object {
    private val ETAG = byteArrayOf(1, 2, 3)
  }

  @get:Rule
  val recipients = RecipientTestRule()

  @Test
  fun `recipients without an etag are omitted`() {
    val alice = recipients.createRecipient("Alice")
    val bob = recipients.createRecipient("Bob")
    SignalDatabase.recipients.setProfileEtag(alice, profileKey(alice), ETAG)

    val etags = SignalDatabase.recipients.getProfileEtags(listOf(alice, bob))

    assertThat(etags.keys).containsOnly(alice)
    assertThat(etags[alice]).isNotNull().isEqualTo(ETAG)
  }

  @Test
  fun `an etag is not stored when the profile key is no longer current`() {
    val alice = recipients.createRecipient("Alice")

    SignalDatabase.recipients.setProfileEtag(alice, ProfileKey(Random.nextBytes(32)), ETAG)

    assertThat(SignalDatabase.recipients.getProfileEtags(listOf(alice))).isEmpty()
  }

  @Test
  fun `a null etag clears the stored one`() {
    val alice = recipients.createRecipient("Alice")
    SignalDatabase.recipients.setProfileEtag(alice, profileKey(alice), ETAG)

    SignalDatabase.recipients.setProfileEtag(alice, profileKey(alice), null)

    assertThat(SignalDatabase.recipients.getProfileEtags(listOf(alice))).isEmpty()
  }

  @Test
  fun `changing the profile key clears the etag`() {
    val alice = recipients.createRecipient("Alice")
    SignalDatabase.recipients.setProfileEtag(alice, profileKey(alice), ETAG)

    SignalDatabase.recipients.setProfileKey(alice, ProfileKey(Random.nextBytes(32)))

    assertThat(SignalDatabase.recipients.getProfileEtags(listOf(alice))).isEmpty()
  }

  @Test
  fun `clearing the profile key data clears the etag`() {
    val alice = recipients.createRecipient("Alice")
    SignalDatabase.recipients.setProfileEtag(alice, profileKey(alice), ETAG)

    SignalDatabase.recipients.clearProfileKeyData(alice)

    assertThat(SignalDatabase.recipients.getProfileEtags(listOf(alice))).isEmpty()
  }

  @Test
  fun `moving to a disabled sealed sender mode clears the etag`() {
    val alice = recipients.createRecipient("Alice")
    SignalDatabase.recipients.setSealedSenderAccessMode(alice, SealedSenderAccessMode.ENABLED)
    SignalDatabase.recipients.setProfileEtag(alice, profileKey(alice), ETAG)

    SignalDatabase.recipients.setSealedSenderAccessMode(alice, SealedSenderAccessMode.DISABLED)

    assertThat(SignalDatabase.recipients.getProfileEtags(listOf(alice))).isEmpty()
  }

  @Test
  fun `an already disabled sealed sender mode leaves the etag alone`() {
    val alice = recipients.createRecipient("Alice")
    SignalDatabase.recipients.setSealedSenderAccessMode(alice, SealedSenderAccessMode.DISABLED)
    SignalDatabase.recipients.setProfileEtag(alice, profileKey(alice), ETAG)

    SignalDatabase.recipients.setSealedSenderAccessMode(alice, SealedSenderAccessMode.DISABLED)

    assertThat(SignalDatabase.recipients.getProfileEtags(listOf(alice)).keys).containsOnly(alice)
  }

  @Test
  fun `an enabled sealed sender mode leaves the etag alone`() {
    val alice = recipients.createRecipient("Alice")
    SignalDatabase.recipients.setSealedSenderAccessMode(alice, SealedSenderAccessMode.DISABLED)
    SignalDatabase.recipients.setProfileEtag(alice, profileKey(alice), ETAG)

    SignalDatabase.recipients.setSealedSenderAccessMode(alice, SealedSenderAccessMode.ENABLED)

    assertThat(SignalDatabase.recipients.getProfileEtags(listOf(alice)).keys).containsOnly(alice)
  }

  @Test
  fun `a storage sync update that changes the profile name clears the etag`() {
    val alice = recipients.createRecipient("Alice")
    SignalDatabase.recipients.setProfileEtag(alice, profileKey(alice), ETAG)

    SignalDatabase.recipients.applyStorageSyncContactUpdate(storageUpdate(alice) { givenName("Alicia") }, true)

    assertThat(SignalDatabase.recipients.getProfileEtags(listOf(alice))).isEmpty()
  }

  @Test
  fun `a storage sync update that changes the profile key clears the etag`() {
    val alice = recipients.createRecipient("Alice")
    SignalDatabase.recipients.setProfileEtag(alice, profileKey(alice), ETAG)

    SignalDatabase.recipients.applyStorageSyncContactUpdate(storageUpdate(alice) { profileKey(Random.nextBytes(32).toByteString()) }, true)

    assertThat(SignalDatabase.recipients.getProfileEtags(listOf(alice))).isEmpty()
  }

  @Test
  fun `a storage sync update that leaves the profile fields alone keeps the etag`() {
    val alice = recipients.createRecipient("Alice")
    SignalDatabase.recipients.setProfileEtag(alice, profileKey(alice), ETAG)

    SignalDatabase.recipients.applyStorageSyncContactUpdate(storageUpdate(alice) { mutedUntilTimestamp(1234) }, true)

    assertThat(SignalDatabase.recipients.getProfileEtags(listOf(alice)).keys).containsOnly(alice)
  }

  private fun storageUpdate(id: RecipientId, change: ContactRecord.Builder.() -> Unit): StorageRecordUpdate<SignalContactRecord> {
    val old = StorageSyncModels.localToRemoteRecord(SignalDatabase.recipients.getRecordForSync(id)!!).let { it.proto.contact!!.toSignalContactRecord(it.id) }
    val new = SignalContactRecord(old.id, old.proto.newBuilder().apply(change).build())

    return StorageRecordUpdate(old, new)
  }

  private fun profileKey(id: RecipientId): ProfileKey {
    return ProfileKey(SignalDatabase.recipients.getRecord(id).profileKey!!)
  }
}
