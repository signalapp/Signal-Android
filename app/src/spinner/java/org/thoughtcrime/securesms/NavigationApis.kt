/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import org.signal.appsettings.routes.AppSettingsRoute
import org.signal.core.models.ServiceId
import org.signal.core.models.recipients.RecipientId
import org.signal.spinner.PluginResult
import org.thoughtcrime.securesms.blocked.BlockedUsersActivity
import org.thoughtcrime.securesms.components.settings.app.AppSettingsNavigationActivity
import org.thoughtcrime.securesms.components.settings.conversation.ConversationSettingsActivity
import org.thoughtcrime.securesms.contactshare.ContactShareActivity
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.devicetransfer.olddevice.OldDeviceTransferActivity
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.groups.ui.creategroup.CreateGroupActivity
import org.thoughtcrime.securesms.groups.ui.invitesandrequests.ManagePendingAndRequestingMembersActivity
import org.thoughtcrime.securesms.logsubmit.SubmitDebugLogActivity
import org.thoughtcrime.securesms.main.MainListRoute
import org.thoughtcrime.securesms.mediaoverview.MediaOverviewActivity
import org.thoughtcrime.securesms.payments.preferences.PaymentsActivity
import org.thoughtcrime.securesms.profiles.manage.EditProfileActivity
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.ui.bottomsheet.RecipientBottomSheetDialogFragment
import org.thoughtcrime.securesms.verify.VerifyIdentityActivity
import org.thoughtcrime.securesms.wallpaper.ChatWallpaperActivity

/**
 * Opens app screens directly, so a test doesn't have to tap its way there. Shared by the `navigate` API and [SpinnerNavActivity].
 */
object NavigationApis {

  private const val TARGETS = "conversation|settings|conversationSettings|groupRequests|newGroup|editProfile|home|deeplink|recipientSheet|safetyNumber|contactSharePicker|mediaOverview"

  val apis: Map<String, ApiSpec> = mapOf(
    "navigate" to ApiSpec(
      ::navigate,
      listOf(
        Param("to", "conversation", placeholder = TARGETS),
        Param("threadId", ""),
        Param("recipientId", ""),
        Param("groupId", "", placeholder = "__signal_group__v2__!..."),
        Param("aci", ""),
        Param("e164", ""),
        Param("messageId", "", placeholder = "conversation: open scrolled to this message"),
        Param("route", "", placeholder = "settings route, see navigateTargets"),
        Param("tab", "", placeholder = "chats|calls|stories|archive"),
        Param("url", "", placeholder = "https://signal.group/#... or sgnl://...")
      )
    ),
    "navigateTargets" to ApiSpec(::navigateTargets, emptyList())
  )

  sealed interface Resolution {
    data class Target(val intent: Intent, val description: String) : Resolution
    data class Sheet(val description: String, val show: (FragmentManager) -> Unit) : Resolution
    data class Failure(val message: String) : Resolution
  }

  private val settingsRoutes: Map<String, () -> AppSettingsRoute> by lazy { collectSettingsRoutes() }

  private fun navigate(params: ApiParams): PluginResult = guarded("navigate") {
    when (val resolution = resolve(AppDependencies.application, params)) {
      is Resolution.Failure -> errorResult(resolution.message)
      is Resolution.Target -> {
        val activity = SpinnerActivityTracker.currentActivity ?: return errorResult(
          "No visible activity, so Android would block a background start. Bring the app to the foreground, or use: " +
            "adb shell am start -n ${AppDependencies.application.packageName}/${SpinnerNavActivity::class.java.name} --es to <target> ..."
        )
        SpinnerActivityTracker.onMain { activity.startActivity(resolution.intent) }
        jsonResult(mapOf("opened" to resolution.description, "launchedFrom" to activity.javaClass.simpleName))
      }
      is Resolution.Sheet -> {
        val activity = SpinnerActivityTracker.currentActivity as? FragmentActivity ?: return errorResult("No visible activity that can host a bottom sheet. Open a screen first.")
        SpinnerActivityTracker.onMain { resolution.show(activity.supportFragmentManager) }
        jsonResult(mapOf("opened" to resolution.description, "launchedFrom" to activity.javaClass.simpleName))
      }
    }
  }

  private fun navigateTargets(params: ApiParams): PluginResult {
    return jsonResult(mapOf("targets" to TARGETS.split("|"), "settingsRoutes" to settingsRoutes.keys.sorted()))
  }

