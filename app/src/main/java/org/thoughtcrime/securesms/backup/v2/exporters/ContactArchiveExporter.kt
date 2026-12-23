/*
 * Copyright 2024 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.backup.v2.exporters

import android.database.Cursor
import okio.ByteString.Companion.toByteString
import org.signal.archive.proto.Contact
import org.signal.archive.proto.Self
import org.signal.core.models.ServiceId
import org.signal.core.util.Base64
import org.signal.core.util.logging.Log
import org.signal.core.util.optionalInt
import org.signal.core.util.requireBlob
import org.signal.core.util.requireBoolean
import org.signal.core.util.requireInt
import org.signal.core.util.requireLong
import org.signal.core.util.requireString
import org.signal.core.util.toByteArray
import org.thoughtcrime.securesms.backup.v2.ArchiveRecipient
import org.thoughtcrime.securesms.backup.v2.util.clampToValidBackupRange
import org.thoughtcrime.securesms.backup.v2.util.isValidUsername
import org.thoughtcrime.securesms.backup.v2.util.toRemote
import org.thoughtcrime.securesms.conversation.colors.AvatarColor
import org.thoughtcrime.securesms.crypto.ProfileKeyUtil
import org.thoughtcrime.securesms.database.IdentityTable
import org.thoughtcrime.securesms.database.RecipientTable
import org.thoughtcrime.securesms.database.RecipientTableCursorUtil
import org.thoughtcrime.securesms.recipients.Recipient
import java.io.Closeable

/**
 * Provides a nice iterable interface over a [RecipientTable] cursor, converting rows to [ArchiveRecipient]s.
 * Important: Because this is backed by a cursor, you must close it. It's recommended to use `.use()` or try-with-resources.
 */
class ContactArchiveExporter(private val cursor: Cursor, private val selfId: Long) : Iterator<ArchiveRecipient?>, Closeable {

  companion object {
    private val TAG = Log.tag(ContactArchiveExporter::class)
  }

  override fun hasNext(): Boolean {
    return cursor.count > 0 && !cursor.isLast
  }

