/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.whispersystems.signalservice.api.groupsv2

import org.signal.storageservice.storage.protos.groups.AvatarUploadAttributes
import java.io.IOException

/**
 * Uploads an encrypted group avatar to the CDN using a form from the storage service.
 */
fun interface GroupAvatarUploader {
  /**
   * @return The avatar's CDN key.
   */
  @Throws(IOException::class)
  fun uploadGroupAvatarBlocking(formAttributes: AvatarUploadAttributes, avatarCipherText: ByteArray): String
}