  /** Must be called off the main thread, since resolving a conversation reads the database. */
  fun resolve(context: Context, params: ApiParams): Resolution {
    return when (val to = params.string("to")) {
      "conversation" -> resolveConversation(context, params)
      "settings" -> resolveSettings(context, params)
      "conversationSettings" -> withRecipient(params) { recipient ->
        val intent = recipient.groupId.map { ConversationSettingsActivity.forGroup(context, it) }.orElse(ConversationSettingsActivity.forRecipient(context, recipient))
        Resolution.Target(intent, "conversationSettings for recipient ${recipient.id.toLong()}")
      }
      "groupRequests" -> withRecipient(params) { recipient ->
        val groupId = recipient.groupId.orElse(null)?.takeIf { it.isV2 } ?: return@withRecipient Resolution.Failure("Recipient ${recipient.id.toLong()} is not a GV2 group")
        Resolution.Target(ManagePendingAndRequestingMembersActivity.newIntent(context, groupId.requireV2()), "groupRequests for $groupId")
      }
      "newGroup" -> Resolution.Target(CreateGroupActivity.createIntent(context), "newGroup")
      "editProfile" -> Resolution.Target(EditProfileActivity.getIntent(context), "editProfile")
      "home" -> {
        val tabName = params.string("tab") ?: "chats"
        val tab = MainListRoute.entries.firstOrNull { it.name.equals(tabName, ignoreCase = true) } ?: return Resolution.Failure("Unknown tab '$tabName'. Use one of ${MainListRoute.entries.joinToString { it.name.lowercase() }}")
        Resolution.Target(MainActivity.clearTopAndOpenTab(context, tab), "home tab ${tab.name}")
      }
      "deeplink" -> {
        val url = params.string("url") ?: return Resolution.Failure("Missing 'url'")
        Resolution.Target(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(context.packageName), "deeplink $url")
      }
      "recipientSheet" -> withRecipient(params) { recipient ->
        Resolution.Sheet("recipientSheet for recipient ${recipient.id.toLong()}") { RecipientBottomSheetDialogFragment.show(it, recipient.id, null) }
      }
      "safetyNumber" -> withRecipient(params) { recipient ->
        val identity = AppDependencies.protocolStore.aci().identities().getIdentityRecord(recipient.id).orElse(null)
          ?: return@withRecipient Resolution.Failure("No identity record for recipient ${recipient.id.toLong()}. Exchange a message first.")
        Resolution.Target(VerifyIdentityActivity.newIntent(context, identity), "safetyNumber for recipient ${recipient.id.toLong()}")
      }
      "contactSharePicker" -> withRecipient(params) { recipient ->
        Resolution.Target(ContactShareActivity.createSelectContactIntent(context, recipient.id), "contactSharePicker for recipient ${recipient.id.toLong()}")
      }
      "mediaOverview" -> {
        val threadId = params.long("threadId") ?: params.long("recipientId")?.let { SignalDatabase.threads.getThreadIdIfExistsFor(RecipientId.from(it)) }?.takeIf { it > 0 }
          ?: return Resolution.Failure("mediaOverview needs threadId, or a recipientId that has a thread")
        Resolution.Target(MediaOverviewActivity.forThread(context, threadId), "mediaOverview thread $threadId")
      }
      null -> Resolution.Failure("Missing 'to'. Use one of $TARGETS")
      else -> Resolution.Failure("Unknown target '$to'. Use one of $TARGETS")
    }
  }

  private fun resolveConversation(context: Context, params: ApiParams): Resolution {
    val messageId = params.long("messageId")
    if (messageId != null) {
      val message = SignalDatabase.messages.getMessageRecordOrNull(messageId) ?: return Resolution.Failure("No message $messageId")
      val recipientId = SignalDatabase.threads.getRecipientIdForThreadId(message.threadId) ?: return Resolution.Failure("No thread ${message.threadId}")
      val position = SignalDatabase.messages.getMessagePositionInConversation(message.threadId, message.dateReceived)
      val intent = ConversationIntents.createBuilderSync(context, recipientId, message.threadId).withStartingPosition(maxOf(0, position)).build()
      return Resolution.Target(intent, "conversation thread ${message.threadId} at message $messageId (position $position)")
    }

    val threadId = params.long("threadId")
    if (threadId != null) {
      val recipientId = SignalDatabase.threads.getRecipientIdForThreadId(threadId) ?: return Resolution.Failure("No thread $threadId")
      return Resolution.Target(ConversationIntents.createBuilderSync(context, recipientId, threadId).build(), "conversation thread $threadId")
    }

    return withRecipient(params) { recipient ->
      val existingThreadId = SignalDatabase.threads.getThreadIdIfExistsFor(recipient.id)
      Resolution.Target(ConversationIntents.createBuilderSync(context, recipient.id, existingThreadId).build(), "conversation recipient ${recipient.id.toLong()} thread $existingThreadId")
    }
  }

