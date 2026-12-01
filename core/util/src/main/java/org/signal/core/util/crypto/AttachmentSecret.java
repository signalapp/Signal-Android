/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.core.util.crypto;


import androidx.annotation.NonNull;


/**
 * Encapsulates the key material used to encrypt attachments on disk.
 *
 * There are two logical pieces of material, a deprecated set of keys used to encrypt
 * legacy attachments, and a key that is used to encrypt attachments going forward.
 */
public class AttachmentSecret {

  private byte[] classicCipherKey;
  private byte[] classicMacKey;
  private byte[] modernKey;

  public AttachmentSecret(byte[] classicCipherKey, byte[] classicMacKey, byte[] modernKey)
  {
    this.classicCipherKey = classicCipherKey;
    this.classicMacKey    = classicMacKey;
    this.modernKey        = modernKey;
  }

  byte[] getClassicCipherKey() {
    return classicCipherKey;
  }

  byte[] getClassicMacKey() {
    return classicMacKey;
  }

  public byte[] getModernKey() {
    return modernKey;
  }

  void setClassicCipherKey(byte[] classicCipherKey) {
    this.classicCipherKey = classicCipherKey;
  }

  void setClassicMacKey(byte[] classicMacKey) {
    this.classicMacKey = classicMacKey;
  }

  public String serialize() {
    return SealedDataJson.writeAttachmentSecret(this);
  }

  static AttachmentSecret fromString(@NonNull String value) {
    return SealedDataJson.readAttachmentSecret(value);
  }
}
