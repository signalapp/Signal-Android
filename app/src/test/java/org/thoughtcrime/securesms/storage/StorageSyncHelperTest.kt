package org.thoughtcrime.securesms.storage

import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.ACI.Companion.parseOrThrow
import org.thoughtcrime.securesms.storage.StorageSyncHelper.findIdDifference
import org.thoughtcrime.securesms.storage.StorageSyncHelper.profileFieldsChanged
import org.thoughtcrime.securesms.storage.StorageSyncHelper.profileKeyChanged
import org.thoughtcrime.securesms.testutil.TestHelpers
import org.whispersystems.signalservice.api.storage.SignalContactRecord
import org.whispersystems.signalservice.api.storage.SignalRecord
import org.whispersystems.signalservice.api.storage.StorageId
import org.whispersystems.signalservice.internal.storage.protos.ContactRecord

class StorageSyncHelperTest {
  @Test
  fun findIdDifference_allOverlap() {
    val result = findIdDifference(keyListOf(1, 2, 3), keyListOf(1, 2, 3))
    assertTrue(result.localOnlyIds.isEmpty())
    assertTrue(result.remoteOnlyIds.isEmpty())
    assertFalse(result.hasTypeMismatches)
  }

  @Test
  fun findIdDifference_noOverlap() {
    val result = findIdDifference(keyListOf(1, 2, 3), keyListOf(4, 5, 6))
    TestHelpers.assertContentsEqual(keyListOf(1, 2, 3), result.remoteOnlyIds)
    TestHelpers.assertContentsEqual(keyListOf(4, 5, 6), result.localOnlyIds)
    assertFalse(result.hasTypeMismatches)
  }

  @Test
  fun findIdDifference_someOverlap() {
    val result = findIdDifference(keyListOf(1, 2, 3), keyListOf(2, 3, 4))
    TestHelpers.assertContentsEqual(keyListOf(1), result.remoteOnlyIds)
    TestHelpers.assertContentsEqual(keyListOf(4), result.localOnlyIds)
    assertFalse(result.hasTypeMismatches)
  }

  @Test
  fun findIdDifference_typeMismatch_allOverlap() {
    val result = findIdDifference(
      keyListOf(
        mapOf(
          100 to 1,
          200 to 2
        )
      ),
      keyListOf(
        mapOf(
          100 to 1,
          200 to 1
        )
      )
    )

    assertTrue(result.localOnlyIds.isEmpty())
    assertTrue(result.remoteOnlyIds.isEmpty())
    assertTrue(result.hasTypeMismatches)
  }

  @Test
  fun findIdDifference_typeMismatch_someOverlap() {
    val result = findIdDifference(
      keyListOf(
        mapOf(
          100 to 1,
          200 to 2,
          300 to 1
        )
      ),
      keyListOf(
        mapOf(
          100 to 1,
          200 to 1,
          400 to 1
        )
      )
    )

    TestHelpers.assertContentsEqual(listOf(StorageId.forType(TestHelpers.byteArray(300), 1)), result.remoteOnlyIds)
    TestHelpers.assertContentsEqual(listOf(StorageId.forType(TestHelpers.byteArray(400), 1)), result.localOnlyIds)
    assertTrue(result.hasTypeMismatches)
  }

  @Test
  fun test_ContactUpdate_equals_sameProfileKeys() {
    val profileKey = ByteArray(32)
    val profileKeyCopy = profileKey.clone()

    val contactA = contactBuilder(ACI_A, E164_A, "a").profileKey(ByteString.of(*profileKey)).build()
    val contactB = contactBuilder(ACI_A, E164_A, "a").profileKey(ByteString.of(*profileKeyCopy)).build()

    val signalContactA = SignalContactRecord(StorageId.forContact(TestHelpers.byteArray(1)), contactA)
    val signalContactB = SignalContactRecord(StorageId.forContact(TestHelpers.byteArray(1)), contactB)

    assertEquals(signalContactA, signalContactB)
    assertEquals(signalContactA.hashCode(), signalContactB.hashCode())

    assertFalse(profileKeyChanged(update(signalContactA, signalContactB)))
  }