  private fun resolveSettings(context: Context, params: ApiParams): Resolution {
    val name = params.string("route") ?: "empty"
    val key = normalizeRouteName(name)
    val factory = settingsRoutes[key]
      ?: settingsRoutes.entries.filter { it.key.substringAfterLast('.') == key }.singleOrNull()?.value
      ?: return Resolution.Failure("Unknown or ambiguous settings route '$name'. See navigateTargets for the full list.")

    val route = factory()
    val intent = activityIntentFor(context, route) ?: AppSettingsNavigationActivity.createIntent(context, route)
    return Resolution.Target(intent, "settings $route")
  }

  /** Mirrors AppSettingsNavigationActivity.tryLaunchActivity. These routes have no nav entry, so using one as a start route crashes. */
  private fun activityIntentFor(context: Context, route: AppSettingsRoute): Intent? {
    return when (route) {
      AppSettingsRoute.Payments -> Intent(context, PaymentsActivity::class.java)
      AppSettingsRoute.AppearanceRoute.Wallpaper -> ChatWallpaperActivity.Contract().createIntent(context, null)
      AppSettingsRoute.PrivacyRoute.BlockedUsers -> Intent(context, BlockedUsersActivity::class.java)
      AppSettingsRoute.AccountRoute.OldDeviceTransfer -> Intent(context, OldDeviceTransferActivity::class.java)
      AppSettingsRoute.HelpRoute.DebugLog -> Intent(context, SubmitDebugLogActivity::class.java)
      else -> null
    }
  }

  private fun withRecipient(params: ApiParams, block: (Recipient) -> Resolution): Resolution {
    val recipientId: RecipientId = params.long("recipientId")?.let { RecipientId.from(it) }
      ?: params.long("threadId")?.let { SignalDatabase.threads.getRecipientIdForThreadId(it) }
      ?: params.string("groupId")?.let { SignalDatabase.recipients.getByGroupId(GroupId.parse(it)).orElse(null) }
      ?: params.string("aci")?.let { SignalDatabase.recipients.getByServiceId(ServiceId.ACI.parseOrThrow(it)).orElse(null) }
      ?: params.string("e164")?.let { SignalDatabase.recipients.getByE164(it).orElse(null) }
      ?: return Resolution.Failure("Need one of recipientId, threadId, groupId, aci or e164 that matches an existing recipient")

    return block(Recipient.resolved(recipientId))
  }

  private fun normalizeRouteName(name: String): String {
    return name.split('.').joinToString(".") { it.lowercase().removeSuffix("route") }
  }

  private fun collectSettingsRoutes(): Map<String, () -> AppSettingsRoute> {
    val routes = mutableMapOf<String, () -> AppSettingsRoute>()

    fun visit(cls: Class<*>, prefix: String) {
      for (nested in cls.declaredClasses) {
        if (!AppSettingsRoute::class.java.isAssignableFrom(nested)) {
          continue
        }

        val name = if (prefix.isEmpty()) nested.simpleName else "$prefix.${nested.simpleName}"
        val factory = instanceFactory(nested)
        if (factory != null && nested != AppSettingsRoute.LinkDeviceRoute.EditName::class.java) {
          routes[normalizeRouteName(name)] = factory
        }
        visit(nested, name)
      }
    }

    visit(AppSettingsRoute::class.java, "")
    return routes
  }

  private fun instanceFactory(cls: Class<*>): (() -> AppSettingsRoute)? {
    val instance = runCatching { cls.getField("INSTANCE").get(null) as? AppSettingsRoute }.getOrNull()
    if (instance != null) {
      return { instance }
    }

    val constructor = runCatching { cls.getConstructor() }.getOrNull() ?: return null
    return { constructor.newInstance() as AppSettingsRoute }
  }
}
