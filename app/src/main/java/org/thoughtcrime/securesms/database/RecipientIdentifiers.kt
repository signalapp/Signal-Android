/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.database

import okio.ByteString
import org.signal.core.models.ServiceId
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.PNI
import org.signal.core.util.UuidUtil
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.thoughtcrime.securesms.database.model.databaseprotos.BodyRangeList

/**
 * A bundle of all the ways a recipient could be identified.
 */
data class RecipientIdentifiers(val aci: ACI?, val pni: PNI?, val e164s: Set<String>) {

  /** The service ids as raw bytes, the form they take in protos. */
  val serviceIdBytes: List<ByteArray>
    get() = listOfNotNull(aci?.rawUuid, pni?.rawUuid).map { UuidUtil.toByteArray(it) }

  /** The service ids as text, the form they take in string fields. */
  val serviceIdStrings: List<String>
    get() = listOfNotNull(aci?.rawUuid, pni?.rawUuid).map { it.toString() }

  /** Every form the identifiers can take in serialized data: service ids as raw bytes and as text, and phone numbers as text. */
  val byteForms: List<ByteArray>
    get() = serviceIdBytes + (serviceIdStrings + e164s.filter { it.isNotBlank() }).map { it.toByteArray() }

  val isEmpty: Boolean
    get() = byteForms.isEmpty()
}

/**
 * @return Whether this is a string form of one of the [identifiers] service ids.
 */
internal fun String?.matchesAny(identifiers: RecipientIdentifiers): Boolean {
  val rawUuid = ServiceId.parseOrNull(this, logFailures = false)?.rawUuid ?: return false
  return rawUuid == identifiers.aci?.rawUuid || rawUuid == identifiers.pni?.rawUuid
}

/**
 * @return Whether these are the bytes of one of the [identifiers] service ids.
 */
internal fun ByteString.matchesAny(identifiers: RecipientIdentifiers): Boolean {
  val rawUuid = ServiceId.parseOrNull(this)?.rawUuid ?: return false
  return rawUuid == identifiers.aci?.rawUuid || rawUuid == identifiers.pni?.rawUuid
}

/**
 * @return A copy with the [identifiers] taken out of every membership list.
 */
internal fun DecryptedGroup.withMembersScrubbed(identifiers: RecipientIdentifiers): DecryptedGroup {
  return copy(
    members = members.filterNot { it.aciBytes.matchesAny(identifiers) || it.pniBytes.matchesAny(identifiers) },
    pendingMembers = pendingMembers
      .filterNot { it.serviceIdBytes.matchesAny(identifiers) }
      .map {
        if (it.addedByAci.matchesAny(identifiers)) {
          it.copy(addedByAci = ByteString.EMPTY)
        } else {
          it
        }
      },
    requestingMembers = requestingMembers.filterNot { it.aciBytes.matchesAny(identifiers) },
    bannedMembers = bannedMembers.filterNot { it.serviceIdBytes.matchesAny(identifiers) }
  )
}

/**
 * @return A copy with every mention of the [identifiers] pointed at the deleted contact.
 */
internal fun BodyRangeList.withMentionsScrubbed(identifiers: RecipientIdentifiers): BodyRangeList {
  return copy(
    ranges = ranges.map { range ->
      if (range.mentionUuid.matchesAny(identifiers)) {
        range.copy(mentionUuid = ACI.DELETED_CONTACT.toString())
      } else {
        range
      }
    }
  )
}
