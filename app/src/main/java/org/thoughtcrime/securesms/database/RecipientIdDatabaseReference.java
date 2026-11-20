package org.thoughtcrime.securesms.database;

import androidx.annotation.NonNull;

import org.signal.core.models.recipients.RecipientId;

/**
 * Indicates that this table references a RecipientId. RecipientIds can be remapped at runtime if recipients merge, and therefore this table needs to be able to
 * handle remapping one RecipientId to another.
 */
interface RecipientIdDatabaseReference {
  void remapRecipient(@NonNull RecipientId fromId, @NonNull RecipientId toId);
  /**
   * Called when a group is deleted or blanked (which does not trigger FK), or when a contact is deleted. For a contact, whatever is left referencing them is
   * then remapped to the deleted contact, so keep rows that should still be shown as coming from "Deleted contact".
   */
  void onDeletedRecipient(@NonNull RecipientId recipientId);
}
