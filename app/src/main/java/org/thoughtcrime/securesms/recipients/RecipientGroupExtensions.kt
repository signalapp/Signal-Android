/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

@file:JvmName("RecipientGroupExtensions")

package org.thoughtcrime.securesms.recipients

/**
 * Reads the group record already loaded on the recipient, no database access.
 */
fun Recipient.isSelfGroupAdmin(): Boolean {
  return groupRecord.map { it.isAdmin(Recipient.self()) }.orElse(false)
}
