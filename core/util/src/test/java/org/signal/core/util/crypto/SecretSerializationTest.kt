/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.util.crypto

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class SecretSerializationTest {

  @Test
  fun `sealed data read from a stored value`() {
    val sealed = KeyStoreHelper.SealedData.fromString("""{"iv":"AAECAwQFBgcICQoL","data":"/+7dzLuqmYh3ZlVEMyIRAA"}""")

    assertThat(sealed.serialize()).isEqualTo(KeyStoreHelper.SealedData(byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11), bytes(0xFF, 0xEE, 0xDD, 0xCC, 0xBB, 0xAA, 0x99, 0x88, 0x77, 0x66, 0x55, 0x44, 0x33, 0x22, 0x11, 0x00)).serialize())
  }

  @Test
  fun `sealed data writes the stored format`() {
    val sealed = KeyStoreHelper.SealedData(byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11), bytes(0xFF, 0xEE, 0xDD, 0xCC, 0xBB, 0xAA, 0x99, 0x88, 0x77, 0x66, 0x55, 0x44, 0x33, 0x22, 0x11, 0x00))

    assertThat(sealed.serialize()).isEqualTo("""{"iv":"AAECAwQFBgcICQoL","data":"/+7dzLuqmYh3ZlVEMyIRAA"}""")
  }

  @Test
  fun `attachment secret writes the stored format`() {
    val secret = AttachmentSecret(byteArrayOf(0, 1, 2), bytes(0xFF, 0xEE), byteArrayOf(3, 4, 5, 6))

    assertThat(secret.serialize()).isEqualTo("""{"classicCipherKey":"AAEC","classicMacKey":"/+4","modernKey":"AwQFBg"}""")
  }

  @Test
  fun `attachment secret without classic keys writes them as null`() {
    val secret = AttachmentSecret(null, null, byteArrayOf(3, 4, 5, 6))

    assertThat(secret.serialize()).isEqualTo("""{"classicCipherKey":null,"classicMacKey":null,"modernKey":"AwQFBg"}""")
  }

  @Test
  fun `sealed data survives a round trip`() {
    val original = KeyStoreHelper.SealedData(ByteArray(12) { it.toByte() }, ByteArray(48) { (it * 5).toByte() })

    val parsed = KeyStoreHelper.SealedData.fromString(original.serialize())

    assertThat(parsed.serialize()).isEqualTo(original.serialize())
  }

  @Test
  fun `attachment secret survives a round trip`() {
    val original = AttachmentSecret(ByteArray(16) { it.toByte() }, ByteArray(20) { (it + 100).toByte() }, ByteArray(64) { (it * 3).toByte() })

    val parsed = AttachmentSecret.fromString(original.serialize())

    assertThat(parsed.classicCipherKey.toList()).isEqualTo(original.classicCipherKey.toList())
    assertThat(parsed.classicMacKey.toList()).isEqualTo(original.classicMacKey.toList())
    assertThat(parsed.modernKey.toList()).isEqualTo(original.modernKey.toList())
  }

  @Test
  fun `attachment secret without classic keys`() {
    val original = AttachmentSecret(null, null, ByteArray(64) { it.toByte() })

    val parsed = AttachmentSecret.fromString(original.serialize())

    assertThat(parsed.classicCipherKey).isNull()
    assertThat(parsed.classicMacKey).isNull()
    assertThat(parsed.modernKey.toList()).isEqualTo(original.modernKey.toList())
  }

  @Test
  fun `attachment secret ignores unknown and missing fields`() {
    val parsed = AttachmentSecret.fromString("""{"modernKey":"AAEC","somethingElse":1}""")

    assertThat(parsed.classicCipherKey).isNull()
    assertThat(parsed.modernKey.toList()).isEqualTo(listOf<Byte>(0, 1, 2))
  }

  @Test
  fun `sealed data with null fields is read as null`() {
    val parsed = KeyStoreHelper.SealedData.fromString("""{"iv":null}""")

    assertThat(parsed.serialize()).isEqualTo("""{"iv":null,"data":null}""")
  }

  @Test
  fun `malformed values are rejected`() {
    assertFailure { KeyStoreHelper.SealedData.fromString("not json") }.isInstanceOf<AssertionError>()
    assertFailure { AttachmentSecret.fromString("""{"modernKey":""") }.isInstanceOf<AssertionError>()
  }

  private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }
}