  override fun next(): ArchiveRecipient? {
    if (!cursor.moveToNext()) {
      throw NoSuchElementException()
    }

    val id = cursor.requireLong(RecipientTable.ID)
    if (id == selfId) {
      return ArchiveRecipient(
        id = id,
        self = Self(
          avatarColor = cursor.requireString(RecipientTable.AVATAR_COLOR)?.let { AvatarColor.deserialize(it) }?.toRemote()
        )
      )
    }

    val aci = ServiceId.ACI.Companion.parseOrNull(cursor.requireString(RecipientTable.ACI_COLUMN))
    val pni = ServiceId.PNI.Companion.parseOrNull(cursor.requireString(RecipientTable.PNI_COLUMN))
    val e164 = cursor.requireString(RecipientTable.E164)?.e164ToLong()

    if (aci == null && pni == null && e164 == null) {
      Log.w(TAG, "All identifiers are null! Before parsing, ACI: ${cursor.requireString(RecipientTable.ACI_COLUMN) != null}, PNI: ${cursor.requireString(RecipientTable.PNI_COLUMN) != null},  E164: ${cursor.requireString(RecipientTable.E164) != null}")
      return null
    }

    val blocked = cursor.requireBoolean(RecipientTable.BLOCKED)
    val hiddenState = Recipient.HiddenState.deserialize(cursor.requireInt(RecipientTable.HIDDEN))

    val contactBuilder = Contact.Builder()
      .aci(aci?.rawUuid?.toByteArray()?.toByteString())
      .pni(pni?.rawUuid?.toByteArray()?.toByteString())
      .username(cursor.requireString(RecipientTable.USERNAME)?.takeIf { it.isValidUsername() })
      .e164(cursor.requireString(RecipientTable.E164)?.e164ToLong())
      .blocked(blocked)
      .blockedAtTimestamp(if (blocked) cursor.requireLong(RecipientTable.BLOCKED_AT) else 0)
      .visibility(hiddenState.toRemote())
      .hiddenAtTimestamp(if (hiddenState == Recipient.HiddenState.NOT_HIDDEN) 0 else cursor.requireLong(RecipientTable.HIDDEN_AT))
      .profileKey(cursor.requireString(RecipientTable.PROFILE_KEY)?.let { ProfileKeyUtil.profileKeyOrNull(it)?.serialize()?.toByteString() })
      .profileSharing(cursor.requireBoolean(RecipientTable.PROFILE_SHARING))
      .profileGivenName(cursor.requireString(RecipientTable.PROFILE_GIVEN_NAME))
      .profileFamilyName(cursor.requireString(RecipientTable.PROFILE_FAMILY_NAME))
      .hideStory(RecipientTableCursorUtil.getExtras(cursor)?.hideStory() ?: false)
      .identityKey(cursor.requireString(IdentityTable.IDENTITY_KEY)?.let { Base64.decode(it).toByteString() })
      .identityState(cursor.optionalInt(IdentityTable.VERIFIED).map { IdentityTable.VerifiedStatus.forState(it) }.orElse(IdentityTable.VerifiedStatus.DEFAULT).toRemote())
      .note(cursor.requireString(RecipientTable.NOTE) ?: "")
      .nickname(cursor.readNickname())
      .sharedName(cursor.readSharedName())
      .systemGivenName(cursor.requireString(RecipientTable.SYSTEM_GIVEN_NAME) ?: "")
      .systemFamilyName(cursor.requireString(RecipientTable.SYSTEM_FAMILY_NAME) ?: "")
      .systemNickname(cursor.requireString(RecipientTable.SYSTEM_NICKNAME) ?: "")
      .avatarColor(cursor.requireString(RecipientTable.AVATAR_COLOR)?.let { AvatarColor.deserialize(it) }?.toRemote())
      .keyTransparencyData(cursor.requireBlob(RecipientTable.KEY_TRANSPARENCY_DATA)?.toByteString())

    val registeredState = RecipientTable.RegisteredState.fromId(cursor.requireInt(RecipientTable.REGISTERED))
    if (registeredState == RecipientTable.RegisteredState.REGISTERED) {
      contactBuilder.registered = Contact.Registered()
    } else {
      contactBuilder.notRegistered = Contact.NotRegistered(unregisteredTimestamp = cursor.requireLong(RecipientTable.UNREGISTERED_TIMESTAMP).clampToValidBackupRange())
    }

    return ArchiveRecipient(
      id = id,
      contact = contactBuilder.build()
    )
  }

  override fun close() {
    cursor.close()
  }
}

private fun Cursor.readNickname(): Contact.Name? {
  val given = this.requireString(RecipientTable.NICKNAME_GIVEN_NAME)
  val family = this.requireString(RecipientTable.NICKNAME_FAMILY_NAME)

  if (given.isNullOrEmpty() && family.isNullOrEmpty()) {
    return null
  }

  return Contact.Name(
    given = given ?: "",
    family = family ?: ""
  )
}

private fun Cursor.readSharedName(): Contact.Name? {
  val given = this.requireString(RecipientTable.SHARED_GIVEN_NAME)
  val family = this.requireString(RecipientTable.SHARED_FAMILY_NAME)

  if (given.isNullOrEmpty() && family.isNullOrEmpty()) {
    return null
  }

  return Contact.Name(
    given = given ?: "",
    family = family ?: ""
  )
}

private fun Recipient.HiddenState.toRemote(): Contact.Visibility {
  return when (this) {
    Recipient.HiddenState.NOT_HIDDEN -> return Contact.Visibility.VISIBLE
    Recipient.HiddenState.HIDDEN -> return Contact.Visibility.HIDDEN
    Recipient.HiddenState.HIDDEN_MESSAGE_REQUEST -> return Contact.Visibility.HIDDEN_MESSAGE_REQUEST
  }
}

private fun IdentityTable.VerifiedStatus.toRemote(): Contact.IdentityState {
  return when (this) {
    IdentityTable.VerifiedStatus.DEFAULT -> Contact.IdentityState.DEFAULT
    IdentityTable.VerifiedStatus.VERIFIED -> Contact.IdentityState.VERIFIED
    IdentityTable.VerifiedStatus.UNVERIFIED -> Contact.IdentityState.UNVERIFIED
  }
}

private fun String.e164ToLong(): Long? {
  val fixed = if (this.startsWith("+")) {
    this.substring(1)
  } else {
    this
  }

  return fixed.toLongOrNull()?.takeUnless { it == 0L }
}