  @Test
  fun test_ContactUpdate_equals_differentProfileKeys() {
    val profileKey = ByteArray(32)
    val profileKeyCopy = profileKey.clone()
    profileKeyCopy[0] = 1

    val contactA = contactBuilder(ACI_A, E164_A, "a").profileKey(ByteString.of(*profileKey)).build()
    val contactB = contactBuilder(ACI_A, E164_A, "a").profileKey(ByteString.of(*profileKeyCopy)).build()

    val signalContactA = SignalContactRecord(StorageId.forContact(TestHelpers.byteArray(1)), contactA)
    val signalContactB = SignalContactRecord(StorageId.forContact(TestHelpers.byteArray(1)), contactB)

    assertNotEquals(signalContactA, signalContactB)
    assertNotEquals(signalContactA.hashCode(), signalContactB.hashCode())

    assertTrue(profileKeyChanged(update(signalContactA, signalContactB)))
  }

  @Test
  fun `profile fields are unchanged when only unrelated fields differ`() {
    val old = contactRecord(contactBuilder(ACI_A, E164_A, "a").familyName("b"))
    val new = contactRecord(contactBuilder(ACI_A, E164_A, "a").familyName("b").blocked(true).systemGivenName("c"))

    assertFalse(profileFieldsChanged(update(old, new)))
  }

  @Test
  fun `profile fields are changed when the given name differs`() {
    val old = contactRecord(contactBuilder(ACI_A, E164_A, "a"))
    val new = contactRecord(contactBuilder(ACI_A, E164_A, "b"))

    assertTrue(profileFieldsChanged(update(old, new)))
  }

  @Test
  fun `profile fields are changed when the family name differs`() {
    val old = contactRecord(contactBuilder(ACI_A, E164_A, "a").familyName("b"))
    val new = contactRecord(contactBuilder(ACI_A, E164_A, "a").familyName("c"))

    assertTrue(profileFieldsChanged(update(old, new)))
  }

  @Test
  fun `profile fields are changed when the profile key differs`() {
    val old = contactRecord(contactBuilder(ACI_A, E164_A, "a").profileKey(ByteString.of(*ByteArray(32))))
    val new = contactRecord(contactBuilder(ACI_A, E164_A, "a").profileKey(ByteString.of(*ByteArray(32) { 1 })))

    assertTrue(profileFieldsChanged(update(old, new)))
  }

  companion object {
    private val ACI_A = parseOrThrow("ebef429e-695e-4f51-bcc4-526a60ac68c7")

    private const val E164_A = "+16108675309"

    @Suppress("SameParameterValue")
    private fun contactBuilder(aci: ACI, e164: String, profileName: String): ContactRecord.Builder {
      return ContactRecord.Builder()
        .aci(aci.toString())
        .aciBinary(aci.toByteString())
        .e164(e164)
        .givenName(profileName)
    }

    private fun contactRecord(builder: ContactRecord.Builder): SignalContactRecord {
      return SignalContactRecord(StorageId.forContact(TestHelpers.byteArray(1)), builder.build())
    }

    private fun <E : SignalRecord<*>> update(oldRecord: E, newRecord: E): StorageRecordUpdate<E> {
      return StorageRecordUpdate(oldRecord, newRecord)
    }

    private fun keyListOf(vararg vals: Int): List<StorageId> {
      return TestHelpers.byteListOf(*vals).map { StorageId.forType(it, 1) }.toList()
    }

    private fun keyListOf(vals: Map<Int, Int>): List<StorageId> {
      return vals.map { StorageId.forType(TestHelpers.byteArray(it.key), it.value) }.toList()
    }
  }
}
