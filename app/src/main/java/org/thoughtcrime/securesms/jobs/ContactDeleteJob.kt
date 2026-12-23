/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.jobs

import okio.ByteString
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.PNI
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.contacts.management.ContactsManagementRepository
import org.thoughtcrime.securesms.contacts.sync.FuzzyPhoneNumberHelper
import org.thoughtcrime.securesms.database.RecipientIdentifiers
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobmanager.Job
import org.thoughtcrime.securesms.jobs.protos.ContactDeleteJobData

/**
 * Finishes deleting a contact whose recipient row has already been blanked, see [ContactsManagementRepository.finishContactDelete].
 *
 * The blanked row no longer says who they were, so this job is the only remaining record of their identifiers, which are needed to
 * find references to them in serialized data. Only messages up to [maxMessageId] existed when they were deleted, so nothing newer
 * should ever be scrubbed.
 */
class ContactDeleteJob private constructor(
  val recipientId: RecipientId,
  private val aci: ByteString?,
  private val pni: ByteString?,
  private val e164: String?,
  private val maxMessageId: Long,
  parameters: Parameters = Parameters.Builder()
    .setQueue(KEY)
    .setMaxAttempts(Parameters.UNLIMITED)
    .setLifespan(Parameters.IMMORTAL)
    .build()
) : BaseJob(parameters) {

  companion object {
    const val KEY = "ContactDeleteJob"

    fun enqueue(recipientId: RecipientId, aci: ACI?, pni: PNI?, e164: String?, maxMessageId: Long) {
      AppDependencies.jobManager.add(
        ContactDeleteJob(
          recipientId = recipientId,
          aci = aci?.toByteString(),
          pni = pni?.toByteStringWithoutPrefix(),
          e164 = e164,
          maxMessageId = maxMessageId
        )
      )
    }
  }

  override fun serialize(): ByteArray {
    return ContactDeleteJobData(
      recipientId = recipientId.toLong(),
      aci = aci,
      pni = pni,
      e164 = e164,
      maxMessageId = maxMessageId
    ).encode()
  }

  override fun getFactoryKey(): String = KEY

  override fun onRun() {
    val identifiers = RecipientIdentifiers(
      aci = ACI.parseOrNull(aci),
      pni = PNI.parseOrNull(pni),
      e164s = e164?.let { FuzzyPhoneNumberHelper.getVariants(it) + it }.orEmpty()
    )

    ContactsManagementRepository(AppDependencies.application).finishContactDelete(recipientId, identifiers, maxMessageId)
  }

  override fun onShouldRetry(e: Exception): Boolean = true

  override fun onFailure() = Unit

  class Factory : Job.Factory<ContactDeleteJob> {
    override fun create(parameters: Parameters, serializedData: ByteArray?): ContactDeleteJob {
      val data = ContactDeleteJobData.ADAPTER.decode(serializedData!!)
      return ContactDeleteJob(
        recipientId = RecipientId.from(data.recipientId),
        aci = data.aci,
        pni = data.pni,
        e164 = data.e164,
        maxMessageId = data.maxMessageId,
        parameters = parameters
      )
    }
  }
}
