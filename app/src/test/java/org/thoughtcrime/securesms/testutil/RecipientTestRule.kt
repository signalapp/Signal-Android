/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.testutil

import io.mockk.every
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.recipients.RecipientId
import org.signal.remoteconfig.RemoteConfig
import org.signal.storage.keyvalue.NotificationProfileValues
import org.signal.storage.keyvalue.ReleaseChannelValues
import org.thoughtcrime.securesms.database.MessageTestHelper
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.keyvalue.SettingsValues
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.profiles.ProfileName
import org.thoughtcrime.securesms.recipients.LiveRecipientCache
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.GroupTestingUtils
import org.thoughtcrime.securesms.testing.GroupTestingUtils.TestGroupInfo
import org.thoughtcrime.securesms.testing.GroupTestingUtils.asMember
import org.thoughtcrime.securesms.testing.TestRecipients
import org.whispersystems.signalservice.api.push.ServiceIds
import java.util.UUID

/**
 * Test rule for unit tests that need to insert recipients and groups into the database. Handles
 * the various database, dependencies, and store setup/teardown. Self is created by default.
 */
class RecipientTestRule : TestRule {

  val signalStore = MockSignalStoreRule(relaxed = setOf(SettingsValues::class, ReleaseChannelValues::class, NotificationProfileValues::class))
  val signalDatabase = SignalDatabaseRule()
  val appDependencies = MockAppDependenciesRule()

  val selfAci: ACI = ACI.from(UUID.randomUUID())
  val selfE164: String = "+15555555555"

  lateinit var self: RecipientId
    private set

  private val extras = object : ExternalResource() {
    override fun before() {
      mockkStatic(AppDependencies::class)
      every { AppDependencies.recipientCache } returns LiveRecipientCache(Runnable::run)

      mockkObject(RemoteConfig)
      every { RemoteConfig.profilesV2 } returns false

      every { signalStore.account.aci } returns selfAci
      every { signalStore.account.requireAci() } returns selfAci
      every { signalStore.account.getServiceIds() } returns ServiceIds(selfAci, null)
      every { signalStore.account.e164 } returns selfE164
      every { signalStore.account.requireE164() } returns selfE164
      every { signalStore.account.isRegistered } returns true
      every { signalStore.account.isUnauthorizedReceived } returns false
      every { signalStore.account.deviceId } returns 1
      every { signalStore.account.isMultiDevice } returns false
      every { signalStore.account.isLinkedDevice } returns false
      every { signalStore.account.isPrimaryDevice } returns true

      every { signalStore.registration.isRegistrationComplete } returns true

      self = TestRecipients.insertRegistered(ProfileName.fromParts("Tester", "McTesterson"), aci = selfAci, e164 = selfE164)
    }

    override fun after() {
      unmockkObject(RemoteConfig)
      unmockkStatic(AppDependencies::class)
    }
  }

  override fun apply(base: Statement, description: Description): Statement {
    return RuleChain
      .outerRule(signalStore)
      .around(signalDatabase)
      .around(appDependencies)
      .around(extras)
      .apply(base, description)
  }

  fun createRecipient(profileName: ProfileName, profileSharing: Boolean = true): RecipientId {
    return TestRecipients.insertRegistered(profileName = profileName, profileSharing = profileSharing)
  }

  /**
   * Convenience overload: splits [profileName] on the first space into given/family name parts.
   */
  fun createRecipient(profileName: String, profileSharing: Boolean = true): RecipientId {
    val name = profileName.split(" ", limit = 2).let { ProfileName.fromParts(it[0], it.getOrNull(1)) }
    return createRecipient(name, profileSharing)
  }

  fun threadFor(id: RecipientId): Long {
    return SignalDatabase.threads.getOrCreateThreadIdFor(Recipient.resolved(id))
  }

  fun insertOutgoingMessage(id: RecipientId, body: String = "body", sentTimeMillis: Long = System.currentTimeMillis()): Long {
    return MessageTestHelper.insert(recipient = Recipient.resolved(id), body = body, sentTimeMillis = sentTimeMillis)
  }

  fun insertOutgoingMessage(message: OutgoingMessage, threadId: Long): Long {
    return MessageTestHelper.insert(message, threadId)
  }

  fun insertIncomingMessage(id: RecipientId) {
    MessageTestHelper.insertIncoming(from = id, body = "hi", sentTimeMillis = 100L, receivedTimeMillis = 200L, isUnidentified = true)
  }

  /**
   * Insert a v2 group containing [self] plus the given members, all as administrators.
   */
  fun createGroup(vararg members: RecipientId): TestGroupInfo {
    return GroupTestingUtils.insertGroup(0, self.asMember(), *members.map { it.asMember() }.toTypedArray())
  }

  fun setProfileName(id: RecipientId, name: ProfileName) {
    SignalDatabase.recipients.setProfileName(id, name)
    Recipient.live(id).refresh()
  }
}
