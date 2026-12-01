/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.util.crypto

import android.util.Base64
import arrow.core.getOrElse
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import org.signal.core.util.serialization.SignalJson

/**
 * Reads and writes the stored forms of [KeyStoreHelper.SealedData] and [AttachmentSecret].
 */
internal object SealedDataJson {

  @JvmStatic
  fun readSealedData(value: String): KeyStoreHelper.SealedData {
    val stored = SignalJson.decode(StoredSealedData.serializer(), value).getOrElse { throw AssertionError(it.cause) }
    return KeyStoreHelper.SealedData(stored.iv, stored.data)
  }

  @JvmStatic
  fun writeSealedData(iv: ByteArray?, data: ByteArray?): String {
    return SignalJson.encode(StoredSealedData.serializer(), StoredSealedData(iv, data)).getOrElse { throw AssertionError(it.cause) }
  }

  @JvmStatic
  fun readAttachmentSecret(value: String): AttachmentSecret {
    val stored = SignalJson.decode(StoredAttachmentSecret.serializer(), value).getOrElse { throw AssertionError(it.cause) }
    return AttachmentSecret(stored.classicCipherKey, stored.classicMacKey, stored.modernKey)
  }

  @JvmStatic
  fun writeAttachmentSecret(secret: AttachmentSecret): String {
    val stored = StoredAttachmentSecret(secret.classicCipherKey, secret.classicMacKey, secret.modernKey)
    return SignalJson.encode(StoredAttachmentSecret.serializer(), stored).getOrElse { throw AssertionError(it.cause) }
  }
}

@Serializable
private class StoredSealedData(
  @Serializable(with = UnpaddedBase64Serializer::class) val iv: ByteArray? = null,
  @Serializable(with = UnpaddedBase64Serializer::class) val data: ByteArray? = null
)

@Serializable
private class StoredAttachmentSecret(
  @Serializable(with = UnpaddedBase64Serializer::class) val classicCipherKey: ByteArray? = null,
  @Serializable(with = UnpaddedBase64Serializer::class) val classicMacKey: ByteArray? = null,
  @Serializable(with = UnpaddedBase64Serializer::class) val modernKey: ByteArray? = null
)

private object UnpaddedBase64Serializer : KSerializer<ByteArray> {
  private const val FLAGS = Base64.NO_WRAP or Base64.NO_PADDING

  override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("UnpaddedBase64", PrimitiveKind.STRING)

  override fun serialize(encoder: Encoder, value: ByteArray) {
    encoder.encodeString(Base64.encodeToString(value, FLAGS))
  }

  override fun deserialize(decoder: Decoder): ByteArray {
    return Base64.decode(decoder.decodeString(), FLAGS)
  }
}
