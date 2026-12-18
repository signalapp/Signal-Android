package org.thoughtcrime.securesms.database

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteConstraintException
import android.net.Uri
import android.text.TextUtils
import androidx.annotation.VisibleForTesting
import androidx.core.content.contentValuesOf
import okio.ByteString.Companion.toByteString
import org.signal.contacts.SystemContactsRepository
import org.signal.core.database.SqlUtil
import org.signal.core.database.delete
import org.signal.core.database.exists
import org.signal.core.database.select
import org.signal.core.database.update
import org.signal.core.database.updateAll
import org.signal.core.database.withinTransaction
import org.signal.core.models.ServiceId
import org.signal.core.models.ServiceId.ACI
import org.signal.core.models.ServiceId.PNI
import org.signal.core.models.badges.Badge
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.Base64
import org.signal.core.util.Bitmask
import org.signal.core.util.CursorUtil
import org.signal.core.util.Util
import org.signal.core.util.forEach
import org.signal.core.util.hasUnknownFields
import org.signal.core.util.isNotEmpty
import org.signal.core.util.logging.Log
import org.signal.core.util.nullIfBlank
import org.signal.core.util.nullIfEmpty
import org.signal.core.util.optionalString
import org.signal.core.util.or
import org.signal.core.util.readToList
import org.signal.core.util.readToMap
import org.signal.core.util.readToSet
import org.signal.core.util.readToSingleBoolean
import org.signal.core.util.readToSingleInt
import org.signal.core.util.readToSingleLong
import org.signal.core.util.readToSingleLongOrNull
import org.signal.core.util.readToSingleObject
import org.signal.core.util.requireBlob
import org.signal.core.util.requireInt
import org.signal.core.util.requireLong
import org.signal.core.util.requireNonNullBlob
import org.signal.core.util.requireNonNullString
import org.signal.core.util.requireString
import org.signal.core.util.toInt
import org.signal.libsignal.net.KeyTransparency
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.InvalidKeyException
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.libsignal.zkgroup.profiles.ExpiringProfileKeyCredential
import org.signal.libsignal.zkgroup.profiles.ProfileKey
import org.signal.remoteconfig.RemoteConfig
import org.signal.storageservice.storage.protos.groups.local.DecryptedGroup
import org.thoughtcrime.securesms.badges.Badges.toDatabaseBadge
import org.thoughtcrime.securesms.color.MaterialColor
import org.thoughtcrime.securesms.contacts.paged.ContactSearchSortOrder
import org.thoughtcrime.securesms.conversation.colors.AvatarColor
import org.thoughtcrime.securesms.conversation.colors.AvatarColorHash
import org.thoughtcrime.securesms.conversation.colors.ChatColors
import org.thoughtcrime.securesms.crypto.ProfileKeyUtil
import org.thoughtcrime.securesms.database.GroupTable.LegacyGroupInsertException
import org.thoughtcrime.securesms.database.GroupTable.ShowAsStoryState
import org.thoughtcrime.securesms.database.IdentityTable.VerifiedStatus
import org.thoughtcrime.securesms.database.RecipientTableCursorUtil.getRecipientExtras
import org.thoughtcrime.securesms.database.SignalDatabase.Companion.groups
import org.thoughtcrime.securesms.database.SignalDatabase.Companion.identities
import org.thoughtcrime.securesms.database.SignalDatabase.Companion.sessions
import org.thoughtcrime.securesms.database.SignalDatabase.Companion.threads
import org.thoughtcrime.securesms.database.model.DistributionListId
import org.thoughtcrime.securesms.database.model.KeyTransparencyStore
import org.thoughtcrime.securesms.database.model.RecipientRecord
import org.thoughtcrime.securesms.database.model.ThreadWithRecipient
import org.thoughtcrime.securesms.database.model.databaseprotos.BadgeList
import org.thoughtcrime.securesms.database.model.databaseprotos.DeviceLastResetTime
import org.thoughtcrime.securesms.database.model.databaseprotos.ExpiringProfileKeyCredentialColumnData
import org.thoughtcrime.securesms.database.model.databaseprotos.RecipientExtras
import org.thoughtcrime.securesms.database.model.databaseprotos.SessionSwitchoverEvent
import org.thoughtcrime.securesms.database.model.databaseprotos.ThreadMergeEvent
import org.thoughtcrime.securesms.database.model.databaseprotos.Wallpaper
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.dependencies.KeyTransparencyApi
import org.thoughtcrime.securesms.groups.BadGroupIdException
import org.thoughtcrime.securesms.groups.GroupId
import org.thoughtcrime.securesms.groups.GroupId.V1
import org.thoughtcrime.securesms.groups.GroupId.V2
import org.thoughtcrime.securesms.groups.v2.ProfileKeySet
import org.thoughtcrime.securesms.groups.v2.processing.GroupsV2StateProcessor
import org.thoughtcrime.securesms.jobs.GroupV2UpdateSelfProfileKeyJob
import org.thoughtcrime.securesms.jobs.RequestGroupV2InfoJob
import org.thoughtcrime.securesms.jobs.RetrieveProfileJob
import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.notifications.NotificationChannels
import org.thoughtcrime.securesms.profiles.ProfileName
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.recipients.RecipientIds
import org.thoughtcrime.securesms.recipients.RecipientUtil
import org.thoughtcrime.securesms.releasechannel.ReleaseChannel
import org.thoughtcrime.securesms.service.webrtc.links.CallLinkRoomId
import org.thoughtcrime.securesms.storage.StorageRecordUpdate
import org.thoughtcrime.securesms.storage.StorageSyncHelper
import org.thoughtcrime.securesms.storage.StorageSyncHelper.toBool
import org.thoughtcrime.securesms.storage.StorageSyncHelper.toOptionalBool
import org.thoughtcrime.securesms.storage.StorageSyncModels
import org.thoughtcrime.securesms.util.IdentityUtil
import org.thoughtcrime.securesms.util.ProfileUtil
import org.thoughtcrime.securesms.util.SignalE164Util
import org.thoughtcrime.securesms.wallpaper.ChatWallpaper
import org.thoughtcrime.securesms.wallpaper.ChatWallpaperFactory
import org.thoughtcrime.securesms.wallpaper.WallpaperStorage
import org.whispersystems.signalservice.api.profiles.SignalServiceProfile
import org.whispersystems.signalservice.api.storage.SignalAccountRecord
import org.whispersystems.signalservice.api.storage.SignalContactRecord
import org.whispersystems.signalservice.api.storage.SignalGroupV2Record
import org.whispersystems.signalservice.api.storage.StorageId
import org.whispersystems.signalservice.api.storage.signalAci
import org.whispersystems.signalservice.api.storage.signalPni
import org.whispersystems.signalservice.internal.storage.protos.GroupV2Record
import org.whispersystems.signalservice.internal.storage.protos.OptionalBool
import java.io.Closeable
import java.io.IOException
import java.util.Collections
import java.util.LinkedList
import java.util.Optional
import kotlin.jvm.optionals.getOrNull
import kotlin.math.max
import kotlin.time.Duration

open class RecipientTable(context: Context, databaseHelper: SignalDatabase) : DatabaseTable(context, databaseHelper) {

  val TAG = Log.tag(RecipientTable::class.java)

  companion object {
    const val TABLE_NAME = "recipient"

    const val ID = "_id"
    const val TYPE = "type"
    const val E164 = "e164"
    const val ACI_COLUMN = "aci"
    const val PNI_COLUMN = "pni"
    const val USERNAME = "username"
    const val EMAIL = "email"
    const val GROUP_ID = "group_id"
    const val DISTRIBUTION_LIST_ID = "distribution_list_id"
    const val CALL_LINK_ROOM_ID = "call_link_room_id"
    const val REGISTERED = "registered"
    const val UNREGISTERED_TIMESTAMP = "unregistered_timestamp"
    const val BLOCKED = "blocked"
    const val BLOCKED_AT = "blocked_at"
    const val HIDDEN = "hidden"
    const val HIDDEN_AT = "hidden_at"
    const val PROFILE_ETAG = "profile_etag"
    const val PROFILE_KEY = "profile_key"
    const val EXPIRING_PROFILE_KEY_CREDENTIAL = "profile_key_credential"
    const val PROFILE_SHARING = "profile_sharing"
    const val PROFILE_GIVEN_NAME = "profile_given_name"
    const val PROFILE_FAMILY_NAME = "profile_family_name"
    const val PROFILE_JOINED_NAME = "profile_joined_name"
    const val PROFILE_AVATAR = "profile_avatar"
    const val LAST_PROFILE_FETCH = "last_profile_fetch"
    const val SYSTEM_GIVEN_NAME = "system_given_name"
    const val SYSTEM_FAMILY_NAME = "system_family_name"
    const val SYSTEM_JOINED_NAME = "system_joined_name"
    const val SYSTEM_NICKNAME = "system_nickname"
    const val SYSTEM_PHOTO_URI = "system_photo_uri"
    const val SYSTEM_PHONE_LABEL = "system_phone_label"
    const val SYSTEM_PHONE_TYPE = "system_phone_type"
    const val SYSTEM_CONTACT_URI = "system_contact_uri"
    const val SYSTEM_INFO_PENDING = "system_info_pending"
    const val NOTIFICATION_CHANNEL = "notification_channel"
    const val MESSAGE_RINGTONE = "message_ringtone"
    const val MESSAGE_VIBRATE = "message_vibrate"
    const val CALL_RINGTONE = "call_ringtone"
    const val CALL_VIBRATE = "call_vibrate"
    const val MUTE_UNTIL = "mute_until"
    const val MESSAGE_EXPIRATION_TIME = "message_expiration_time"
    const val MESSAGE_EXPIRATION_TIME_VERSION = "message_expiration_time_version"
    const val SEALED_SENDER_MODE = "sealed_sender_mode"
    const val STORAGE_SERVICE_ID = "storage_service_id"
    const val STORAGE_SERVICE_PROTO = "storage_service_proto"
    const val MENTION_SETTING = "mention_setting"
    const val CALL_NOTIFICATION_SETTING = "call_notification_setting"
    const val REPLY_NOTIFICATION_SETTING = "reply_notification_setting"
    const val CAPABILITIES = "capabilities"
    const val LAST_SESSION_RESET = "last_session_reset"
    const val WALLPAPER = "wallpaper"
    const val WALLPAPER_URI = "wallpaper_uri"
    const val ABOUT = "about"
    const val ABOUT_EMOJI = "about_emoji"
    const val EXTRAS = "extras"
    const val GROUPS_IN_COMMON = "groups_in_common"
    const val AVATAR_COLOR = "avatar_color"
    const val CHAT_COLORS = "chat_colors"
    const val CUSTOM_CHAT_COLORS_ID = "custom_chat_colors_id"
    const val BADGES = "badges"
    const val NEEDS_PNI_SIGNATURE = "needs_pni_signature"
    const val REPORTING_TOKEN = "reporting_token"
    const val PHONE_NUMBER_SHARING = "phone_number_sharing"
    const val PHONE_NUMBER_DISCOVERABLE = "phone_number_discoverable"
    const val PNI_SIGNATURE_VERIFIED = "pni_signature_verified"
    const val NICKNAME_GIVEN_NAME = "nickname_given_name"
    const val NICKNAME_FAMILY_NAME = "nickname_family_name"
    const val NICKNAME_JOINED_NAME = "nickname_joined_name"
    const val NOTE = "note"
    const val SHARED_GIVEN_NAME = "shared_given_name"
    const val SHARED_FAMILY_NAME = "shared_family_name"

    const val SEARCH_PROFILE_NAME = "search_signal_profile"
    const val SORT_NAME = "sort_name"
    const val IDENTITY_STATUS = "identity_status"
    const val IDENTITY_KEY = "identity_key"
    const val KEY_TRANSPARENCY_DATA = "key_transparency_data"
    const val UNREAD_REMINDER = "unread_reminder"

    @JvmField
    val CREATE_TABLE =
      """
      CREATE TABLE $TABLE_NAME (
        $ID INTEGER PRIMARY KEY AUTOINCREMENT,
        $TYPE INTEGER DEFAULT ${RecipientType.INDIVIDUAL.id},
        $E164 TEXT UNIQUE DEFAULT NULL,
        $ACI_COLUMN TEXT UNIQUE DEFAULT NULL,
        $PNI_COLUMN TEXT UNIQUE DEFAULT NULL CHECK (pni LIKE 'PNI:%'),
        $USERNAME TEXT UNIQUE DEFAULT NULL,
        $EMAIL TEXT UNIQUE DEFAULT NULL,
        $GROUP_ID TEXT UNIQUE DEFAULT NULL,
        $DISTRIBUTION_LIST_ID INTEGER DEFAULT NULL,
        $CALL_LINK_ROOM_ID TEXT DEFAULT NULL,
        $REGISTERED INTEGER DEFAULT ${RegisteredState.UNKNOWN.id},
        $UNREGISTERED_TIMESTAMP INTEGER DEFAULT 0,
        $BLOCKED INTEGER DEFAULT 0,
        $HIDDEN INTEGER DEFAULT 0,
        $PROFILE_KEY TEXT DEFAULT NULL, 
        $EXPIRING_PROFILE_KEY_CREDENTIAL TEXT DEFAULT NULL, 
        $PROFILE_SHARING INTEGER DEFAULT 0, 
        $PROFILE_GIVEN_NAME TEXT DEFAULT NULL, 
        $PROFILE_FAMILY_NAME TEXT DEFAULT NULL, 
        $PROFILE_JOINED_NAME TEXT DEFAULT NULL, 
        $PROFILE_AVATAR TEXT DEFAULT NULL, 
        $LAST_PROFILE_FETCH INTEGER DEFAULT 0, 
        $SYSTEM_GIVEN_NAME TEXT DEFAULT NULL, 
        $SYSTEM_FAMILY_NAME TEXT DEFAULT NULL, 
        $SYSTEM_JOINED_NAME TEXT DEFAULT NULL, 
        $SYSTEM_NICKNAME TEXT DEFAULT NULL,
        $SYSTEM_PHOTO_URI TEXT DEFAULT NULL, 
        $SYSTEM_PHONE_LABEL TEXT DEFAULT NULL, 
        $SYSTEM_PHONE_TYPE INTEGER DEFAULT -1, 
        $SYSTEM_CONTACT_URI TEXT DEFAULT NULL, 
        $SYSTEM_INFO_PENDING INTEGER DEFAULT 0, 
        $NOTIFICATION_CHANNEL TEXT DEFAULT NULL, 
        $MESSAGE_RINGTONE TEXT DEFAULT NULL, 
        $MESSAGE_VIBRATE INTEGER DEFAULT ${VibrateState.DEFAULT.id}, 
        $CALL_RINGTONE TEXT DEFAULT NULL, 
        $CALL_VIBRATE INTEGER DEFAULT ${VibrateState.DEFAULT.id}, 
        $MUTE_UNTIL INTEGER DEFAULT 0, 
        $MESSAGE_EXPIRATION_TIME INTEGER DEFAULT 0,
        $SEALED_SENDER_MODE INTEGER DEFAULT 0, 
        $STORAGE_SERVICE_ID TEXT UNIQUE DEFAULT NULL, 
        $STORAGE_SERVICE_PROTO TEXT DEFAULT NULL,
        $MENTION_SETTING INTEGER DEFAULT ${NotificationSetting.SYSTEM_DEFAULT.id},
        $CAPABILITIES INTEGER DEFAULT 0,
        $LAST_SESSION_RESET BLOB DEFAULT NULL,
        $WALLPAPER BLOB DEFAULT NULL,
        $WALLPAPER_URI TEXT DEFAULT NULL,
        $ABOUT TEXT DEFAULT NULL,
        $ABOUT_EMOJI TEXT DEFAULT NULL,
        $EXTRAS BLOB DEFAULT NULL,
        $GROUPS_IN_COMMON INTEGER DEFAULT 0,
        $AVATAR_COLOR TEXT DEFAULT NULL, 
        $CHAT_COLORS BLOB DEFAULT NULL,
        $CUSTOM_CHAT_COLORS_ID INTEGER DEFAULT 0,
        $BADGES BLOB DEFAULT NULL,
        $NEEDS_PNI_SIGNATURE INTEGER DEFAULT 0,
        $REPORTING_TOKEN BLOB DEFAULT NULL,
        $PHONE_NUMBER_SHARING INTEGER DEFAULT ${PhoneNumberSharingState.UNKNOWN.id},
        $PHONE_NUMBER_DISCOVERABLE INTEGER DEFAULT ${PhoneNumberDiscoverableState.UNKNOWN.id},
        $PNI_SIGNATURE_VERIFIED INTEGER DEFAULT 0,
        $NICKNAME_GIVEN_NAME TEXT DEFAULT NULL,
        $NICKNAME_FAMILY_NAME TEXT DEFAULT NULL,
        $NICKNAME_JOINED_NAME TEXT DEFAULT NULL,
        $NOTE TEXT DEFAULT NULL,
        $MESSAGE_EXPIRATION_TIME_VERSION INTEGER DEFAULT 1 NOT NULL,
        $KEY_TRANSPARENCY_DATA BLOB DEFAULT NULL,
        $CALL_NOTIFICATION_SETTING INTEGER DEFAULT ${NotificationSetting.SYSTEM_DEFAULT.id},
        $REPLY_NOTIFICATION_SETTING INTEGER DEFAULT ${NotificationSetting.SYSTEM_DEFAULT.id},
        $BLOCKED_AT INTEGER DEFAULT 0,
        $UNREAD_REMINDER INTEGER DEFAULT ${NotificationSetting.SYSTEM_DEFAULT.id},
        $SHARED_GIVEN_NAME TEXT DEFAULT NULL,
        $SHARED_FAMILY_NAME TEXT DEFAULT NULL,
        $HIDDEN_AT INTEGER DEFAULT 0,
        $PROFILE_ETAG BLOB DEFAULT NULL
      )
      """

    val CREATE_INDEXS = arrayOf(
      "CREATE INDEX IF NOT EXISTS recipient_type_index ON $TABLE_NAME ($TYPE);",
      "CREATE INDEX IF NOT EXISTS recipient_aci_profile_key_index ON $TABLE_NAME ($ACI_COLUMN, $PROFILE_KEY) WHERE $ACI_COLUMN NOT NULL AND $PROFILE_KEY NOT NULL",
      "CREATE UNIQUE INDEX recipient_username_unique_nocase ON recipient(username COLLATE NOCASE)"
    )

    private val RECIPIENT_PROJECTION: Array<String> = arrayOf(
      ID,
      TYPE,
      E164,
      ACI_COLUMN,
      PNI_COLUMN,
      USERNAME,
      EMAIL,
      GROUP_ID,
      DISTRIBUTION_LIST_ID,
      CALL_LINK_ROOM_ID,
      REGISTERED,
      BLOCKED,
      BLOCKED_AT,
      HIDDEN,
      HIDDEN_AT,
      PROFILE_KEY,
      EXPIRING_PROFILE_KEY_CREDENTIAL,
      PROFILE_SHARING,
      PROFILE_GIVEN_NAME,
      PROFILE_FAMILY_NAME,
      PROFILE_AVATAR,
      LAST_PROFILE_FETCH,
      SYSTEM_GIVEN_NAME,
      SYSTEM_FAMILY_NAME,
      SYSTEM_JOINED_NAME,
      SYSTEM_PHOTO_URI,
      SYSTEM_PHONE_LABEL,
      SYSTEM_PHONE_TYPE,
      SYSTEM_CONTACT_URI,
      NOTIFICATION_CHANNEL,
      MESSAGE_RINGTONE,
      MESSAGE_VIBRATE,
      CALL_RINGTONE,
      CALL_VIBRATE,
      MUTE_UNTIL,
      MESSAGE_EXPIRATION_TIME,
      MESSAGE_EXPIRATION_TIME_VERSION,
      SEALED_SENDER_MODE,
      STORAGE_SERVICE_ID,
      MENTION_SETTING,
      CALL_NOTIFICATION_SETTING,
      REPLY_NOTIFICATION_SETTING,
      UNREAD_REMINDER,
      CAPABILITIES,
      WALLPAPER,
      WALLPAPER_URI,
      ABOUT,
      ABOUT_EMOJI,
      EXTRAS,
      GROUPS_IN_COMMON,
      AVATAR_COLOR,
      CHAT_COLORS,
      CUSTOM_CHAT_COLORS_ID,
      BADGES,
      NEEDS_PNI_SIGNATURE,
      REPORTING_TOKEN,
      PHONE_NUMBER_SHARING,
      NICKNAME_GIVEN_NAME,
      NICKNAME_FAMILY_NAME,
      NOTE,
      SHARED_GIVEN_NAME,
      SHARED_FAMILY_NAME,
      KEY_TRANSPARENCY_DATA
    )

    private val ID_PROJECTION = arrayOf(ID)

    private val SEARCH_PROJECTION_WITHOUT_SELF_REMAP = arrayOf(
      ID,
      SYSTEM_JOINED_NAME,
      E164,
      EMAIL,
      SYSTEM_PHONE_LABEL,
      SYSTEM_PHONE_TYPE,
      REGISTERED,
      ABOUT,
      ABOUT_EMOJI,
      EXTRAS,
      GROUPS_IN_COMMON,
      "COALESCE(NULLIF($PROFILE_JOINED_NAME, ''), NULLIF($PROFILE_GIVEN_NAME, '')) AS $SEARCH_PROFILE_NAME",
      """
      LOWER(
        COALESCE(
          NULLIF($NICKNAME_JOINED_NAME, ''),
          NULLIF($NICKNAME_GIVEN_NAME, ''),
          NULLIF($SYSTEM_JOINED_NAME, ''),
          NULLIF($SYSTEM_GIVEN_NAME, ''),
          NULLIF($PROFILE_JOINED_NAME, ''),
          NULLIF($PROFILE_GIVEN_NAME, ''),
          NULLIF($SHARED_GIVEN_NAME, ''),
          NULLIF($SHARED_FAMILY_NAME, ''),
          NULLIF($USERNAME, '')
        )
      ) AS $SORT_NAME
      """
    )

    @JvmField
    val SEARCH_PROJECTION_NAMES = arrayOf(
      ID,
      SYSTEM_JOINED_NAME,
      E164,
      EMAIL,
      SYSTEM_PHONE_LABEL,
      SYSTEM_PHONE_TYPE,
      REGISTERED,
      ABOUT,
      ABOUT_EMOJI,
      EXTRAS,
      GROUPS_IN_COMMON,
      SEARCH_PROFILE_NAME,
      SORT_NAME
    )

    private val TYPED_RECIPIENT_PROJECTION: Array<String> = RECIPIENT_PROJECTION
      .map { columnName -> "$TABLE_NAME.$columnName" }
      .toTypedArray()

    @JvmField
    val TYPED_RECIPIENT_PROJECTION_NO_ID: Array<String> = TYPED_RECIPIENT_PROJECTION.copyOfRange(1, TYPED_RECIPIENT_PROJECTION.size)

    private val MENTION_SEARCH_PROJECTION = arrayOf(
      ID,
      """
      REPLACE(
        COALESCE(
          NULLIF($NICKNAME_JOINED_NAME, ''),
          NULLIF($NICKNAME_GIVEN_NAME, ''),
          NULLIF($SYSTEM_JOINED_NAME, ''), 
          NULLIF($SYSTEM_GIVEN_NAME, ''), 
          NULLIF($PROFILE_JOINED_NAME, ''), 
          NULLIF($PROFILE_GIVEN_NAME, ''),
          NULLIF($USERNAME, ''),
          NULLIF($E164, '')
        ),
        ' ',
        ''
      ) AS $SORT_NAME
      """
    )

    /** Used as a placeholder recipient for self during migrations when self isn't yet available. */
    private val PLACEHOLDER_SELF_ID = -2L

    @JvmStatic
    fun maskCapabilitiesToLong(capabilities: SignalServiceProfile.Capabilities): Long {
      var value: Long = 0
      value = Bitmask.update(value, Capabilities.STORAGE_SERVICE_ENCRYPTION_V2, Capabilities.BIT_LENGTH, Recipient.Capability.fromBoolean(capabilities.storageServiceEncryptionV2).serialize().toLong())
      value = Bitmask.update(value, Capabilities.USERNAME_SYNC_MESSAGES, Capabilities.BIT_LENGTH, Recipient.Capability.fromBoolean(capabilities.usernameSyncMessages).serialize().toLong())
      value = Bitmask.update(value, Capabilities.OPTIONAL_PHONE_NUMBER, Capabilities.BIT_LENGTH, Recipient.Capability.fromBoolean(capabilities.optionalPhoneNumber).serialize().toLong())
      value = Bitmask.update(value, Capabilities.REPLY_PRIVATELY, Capabilities.BIT_LENGTH, Recipient.Capability.fromBoolean(capabilities.replyPrivately).serialize().toLong())
      value = Bitmask.update(value, Capabilities.ADMIN_REMOVE_AND_DELETE, Capabilities.BIT_LENGTH, Recipient.Capability.fromBoolean(capabilities.adminRemoveAndDelete).serialize().toLong())
      return value
    }

    fun insertDeletedContactAtCreationTime(db: SQLiteDatabase): Long {
      return db.insert(TABLE_NAME, null, contentValuesOf(TYPE to RecipientType.DELETED_CONTACT.id, ACI_COLUMN to ACI.DELETED_CONTACT.toString()))
    }
  }

  fun getByE164(e164: String): Optional<RecipientId> {
    return getByColumn(E164, e164)
  }

  fun getByGroupId(groupId: GroupId): Optional<RecipientId> {
    return getByColumn(GROUP_ID, groupId.toString())
  }

  fun getByServiceId(serviceId: ServiceId): Optional<RecipientId> {
    return when (serviceId) {
      is ACI -> getByAci(serviceId)
      is PNI -> getByPni(serviceId)
    }
  }

  fun getByAci(aci: ACI): Optional<RecipientId> {
    return getByColumn(ACI_COLUMN, aci.toString())
  }

  fun getByPni(pni: PNI): Optional<RecipientId> {
    return getByColumn(PNI_COLUMN, pni.toString())
  }

  fun getByUsername(username: String): Optional<RecipientId> {
    return readableDatabase
      .select(ID)
      .from(TABLE_NAME)
      .where("$USERNAME = ? COLLATE NOCASE", username)
      .run()
      .readToSingleObject { cursor ->
        Optional.of(RecipientId.from(cursor.requireLong(ID)))
      } ?: Optional.empty()
  }

  fun getByCallLinkRoomId(callLinkRoomId: CallLinkRoomId): Optional<RecipientId> {
    return getByColumn(CALL_LINK_ROOM_ID, callLinkRoomId.serialize())
  }

  fun isAssociated(serviceId: ServiceId, pni: PNI): Boolean {
    return readableDatabase.exists(TABLE_NAME).where("$ACI_COLUMN = ? AND $PNI_COLUMN = ?", serviceId.toString(), pni.toString()).run()
  }

  fun getByE164IfRegisteredAndDiscoverable(e164: String): RecipientId? {
    return readableDatabase
      .select(ID)
      .from(TABLE_NAME)
      .where("$E164 = ? AND $REGISTERED = ${RegisteredState.REGISTERED.id} AND $PHONE_NUMBER_DISCOVERABLE = ${PhoneNumberDiscoverableState.DISCOVERABLE.id} AND ($PNI_COLUMN NOT NULL OR $ACI_COLUMN NOT NULL)", e164)
      .run()
      .readToSingleObject { RecipientId.from(it.requireLong(ID)) }
  }

  @JvmOverloads
  fun getAndPossiblyMerge(serviceId: ServiceId?, e164: String?, changeSelf: Boolean = false): RecipientId {
    require(serviceId != null || e164 != null) { "Must provide an ACI or E164!" }
    return when (serviceId) {
      is ACI -> getAndPossiblyMerge(aci = serviceId, pni = null, e164 = e164, pniVerified = false, changeSelf = changeSelf)
      is PNI -> getAndPossiblyMerge(aci = null, pni = serviceId, e164 = e164, pniVerified = false, changeSelf = changeSelf)
      else -> getAndPossiblyMerge(aci = null, pni = null, e164 = e164, pniVerified = false, changeSelf = changeSelf)
    }
  }

  /**
   * Gets and merges a (serviceId, pni, e164) tuple, doing merges/updates as needed, and giving you back the final RecipientId.
   * It is assumed that the tuple is verified. Do not give this method an untrusted association.
   */
  fun getAndPossiblyMergePnpVerified(aci: ACI?, pni: PNI?, e164: String?): RecipientId {
    return getAndPossiblyMerge(aci = aci, pni = pni, e164 = e164, pniVerified = true, changeSelf = false)
  }

  @VisibleForTesting
  fun getAndPossiblyMerge(aci: ACI?, pni: PNI?, e164: String?, pniVerified: Boolean = false, changeSelf: Boolean = false): RecipientId {
    require(aci != null || pni != null || e164 != null) { "Must provide an ACI, PNI, or E164!" }

    // To avoid opening a transaction and doing extra reads, we start with a single read that checks if all of the fields already match a single recipient
    val singleMatch: RecipientId? = getRecipientIdIfAllFieldsMatch(aci, pni, e164)
    if (singleMatch != null) {
      return singleMatch
    }

    Log.d(TAG, "[getAndPossiblyMerge] Requires a transaction.")
    val e164 = e164?.let { SignalE164Util.formatAsE164(it) }
    require(aci != null || pni != null || e164 != null) { "E164 was improperly formatted!" }

    val db = writableDatabase
    lateinit var result: ProcessPnpTupleResult

    db.withinTransaction {
      result = processPnpTuple(e164 = e164, pni = pni, aci = aci, pniVerified = pniVerified, changeSelf = changeSelf)

      if (result.operations.isNotEmpty() || result.requiredInsert) {
        Log.i(TAG, "[getAndPossiblyMerge] ($aci, $pni, $e164) BreadCrumbs: ${result.breadCrumbs}, Operations: ${result.operations}, RequiredInsert: ${result.requiredInsert}, FinalId: ${result.finalId}")
      }

      db.runPostSuccessfulTransaction {
        if (result.affectedIds.isNotEmpty()) {
          result.affectedIds.forEach { AppDependencies.databaseObserver.notifyRecipientChanged(it) }
          RetrieveProfileJob.enqueue(result.affectedIds, skipDebounce = true)
        }

        if (result.oldIds.isNotEmpty()) {
          result.oldIds.forEach { oldId ->
            Recipient.live(oldId).refresh(result.finalId)
            AppDependencies.recipientCache.remap(oldId, result.finalId)
          }
        }

        if (result.affectedIds.isNotEmpty() || result.oldIds.isNotEmpty()) {
          StorageSyncHelper.scheduleSyncForDataChange()
          RecipientIds.clearCache()
        }
      }
    }

    return result.finalId
  }

  fun getAllServiceIdProfileKeyPairs(): Map<ServiceId, ProfileKey> {
    val serviceIdToProfileKey: MutableMap<ServiceId, ProfileKey> = mutableMapOf()

    readableDatabase
      .select(ACI_COLUMN, PROFILE_KEY)
      .from(TABLE_NAME)
      .where("$ACI_COLUMN NOT NULL AND $PROFILE_KEY NOT NULL")
      .run()
      .use { cursor ->
        while (cursor.moveToNext()) {
          val aci: ACI? = ACI.parseOrNull(cursor.requireString(ACI_COLUMN))
          val profileKey: ProfileKey? = ProfileKeyUtil.profileKeyOrNull(cursor.requireString(PROFILE_KEY))

          if (aci != null && profileKey != null) {
            serviceIdToProfileKey[aci] = profileKey
          }
        }
      }

    return serviceIdToProfileKey
  }

  fun getOrInsertFromServiceId(serviceId: ServiceId): RecipientId {
    return getAndPossiblyMerge(serviceId = serviceId, e164 = null)
  }

  fun getOrInsertFromE164(e164: String): RecipientId {
    return getAndPossiblyMerge(serviceId = null, e164 = e164)
  }

  fun getOrInsertFromEmail(email: String): RecipientId {
    return getOrInsertByColumn(EMAIL, email).recipientId
  }

  @JvmOverloads
  fun getOrInsertFromDistributionListId(distributionListId: DistributionListId, storageId: ByteArray? = null): RecipientId {
    return getOrInsertByColumn(
      DISTRIBUTION_LIST_ID,
      distributionListId.serialize(),
      ContentValues().apply {
        put(TYPE, RecipientType.DISTRIBUTION_LIST.id)
        put(DISTRIBUTION_LIST_ID, distributionListId.serialize())
        put(STORAGE_SERVICE_ID, Base64.encodeWithPadding(storageId ?: StorageSyncHelper.generateKey()))
        put(PROFILE_SHARING, 1)
      }
    ).recipientId
  }

  fun getOrInsertFromCallLinkRoomId(callLinkRoomId: CallLinkRoomId, storageId: ByteArray? = null): RecipientId {
    return getOrInsertByColumn(
      CALL_LINK_ROOM_ID,
      callLinkRoomId.serialize(),
      contentValuesOf(
        TYPE to RecipientType.CALL_LINK.id,
        CALL_LINK_ROOM_ID to callLinkRoomId.serialize(),
        STORAGE_SERVICE_ID to Base64.encodeWithPadding(storageId ?: StorageSyncHelper.generateKey()),
        PROFILE_SHARING to 1
      )
    ).recipientId
  }

  fun getDistributionListRecipientIds(): List<RecipientId> {
    val recipientIds = mutableListOf<RecipientId>()
    readableDatabase.query(TABLE_NAME, arrayOf(ID), "$DISTRIBUTION_LIST_ID is not NULL", null, null, null, null).use { cursor ->
      while (cursor != null && cursor.moveToNext()) {
        recipientIds.add(RecipientId.from(CursorUtil.requireLong(cursor, ID)))
      }
    }

    return recipientIds
  }

  fun getOrInsertFromGroupId(groupId: GroupId): RecipientId {
    var existing = getByGroupId(groupId)

    if (existing.isPresent) {
      return existing.get()
    } else if (groupId.isV1 && groups.groupExists(groupId.requireV1().deriveV2MigrationGroupId())) {
      throw LegacyGroupInsertException(groupId)
    } else {
      val values = ContentValues().apply {
        put(GROUP_ID, groupId.toString())
        put(AVATAR_COLOR, AvatarColorHash.forGroupId(groupId).serialize())
        if (groupId.isMms) {
          put(TYPE, RecipientType.MMS.id)
        } else {
          put(TYPE, if (groupId.isV2) RecipientType.GV2.id else RecipientType.GV1.id)
          put(STORAGE_SERVICE_ID, Base64.encodeWithPadding(StorageSyncHelper.generateKey()))
        }
      }

      val id = writableDatabase.insert(TABLE_NAME, null, values)
      if (id < 0) {
        existing = getByColumn(GROUP_ID, groupId.toString())
        if (existing.isPresent) {
          return existing.get()
        } else if (groupId.isV1 && groups.groupExists(groupId.requireV1().deriveV2MigrationGroupId())) {
          throw LegacyGroupInsertException(groupId)
        } else {
          throw AssertionError("Failed to insert recipient!")
        }
      } else {
        val recipientId = RecipientId.from(id)
        Log.i(TAG, "Group $groupId was newly-inserted as $recipientId")

        return recipientId
      }
    }
  }

  /**
   * See [Recipient.externalPossiblyMigratedGroup].
   */
  fun getOrInsertFromPossiblyMigratedGroupId(groupId: GroupId): RecipientId {
    val db = writableDatabase
    db.beginTransaction()

    try {
      val existing = getByColumn(GROUP_ID, groupId.toString())
      if (existing.isPresent) {
        db.setTransactionSuccessful()
        return existing.get()
      }

      if (groupId.isV1) {
        val v2 = getByGroupId(groupId.requireV1().deriveV2MigrationGroupId())
        if (v2.isPresent) {
          db.setTransactionSuccessful()
          return v2.get()
        }
      }

      val id = getOrInsertFromGroupId(groupId)
      db.setTransactionSuccessful()
      return id
    } finally {
      db.endTransaction()
    }
  }

  fun getAll(): RecipientIterator {
    val cursor = readableDatabase
      .select()
      .from(TABLE_NAME)
      .run()

    return RecipientIterator(context, cursor)
  }

  /**
   * Only call once to create initial release channel recipient.
   */
  fun insertReleaseChannelRecipient(): RecipientId {
    val values = ContentValues().apply {
      put(AVATAR_COLOR, AvatarColor.random().serialize())
    }

    val id = writableDatabase.insert(TABLE_NAME, null, values)
    if (id < 0) {
      throw AssertionError("Failed to insert recipient!")
    } else {
      return GetOrInsertResult(RecipientId.from(id), true).recipientId
    }
  }

  fun getBlocked(): List<RecipientRecord> {
    return readableDatabase
      .select()
      .from(TABLE_NAME)
      .where("$BLOCKED = 1")
      .run()
      .readToList { RecipientTableCursorUtil.getRecord(context, it) }
  }

  /**
   * Everyone who is hidden, mapped to when they were hidden. The time is 0 if it's unknown.
   */
  fun getHiddenIdsWithTimestamps(): Map<RecipientId, Long> {
    return readableDatabase
      .select(ID, HIDDEN_AT)
      .from(TABLE_NAME)
      .where("$HIDDEN != ? AND $TYPE = ?", Recipient.HiddenState.NOT_HIDDEN.serialize(), RecipientType.INDIVIDUAL.id)
      .run()
      .readToMap { RecipientId.from(it.requireLong(ID)) to it.requireLong(HIDDEN_AT) }
  }

  fun getHiddenCount(): Int {
    return readableDatabase
      .select("COUNT(*)")
      .from(TABLE_NAME)
      .where("$HIDDEN != ? AND $TYPE = ?", Recipient.HiddenState.NOT_HIDDEN.serialize(), RecipientType.INDIVIDUAL.id)
      .run()
      .readToSingleInt()
  }

  fun readerForBlocked(cursor: Cursor): RecipientReader {
    return RecipientReader(cursor)
  }

  fun getRecipientsWithNotificationChannels(): List<RecipientNotificationData> {
    return readableDatabase
      .select(ID, NOTIFICATION_CHANNEL)
      .from(TABLE_NAME)
      .where("$NOTIFICATION_CHANNEL NOT NULL")
      .run()
      .readToList { RecipientNotificationData(RecipientId.from(it.requireLong(ID)), it.requireNonNullString(NOTIFICATION_CHANNEL)) }
  }

  fun getExistingRecords(ids: Collection<RecipientId>): Map<RecipientId, RecipientRecord> {
    val query = SqlUtil.buildFastCollectionQuery(
      column = ID,
      values = ids.map { it.serialize() }
    )

    val foundRecords = readableDatabase
      .select()
      .from(TABLE_NAME)
      .where(query.where, query.whereArgs)
      .run()
      .readToList { cursor -> RecipientTableCursorUtil.getRecord(context, cursor) }

    val foundIds = foundRecords.map { record -> record.id }
    val remappedRecords = ids.filterNot { it in foundIds }.mapNotNull { findRemappedIdRecord(it) }

    return (foundRecords + remappedRecords).associateBy { it.id }
  }

  /**
   * Returns recipient records eligible for a profile fetch.
   * - Must have a service id (ACI or PNI)
   * - Last profile fetch must be before [debounceThreshold] if non-null
   * - Unregistered recipients' last profile fetch must be before [unregisteredDebounceThreshold] if non-null
   */
  fun getRecordsForProfileFetch(ids: Collection<RecipientId>, debounceThreshold: Duration?, unregisteredDebounceThreshold: Duration?): List<RecipientRecord> {
    if (ids.isEmpty()) {
      return emptyList()
    }

    val debounceClause = if (debounceThreshold != null) " ($LAST_PROFILE_FETCH < ${debounceThreshold.inWholeMilliseconds}) AND " else ""
    val unregisteredDebounceClause = if (unregisteredDebounceThreshold != null) " ($REGISTERED != ${RegisteredState.NOT_REGISTERED.id} OR $LAST_PROFILE_FETCH < ${unregisteredDebounceThreshold.inWholeMilliseconds}) AND " else ""
    val prefix = "($ACI_COLUMN NOT NULL OR $PNI_COLUMN NOT NULL) AND $debounceClause$unregisteredDebounceClause"
    val idQuery = SqlUtil.buildFastCollectionQuery(ID, ids, prefix)

    return readableDatabase
      .select()
      .from(TABLE_NAME)
      .where(idQuery.where, idQuery.whereArgs)
      .run()
      .readToList { cursor -> RecipientTableCursorUtil.getRecord(context, cursor) }
  }

  fun getRecord(id: RecipientId): RecipientRecord {
    val query = "$ID = ?"
    val args = arrayOf(id.serialize())

    readableDatabase.query(TABLE_NAME, RECIPIENT_PROJECTION, query, args, null, null, null).use { cursor ->
      return if (cursor != null && cursor.moveToNext()) {
        RecipientTableCursorUtil.getRecord(context, cursor)
      } else {
        findRemappedIdRecordOrThrow(id)
      }
    }
  }

  private fun findRemappedIdRecord(id: RecipientId): RecipientRecord? {
    val remapped = RemappedRecords.getInstance().getRecipient(id)

    return if (remapped.isPresent) {
      Log.w(TAG, "Missing recipient for $id, but found it in the remapped records as ${remapped.get()}")
      getRecord(remapped.get())
    } else {
      null
    }
  }

  private fun findRemappedIdRecordOrThrow(id: RecipientId): RecipientRecord {
    return findRemappedIdRecord(id) ?: throw MissingRecipientException(id)
  }

  fun getRecordForSync(id: RecipientId): RecipientRecord? {
    val query = "$TABLE_NAME.$ID = ?"
    val args = arrayOf(id.serialize())
    val recordForSync = getRecordForSync(query, args)

    if (recordForSync.isEmpty()) {
      return null
    }

    if (recordForSync.size > 1) {
      throw AssertionError()
    }

    return recordForSync[0]
  }

  fun getByStorageId(storageId: ByteArray): RecipientRecord? {
    val result = getRecordForSync("$TABLE_NAME.$STORAGE_SERVICE_ID = ?", arrayOf(Base64.encodeWithPadding(storageId)))

    return if (result.isNotEmpty()) {
      result[0]
    } else {
      null
    }
  }

  fun markNeedsSyncWithoutRefresh(recipientIds: Collection<RecipientId>) {
    val db = writableDatabase
    db.beginTransaction()
    try {
      for (recipientId in recipientIds) {
        rotateStorageId(recipientId)
      }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
  }

  fun markNeedsSync(recipientIds: Collection<RecipientId>) {
    writableDatabase
      .withinTransaction {
        for (recipientId in recipientIds) {
          markNeedsSync(recipientId)
        }
      }
  }

  fun markNeedsSync(recipientId: RecipientId) {
    rotateStorageId(recipientId)
    AppDependencies.databaseObserver.notifyRecipientChanged(recipientId)
  }

  fun markAllSystemContactsNeedsSync() {
    writableDatabase.withinTransaction { db ->
      db
        .select(ID)
        .from(TABLE_NAME)
        .where("$SYSTEM_CONTACT_URI NOT NULL")
        .run()
        .use { cursor ->
          while (cursor.moveToNext()) {
            rotateStorageId(RecipientId.from(cursor.requireLong(ID)))
          }
        }
    }
  }

  fun markAllGV2NeedsSync() {
    writableDatabase.withinTransaction { db ->
      db
        .select(ID)
        .from(TABLE_NAME)
        .where("$TYPE = ? AND $STORAGE_SERVICE_ID NOT NULL", RecipientType.GV2.id)
        .run()
        .use { cursor ->
          while (cursor.moveToNext()) {
            rotateStorageId(RecipientId.from(cursor.requireLong(ID)))
          }
        }
    }
  }

  fun applyStorageIdUpdates(storageIds: Map<RecipientId, StorageId>) {
    val db = writableDatabase
    db.beginTransaction()
    try {
      val query = "$ID = ?"
      for ((key, value) in storageIds) {
        val values = ContentValues().apply {
          put(STORAGE_SERVICE_ID, Base64.encodeWithPadding(value.raw))
        }
        db.update(TABLE_NAME, values, query, arrayOf(key.serialize()))
      }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }

    for (id in storageIds.keys) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun applyStorageSyncContactInsert(insert: SignalContactRecord, rotateProfileKeyOnBlock: Boolean): Boolean {
    val db = writableDatabase
    val threadDatabase = threads
    val values = getValuesForStorageContact(insert, true)
    val id = db.insertWithOnConflict(TABLE_NAME, null, values, SQLiteDatabase.CONFLICT_IGNORE)

    val recipientId: RecipientId
    if (id < 0) {
      Log.w(TAG, "[applyStorageSyncContactInsert] Failed to insert. Possibly merging.")
      recipientId = getAndPossiblyMerge(aci = ACI.parseOrNull(insert.proto.aci, insert.proto.aciBinary), pni = PNI.parseOrNull(insert.proto.pni, insert.proto.pniBinary), e164 = insert.proto.e164.nullIfBlank(), pniVerified = insert.proto.pniSignatureVerified)
      resolvePotentialUsernameConflicts(values.getAsString(USERNAME), recipientId)

      values.putNull(PROFILE_ETAG)
      db.update(TABLE_NAME, values, ID_WHERE, SqlUtil.buildArgs(recipientId))
    } else {
      recipientId = RecipientId.from(id)
    }

    val profileKeyRotated = if (insert.proto.blocked) {
      RecipientUtil.updateProfileSharingAfterBlock(Recipient.resolved(recipientId), rotateProfileKeyOnBlock)
    } else {
      false
    }

    if (insert.proto.identityKey.isNotEmpty() && (insert.proto.signalAci != null || insert.proto.signalPni != null)) {
      try {
        val serviceId: ServiceId = insert.proto.signalAci ?: insert.proto.signalPni!!
        val identityKey = IdentityKey(insert.proto.identityKey.toByteArray(), 0)
        identities.updateIdentityAfterSync(serviceId.toString(), recipientId, identityKey, StorageSyncModels.remoteToLocalIdentityStatus(insert.proto.identityState))
      } catch (e: InvalidKeyException) {
        Log.w(TAG, "Failed to process identity key during insert! Skipping.", e)
      }
    }

    updateExtras(recipientId) {
      it.hideStory(insert.proto.hideStory)
    }

    threadDatabase.applyStorageSyncUpdate(recipientId, insert)

    return profileKeyRotated
  }

  fun applyStorageSyncContactUpdate(update: StorageRecordUpdate<SignalContactRecord>, rotateProfileKeyOnBlock: Boolean): Boolean {
    val db = writableDatabase
    val identityStore = AppDependencies.protocolStore.aci().identities()
    val values = getValuesForStorageContact(update.new, false)
    if (StorageSyncHelper.profileFieldsChanged(update)) {
      values.putNull(PROFILE_ETAG)
    }

    try {
      val updateCount = db.update(TABLE_NAME, values, "$STORAGE_SERVICE_ID = ?", arrayOf(Base64.encodeWithPadding(update.old.id.raw)))
      if (updateCount < 1) {
        throw AssertionError("Had an update, but it didn't match any rows!")
      }
    } catch (e: SQLiteConstraintException) {
      Log.w(TAG, "[applyStorageSyncContactUpdate] Failed to update a user by storageId.")
      var recipientId = getByColumn(STORAGE_SERVICE_ID, Base64.encodeWithPadding(update.old.id.raw)).get()

      Log.w(TAG, "[applyStorageSyncContactUpdate] Found user $recipientId. Possibly merging.")
      recipientId = getAndPossiblyMerge(aci = ACI.parseOrNull(update.new.proto.aci, update.new.proto.aciBinary), pni = PNI.parseOrNull(update.new.proto.pni, update.new.proto.pniBinary), e164 = update.new.proto.e164.nullIfBlank(), pniVerified = update.new.proto.pniSignatureVerified)

      Log.w(TAG, "[applyStorageSyncContactUpdate] Merged into $recipientId")
      resolvePotentialUsernameConflicts(values.getAsString(USERNAME), recipientId)

      db.update(TABLE_NAME, values, ID_WHERE, SqlUtil.buildArgs(recipientId))
    }

    val recipientId = getByStorageKeyOrThrow(update.new.id.raw)
    if (StorageSyncHelper.profileKeyChanged(update)) {
      val clearValues = ContentValues(1).apply {
        putNull(EXPIRING_PROFILE_KEY_CREDENTIAL)
      }
      db.update(TABLE_NAME, clearValues, ID_WHERE, SqlUtil.buildArgs(recipientId))
    }

    val profileKeyRotated = if (update.new.proto.blocked && !update.old.proto.blocked) {
      RecipientUtil.updateProfileSharingAfterBlock(Recipient.resolved(recipientId), rotateProfileKeyOnBlock)
    } else {
      false
    }

    try {
      val oldIdentityRecord = identityStore.getIdentityRecord(recipientId)
      if (update.new.proto.identityKey.isNotEmpty() && (update.new.proto.signalAci != null || update.new.proto.signalPni != null)) {
        val serviceId: ServiceId = update.new.proto.signalAci ?: update.new.proto.signalPni!!
        val identityKey = IdentityKey(update.new.proto.identityKey.toByteArray(), 0)
        identities.updateIdentityAfterSync(serviceId.toString(), recipientId, identityKey, StorageSyncModels.remoteToLocalIdentityStatus(update.new.proto.identityState))
      }

      val newIdentityRecord = identityStore.getIdentityRecord(recipientId)
      if (newIdentityRecord.isPresent && newIdentityRecord.get().verifiedStatus == VerifiedStatus.VERIFIED && (!oldIdentityRecord.isPresent || oldIdentityRecord.get().verifiedStatus != VerifiedStatus.VERIFIED)) {
        IdentityUtil.markIdentityVerified(context, Recipient.resolved(recipientId), true, true)
      } else if (newIdentityRecord.isPresent && newIdentityRecord.get().verifiedStatus != VerifiedStatus.VERIFIED && oldIdentityRecord.isPresent && oldIdentityRecord.get().verifiedStatus == VerifiedStatus.VERIFIED) {
        IdentityUtil.markIdentityVerified(context, Recipient.resolved(recipientId), false, true)
      }
    } catch (e: InvalidKeyException) {
      Log.w(TAG, "Failed to process identity key during update! Skipping.", e)
    }

    updateExtras(recipientId) {
      it.hideStory(update.new.proto.hideStory)
    }

    threads.applyStorageSyncUpdate(recipientId, update.new)
    AppDependencies.databaseObserver.notifyRecipientChanged(recipientId)

    return profileKeyRotated
  }

  private fun resolvePotentialUsernameConflicts(username: String?, recipientId: RecipientId) {
    if (username != null) {
      writableDatabase
        .update(TABLE_NAME)
        .values(USERNAME to null)
        .where("$USERNAME = ? COLLATE NOCASE AND $ID != ?", username, recipientId.serialize())
        .run()
    }
  }

  fun applyStorageSyncGroupV2Insert(insert: SignalGroupV2Record) {
    val masterKey = GroupMasterKey(insert.proto.masterKey.toByteArray())
    val groupId = GroupId.v2(masterKey)
    val values = getValuesForStorageGroupV2(insert, true)
    val verifiedNameHash: ByteArray? = insert.proto.verifiedNameHash.nullIfEmpty()?.toByteArray()

    val createdId = writableDatabase.withinTransaction {
      writableDatabase.insertOrThrow(TABLE_NAME, null, values)

      Log.i(TAG, "Creating restore placeholder for $groupId")
      groups.create(
        groupMasterKey = masterKey,
        groupState = DecryptedGroup(revision = GroupsV2StateProcessor.RESTORE_PLACEHOLDER_REVISION),
        groupSendEndorsements = null,
        verifiedNameHash = verifiedNameHash
      )
    }

    if (createdId == null) {
      Log.w(TAG, "Unable to create restore placeholder for $groupId, group already exists")
      groups.setVerifiedGroupNameHash(groupId, verifiedNameHash)
    }

    groups.setShowAsStoryState(groupId, insert.proto.storySendMode.toShowAsStoryState())

    val recipient = Recipient.externalGroupExact(groupId)

    updateExtras(recipient.id) {
      it.hideStory(insert.proto.hideStory)
    }

    Log.i(TAG, "Scheduling request for latest group info for $groupId")
    AppDependencies.jobManager.add(RequestGroupV2InfoJob(groupId))
    threads.applyStorageSyncUpdate(recipient.id, insert)
    AppDependencies.databaseObserver.notifyRecipientChanged(recipient.id)
  }

  fun applyStorageSyncGroupV2Update(update: StorageRecordUpdate<SignalGroupV2Record>) {
    val values = getValuesForStorageGroupV2(update.new, false)

    val updateCount = writableDatabase.update(TABLE_NAME, values, "$STORAGE_SERVICE_ID = ?", arrayOf(Base64.encodeWithPadding(update.old.id.raw)))
    if (updateCount < 1) {
      throw AssertionError("Had an update, but it didn't match any rows!")
    }

    val masterKey = GroupMasterKey(update.old.proto.masterKey.toByteArray())
    val groupId = GroupId.v2(masterKey)
    val recipient = Recipient.externalGroupExact(groupId)

    updateExtras(recipient.id) {
      it.hideStory(update.new.proto.hideStory)
    }

    groups.setShowAsStoryState(groupId, update.new.proto.storySendMode.toShowAsStoryState())
    groups.setVerifiedGroupNameHash(groupId, update.new.proto.verifiedNameHash.nullIfEmpty()?.toByteArray())
    threads.applyStorageSyncUpdate(recipient.id, update.new)
    AppDependencies.databaseObserver.notifyRecipientChanged(recipient.id)

    if (update.old.proto.blocked && !update.new.proto.blocked) {
      groups.clearGroupIfLeftAndDeleted(recipient.id)
    }

    if (!update.old.proto.whitelisted && update.new.proto.whitelisted) {
      Log.i(TAG, "Profile sharing was enabled for $groupId via storage sync. Ensuring our profile key is up to date in the group.")
      AppDependencies.jobManager.add(GroupV2UpdateSelfProfileKeyJob.withQueueLimits(groupId))
    }
  }

  fun applyStorageSyncAccountUpdate(update: StorageRecordUpdate<SignalAccountRecord>) {
    val profileName = ProfileName.fromParts(update.new.proto.givenName, update.new.proto.familyName)
    val localKey = update.old.proto.profileKey.nullIfEmpty()?.toByteArray()?.let { ProfileKeyUtil.profileKeyOrNull(it) }
    val remoteKey = update.new.proto.profileKey.nullIfEmpty()?.toByteArray()?.let { ProfileKeyUtil.profileKeyOrNull(it) }
    val profileKey: String? = (remoteKey ?: localKey)?.let { Base64.encodeWithPadding(it.serialize()) }

    if (remoteKey == null) {
      Log.w(TAG, "Got an empty profile key while applying an account record update! The parsed local key is ${if (localKey != null) "present" else "not present"}. The raw local key is ${if (update.old.proto.profileKey.isNotEmpty()) "present" else "not present"}. The resulting key is ${if (profileKey != null) "present" else "not present"}.")
    }

    val values = ContentValues().apply {
      put(PROFILE_GIVEN_NAME, profileName.givenName)
      put(PROFILE_FAMILY_NAME, profileName.familyName)
      put(PROFILE_JOINED_NAME, profileName.toString())

      if (profileKey != null) {
        put(PROFILE_KEY, profileKey)
      } else {
        Log.w(TAG, "Avoided attempt to apply null profile key in account record update!")
      }

      put(USERNAME, update.new.proto.username.nullIfBlank())
      put(STORAGE_SERVICE_ID, Base64.encodeWithPadding(update.new.id.raw))

      if (SignalStore.account.isLinkedDevice) {
        StorageSyncModels.remoteToLocalAvatarColor(update.new.proto.avatarColor)?.let {
          put(AVATAR_COLOR, it.serialize())
        }
      }

      if (update.new.proto.hasUnknownFields()) {
        put(STORAGE_SERVICE_PROTO, Base64.encodeWithPadding(update.new.serializedUnknowns!!))
      } else {
        putNull(STORAGE_SERVICE_PROTO)
      }
    }

    if (update.new.proto.username.nullIfBlank() != null) {
      writableDatabase
        .update(TABLE_NAME)
        .values(USERNAME to null)
        .where("$USERNAME = ?", update.new.proto.username)
        .run()
    }

    val updateCount = writableDatabase.update(TABLE_NAME, values, "$STORAGE_SERVICE_ID = ?", arrayOf(Base64.encodeWithPadding(update.old.id.raw)))
    if (updateCount < 1) {
      throw AssertionError("Account update didn't match any rows!")
    }

    if (remoteKey != localKey) {
      Log.i(TAG, "Our own profile key was changed during a storage sync.", Throwable())
      ProfileUtil.handleSelfProfileKeyChange()
    }

    threads.applyStorageSyncUpdate(Recipient.self().id, update.new)
    Recipient.self().live().refresh()
  }

  /**
   * Removes storageIds from unregistered recipients who were unregistered before [unregisteredBefore].
   *
   * Never touches self: our own storageId backs the ACCOUNT record, so it always needs to be present. If self ever ends up with a stale
   * [UNREGISTERED_TIMESTAMP], clearing it here would leave us regenerating our storageId on every single storage sync.
   *
   * @return The number of rows affected.
   */
  fun removeStorageIdsFromOldUnregisteredRecipients(unregisteredBefore: Long): Int {
    return writableDatabase
      .update(TABLE_NAME)
      .values(STORAGE_SERVICE_ID to null)
      .where("$STORAGE_SERVICE_ID NOT NULL AND $ID != ${Recipient.self().id.toLong()} AND $UNREGISTERED_TIMESTAMP > 0 AND $UNREGISTERED_TIMESTAMP < ?", unregisteredBefore)
      .run()
  }

  /**
   * Removes storageIds from unregistered contacts that have storageIds in the provided collection. Never touches self, for the reasons
   * described in [removeStorageIdsFromOldUnregisteredRecipients].
   * @return The number of updated rows.
   */
  fun removeStorageIdsFromLocalOnlyUnregisteredRecipients(storageIds: Collection<StorageId>): Int {
    val values = contentValuesOf(STORAGE_SERVICE_ID to null)
    var updated = 0

    SqlUtil.buildCollectionQuery(STORAGE_SERVICE_ID, storageIds.map { Base64.encodeWithPadding(it.raw) }, "$ID != ${Recipient.self().id.toLong()} AND $UNREGISTERED_TIMESTAMP > 0 AND")
      .forEach {
        updated += writableDatabase.update(TABLE_NAME, values, it.where, it.whereArgs)
      }

    return updated
  }

  /**
   * Takes a mapping of old->new phone numbers and updates the table to match.
   * Intended to be used to handle changing number formats.
   */
  fun rewritePhoneNumbers(mapping: Map<String, String>) {
    if (mapping.isEmpty()) return

    Log.i(TAG, "Rewriting ${mapping.size} phone numbers.")

    writableDatabase.withinTransaction {
      for ((originalE164, updatedE164) in mapping) {
        try {
          writableDatabase.update(TABLE_NAME)
            .values(E164 to updatedE164)
            .where("$E164 = ?", originalE164)
            .run()
        } catch (_: SQLiteConstraintException) {
          Log.w(TAG, "Unable to update e164 due to constraint, ignoring")
        }
      }
    }
  }

  private fun getByStorageKeyOrThrow(storageKey: ByteArray): RecipientId {
    val query = "$STORAGE_SERVICE_ID = ?"
    val args = arrayOf(Base64.encodeWithPadding(storageKey))

    readableDatabase.query(TABLE_NAME, ID_PROJECTION, query, args, null, null, null).use { cursor ->
      return if (cursor != null && cursor.moveToFirst()) {
        val id = cursor.getLong(cursor.getColumnIndexOrThrow(ID))
        RecipientId.from(id)
      } else {
        throw AssertionError("No recipient with that storage key!")
      }
    }
  }

  private fun GroupV2Record.StorySendMode.toShowAsStoryState(): ShowAsStoryState {
    return when (this) {
      GroupV2Record.StorySendMode.DEFAULT -> ShowAsStoryState.IF_ACTIVE
      GroupV2Record.StorySendMode.DISABLED -> ShowAsStoryState.NEVER
      GroupV2Record.StorySendMode.ENABLED -> ShowAsStoryState.ALWAYS
      else -> ShowAsStoryState.IF_ACTIVE
    }
  }

  private fun getRecordForSync(query: String?, args: Array<String>?): List<RecipientRecord> {
    val table =
      """
      $TABLE_NAME LEFT OUTER JOIN ${IdentityTable.TABLE_NAME} ON ($TABLE_NAME.$ACI_COLUMN = ${IdentityTable.TABLE_NAME}.${IdentityTable.ADDRESS} OR ($TABLE_NAME.$ACI_COLUMN IS NULL AND $TABLE_NAME.$PNI_COLUMN = ${IdentityTable.TABLE_NAME}.${IdentityTable.ADDRESS}))
                  LEFT OUTER JOIN ${GroupTable.TABLE_NAME} ON $TABLE_NAME.$GROUP_ID = ${GroupTable.TABLE_NAME}.${GroupTable.GROUP_ID} 
                  LEFT OUTER JOIN ${ThreadTable.TABLE_NAME} ON $TABLE_NAME.$ID = ${ThreadTable.TABLE_NAME}.${ThreadTable.RECIPIENT_ID}
      """
    val out: MutableList<RecipientRecord> = ArrayList()
    val columns: Array<String> = TYPED_RECIPIENT_PROJECTION + arrayOf(
      SYSTEM_NICKNAME,
      "$TABLE_NAME.$STORAGE_SERVICE_PROTO",
      "$TABLE_NAME.$UNREGISTERED_TIMESTAMP",
      "$TABLE_NAME.$PNI_SIGNATURE_VERIFIED",
      "${GroupTable.TABLE_NAME}.${GroupTable.V2_MASTER_KEY}",
      "${ThreadTable.TABLE_NAME}.${ThreadTable.ARCHIVED}",
      "${ThreadTable.TABLE_NAME}.${ThreadTable.READ}",
      "${IdentityTable.TABLE_NAME}.${IdentityTable.VERIFIED} AS $IDENTITY_STATUS",
      "${IdentityTable.TABLE_NAME}.${IdentityTable.IDENTITY_KEY} AS $IDENTITY_KEY"
    )

    readableDatabase.query(table, columns, query, args, "$TABLE_NAME.$ID", null, null).use { cursor ->
      while (cursor != null && cursor.moveToNext()) {
        out.add(RecipientTableCursorUtil.getRecord(context, cursor))
      }
    }

    return out
  }

  /**
   * @return All storage ids for ContactRecords, excluding the ones that need to be deleted.
   */
  fun getContactStorageSyncIds(): List<StorageId> {
    return ArrayList(getContactStorageSyncIdsMap().values)
  }

  /**
   * @return All storage IDs for synced records, excluding the ones that need to be deleted.
   */
  fun getContactStorageSyncIdsMap(): Map<RecipientId, StorageId> {
    val out: MutableMap<RecipientId, StorageId> = HashMap()

    readableDatabase
      .select(ID, STORAGE_SERVICE_ID, TYPE, ACI_COLUMN, PNI_COLUMN)
      .from(TABLE_NAME)
      .where(
        """
        $STORAGE_SERVICE_ID NOT NULL AND (
            ($TYPE = ${RecipientType.INDIVIDUAL.id} AND ($ACI_COLUMN NOT NULL OR $PNI_COLUMN NOT NULL) AND $ID != ${Recipient.self().id.toLong()} AND ($ACI_COLUMN IS NULL OR $ACI_COLUMN != '${ReleaseChannel.DESKTOP_RELEASE_NOTES_ACI}'))
            OR
            ($TYPE = ${RecipientType.DISTRIBUTION_LIST.id} AND $DISTRIBUTION_LIST_ID NOT NULL AND $DISTRIBUTION_LIST_ID IN (
              SELECT ${DistributionListTables.ListTable.ID}
              FROM ${DistributionListTables.ListTable.TABLE_NAME}
            ))
            OR
            ($TYPE = ${RecipientType.CALL_LINK.id} AND $CALL_LINK_ROOM_ID NOT NULL AND $CALL_LINK_ROOM_ID IN (
              SELECT ${CallLinkTable.ROOM_ID}
              FROM ${CallLinkTable.TABLE_NAME}
              WHERE (${CallLinkTable.ADMIN_KEY} NOT NULL OR ${CallLinkTable.DELETION_TIMESTAMP} > 0) AND ${CallLinkTable.ROOT_KEY} NOT NULL
            ))
        )
        """
      )
      .run()
      .use { cursor ->
        while (cursor.moveToNext()) {
          val id = RecipientId.from(cursor.requireLong(ID))
          val encodedKey = cursor.requireNonNullString(STORAGE_SERVICE_ID)
          val recipientType = RecipientType.fromId(cursor.requireInt(TYPE))
          val key = Base64.decodeOrThrow(encodedKey)

          when (recipientType) {
            RecipientType.INDIVIDUAL -> {
              val aci = ACI.parseOrNull(cursor.requireString(ACI_COLUMN))
              val pni = PNI.parseOrNull(cursor.requireString(PNI_COLUMN))
              if (aci == null && pni == null) {
                Log.w(TAG, "All identifiers are null! Skipping. Before parsing, ACI: ${cursor.requireString(ACI_COLUMN) != null}, PNI: ${cursor.requireString(PNI_COLUMN) != null}")
              } else {
                out[id] = StorageId.forContact(key)
              }
            }
            RecipientType.DISTRIBUTION_LIST -> out[id] = StorageId.forStoryDistributionList(key)
            RecipientType.CALL_LINK -> out[id] = StorageId.forCallLink(key)
            else -> throw AssertionError()
          }
        }
      }

    for (id in groups.getAllGroupV2Ids()) {
      val recipient = Recipient.externalGroupExact(id)
      val recipientId = recipient.id
      var existing: RecipientRecord = getRecordForSync(recipientId) ?: throw AssertionError("Failed to find recipient record!")
      var key = existing.storageId

      if (key == null) {
        Log.w(TAG, "Needed to repair storageId for $recipientId (group $id)")
        rotateStorageId(existing.id, logFailure = true)
        existing = getRecordForSync(recipientId) ?: throw AssertionError("Failed to find recipient record for second fetch!")
        key = existing.storageId

        if (key == null) {
          Log.w(TAG, "Rotation did not set a storageId for $recipientId (group $id), forcing GV2 type", true)
          repairGroupV2RecipientType(recipientId, id)
          key = getRecordForSync(recipientId)?.storageId
        }

        if (key == null) {
          Log.w(TAG, "Unable to repair storageId for $recipientId (group $id), skipping", true)
          continue
        }
      }

      out[recipientId] = StorageId.forGroupV2(key)
    }

    return out
  }

  /**
   * Given a collection of [RecipientId]s, this will do an efficient bulk query to find all matching E164s.
   * If one cannot be found, no error thrown, it will just be omitted.
   */
  fun getE164sForIds(ids: Collection<RecipientId>): Set<String> {
    val queries: List<SqlUtil.Query> = SqlUtil.buildCustomCollectionQuery(
      "$ID = ?",
      ids.map { arrayOf(it.serialize()) }.toList()
    )

    val out: MutableSet<String> = mutableSetOf()

    for (query in queries) {
      readableDatabase.query(TABLE_NAME, arrayOf(E164), query.where, query.whereArgs, null, null, null).use { cursor ->
        while (cursor.moveToNext()) {
          val e164: String? = cursor.requireString(E164)
          if (e164 != null) {
            out.add(e164)
          }
        }
      }
    }

    return out
  }

  /**
   * @param clearInfoForMissingContacts If true, this will clear any saved contact details for any recipient that hasn't been updated
   *                                    by the time finish() is called. Basically this should be true for full syncs and false for
   *                                    partial syncs.
   */
  fun beginBulkSystemContactUpdate(clearInfoForMissingContacts: Boolean): BulkOperationsHandle {
    writableDatabase.beginTransaction()

    if (clearInfoForMissingContacts) {
      writableDatabase
        .update(TABLE_NAME)
        .values(SYSTEM_INFO_PENDING to 1)
        .where("$SYSTEM_CONTACT_URI NOT NULL")
        .run()
    }

    return BulkOperationsHandle(writableDatabase)
  }

  fun onUpdatedChatColors(chatColors: ChatColors) {
    val where = "$CUSTOM_CHAT_COLORS_ID = ?"
    val args = SqlUtil.buildArgs(chatColors.id.longValue)
    val updated: MutableList<RecipientId> = LinkedList()

    readableDatabase.query(TABLE_NAME, SqlUtil.buildArgs(ID), where, args, null, null, null).use { cursor ->
      while (cursor != null && cursor.moveToNext()) {
        updated.add(RecipientId.from(cursor.requireLong(ID)))
      }
    }

    if (updated.isEmpty()) {
      Log.d(TAG, "No recipients utilizing updated chat color.")
    } else {
      val values = ContentValues(2).apply {
        put(CHAT_COLORS, chatColors.serialize().encode())
        put(CUSTOM_CHAT_COLORS_ID, chatColors.id.longValue)
      }

      writableDatabase.update(TABLE_NAME, values, where, args)

      for (recipientId in updated) {
        AppDependencies.databaseObserver.notifyRecipientChanged(recipientId)
      }
    }
  }

  fun onDeletedChatColors(chatColors: ChatColors) {
    val where = "$CUSTOM_CHAT_COLORS_ID = ?"
    val args = SqlUtil.buildArgs(chatColors.id.longValue)
    val updated: MutableList<RecipientId> = LinkedList()

    readableDatabase.query(TABLE_NAME, SqlUtil.buildArgs(ID), where, args, null, null, null).use { cursor ->
      while (cursor != null && cursor.moveToNext()) {
        updated.add(RecipientId.from(cursor.requireLong(ID)))
      }
    }

    if (updated.isEmpty()) {
      Log.d(TAG, "No recipients utilizing deleted chat color.")
    } else {
      val values = ContentValues(2).apply {
        put(CHAT_COLORS, null as ByteArray?)
        put(CUSTOM_CHAT_COLORS_ID, ChatColors.Id.NotSet.longValue)
      }

      writableDatabase.update(TABLE_NAME, values, where, args)

      for (recipientId in updated) {
        AppDependencies.databaseObserver.notifyRecipientChanged(recipientId)
      }
    }
  }

  fun getColorUsageCount(chatColorsId: ChatColors.Id): Int {
    val where = "$CUSTOM_CHAT_COLORS_ID = ?"
    val args = SqlUtil.buildArgs(chatColorsId.longValue)

    readableDatabase.query(TABLE_NAME, arrayOf("COUNT(*)"), where, args, null, null, null).use { cursor ->
      return if (cursor.moveToFirst()) {
        cursor.getInt(0)
      } else {
        0
      }
    }
  }

  fun clearAllColors() {
    val database = writableDatabase
    val where = "$CUSTOM_CHAT_COLORS_ID != ?"
    val args = SqlUtil.buildArgs(ChatColors.Id.NotSet.longValue)
    val toUpdate: MutableList<RecipientId> = LinkedList()

    database.query(TABLE_NAME, SqlUtil.buildArgs(ID), where, args, null, null, null).use { cursor ->
      while (cursor != null && cursor.moveToNext()) {
        toUpdate.add(RecipientId.from(cursor.requireLong(ID)))
      }
    }

    if (toUpdate.isEmpty()) {
      return
    }

    val values = ContentValues().apply {
      put(CHAT_COLORS, null as ByteArray?)
      put(CUSTOM_CHAT_COLORS_ID, ChatColors.Id.NotSet.longValue)
    }
    database.update(TABLE_NAME, values, where, args)

    for (id in toUpdate) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun clearColor(id: RecipientId) {
    val values = ContentValues().apply {
      put(CHAT_COLORS, null as ByteArray?)
      put(CUSTOM_CHAT_COLORS_ID, ChatColors.Id.NotSet.longValue)
    }
    if (update(id, values)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun setColor(id: RecipientId, color: ChatColors) {
    val values = ContentValues().apply {
      put(CHAT_COLORS, color.serialize().encode())
      put(CUSTOM_CHAT_COLORS_ID, color.id.longValue)
    }
    if (update(id, values)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun setBlocked(id: RecipientId, blocked: Boolean, blockedAt: Long) {
    val values = ContentValues().apply {
      put(BLOCKED, if (blocked) 1 else 0)
      put(BLOCKED_AT, if (blocked) blockedAt else 0)
    }
    if (update(id, values)) {
      rotateStorageId(id)
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
      AppDependencies.databaseObserver.notifyBlockedUsersObservers()
    }
  }

  fun setMessageRingtone(id: RecipientId, notification: Uri?) {
    val values = ContentValues().apply {
      put(MESSAGE_RINGTONE, notification?.toString())
    }
    if (update(id, values)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun setCallRingtone(id: RecipientId, ringtone: Uri?) {
    val values = ContentValues().apply {
      put(CALL_RINGTONE, ringtone?.toString())
    }
    if (update(id, values)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun setMessageVibrate(id: RecipientId, enabled: VibrateState) {
    val values = ContentValues().apply {
      put(MESSAGE_VIBRATE, enabled.id)
    }
    if (update(id, values)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun setCallVibrate(id: RecipientId, enabled: VibrateState) {
    val values = ContentValues().apply {
      put(CALL_VIBRATE, enabled.id)
    }
    if (update(id, values)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun setMuted(id: RecipientId, until: Long) {
    val values = ContentValues().apply {
      put(MUTE_UNTIL, until)
    }

    if (update(id, values)) {
      rotateStorageId(id)
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }

    StorageSyncHelper.scheduleSyncForDataChange()
  }

  fun setMuted(ids: Collection<RecipientId>, until: Long) {
    val db = writableDatabase

    db.beginTransaction()
    try {
      val query = SqlUtil.buildSingleCollectionQuery(ID, ids)
      val values = ContentValues().apply {
        put(MUTE_UNTIL, until)
      }

      db.update(TABLE_NAME, values, query.where, query.whereArgs)
      for (id in ids) {
        rotateStorageId(id)
      }

      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }

    for (id in ids) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
    AppDependencies.databaseObserver.notifyConversationListListeners()

    StorageSyncHelper.scheduleSyncForDataChange()
  }

  fun setExpireMessagesAndIncrementVersion(id: RecipientId, expiration: Int): Int {
    val version = writableDatabase.rawQuery(
      """
      UPDATE $TABLE_NAME
      SET $MESSAGE_EXPIRATION_TIME = $expiration,
          $MESSAGE_EXPIRATION_TIME_VERSION = MIN($MESSAGE_EXPIRATION_TIME_VERSION + 1, ${Int.MAX_VALUE})
      WHERE $ID = ${id.serialize()}
      RETURNING $MESSAGE_EXPIRATION_TIME_VERSION
      """,
      null
    ).readToSingleInt(defaultValue = 1)

    AppDependencies.databaseObserver.notifyRecipientChanged(id)

    return version
  }

  /**
   * Sets the expiration timer without incrementing the version. Will eventually be removed once everyone has the ability to understand expireTimerVersions.
   */
  fun setExpireMessagesWithoutIncrementingVersion(id: RecipientId, expiration: Int) {
    val values = ContentValues(1).apply {
      put(MESSAGE_EXPIRATION_TIME, expiration)
    }
    if (update(id, values)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  /**
   * Groups do not have an expireTimerVersion, and therefore we do not need to provide them.
   */
  fun setExpireMessagesForGroup(id: RecipientId, expiration: Int) {
    setExpireMessages(id, expiration, 1)
  }

  fun setExpireMessages(id: RecipientId, expiration: Int, expirationVersion: Int) {
    val values = contentValuesOf(
      MESSAGE_EXPIRATION_TIME to expiration,
      MESSAGE_EXPIRATION_TIME_VERSION to expirationVersion
    )
    if (update(id, values)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  /**
   * Moving to [SealedSenderAccessMode.DISABLED] also clears the profile etag, so the next profile fetch gets the full profile and re-derives the mode.
   */
  fun setSealedSenderAccessMode(id: RecipientId, sealedSenderAccessMode: SealedSenderAccessMode) {
    val updated = if (sealedSenderAccessMode == SealedSenderAccessMode.DISABLED) {
      writableDatabase
        .update(TABLE_NAME)
        .values(SEALED_SENDER_MODE to sealedSenderAccessMode.mode, PROFILE_ETAG to null)
        .where("$ID = ? AND $SEALED_SENDER_MODE IS NOT ?", id, sealedSenderAccessMode.mode)
        .run() > 0
    } else {
      update(id, contentValuesOf(SEALED_SENDER_MODE to sealedSenderAccessMode.mode))
    }
    if (updated) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun getLastSessionResetTime(id: RecipientId, deviceId: Int): Long {
    return getLastSessionResetTimes(id).resetTime.firstOrNull { it.deviceId == deviceId }?.lastResetTime ?: 0
  }

  fun setLastSessionResetTime(id: RecipientId, deviceId: Int, time: Long) {
    writableDatabase.withinTransaction {
      val resetTimes = getLastSessionResetTimes(id).resetTime.filter { it.deviceId != deviceId } + DeviceLastResetTime.Pair(deviceId = deviceId, lastResetTime = time)
      val values = ContentValues(1).apply {
        put(LAST_SESSION_RESET, DeviceLastResetTime(resetTime = resetTimes).encode())
      }
      update(id, values)
    }
  }

  private fun getLastSessionResetTimes(id: RecipientId): DeviceLastResetTime {
    readableDatabase.query(TABLE_NAME, arrayOf(LAST_SESSION_RESET), ID_WHERE, SqlUtil.buildArgs(id), null, null, null).use { cursor ->
      if (cursor.moveToFirst()) {
        return try {
          val serialized = cursor.requireBlob(LAST_SESSION_RESET)
          if (serialized != null) {
            DeviceLastResetTime.ADAPTER.decode(serialized)
          } else {
            DeviceLastResetTime()
          }
        } catch (e: IOException) {
          Log.w(TAG, e)
          DeviceLastResetTime()
        }
      }
    }

    return DeviceLastResetTime()
  }

  fun setBadges(id: RecipientId, badges: List<Badge>) {
    val badgeList = BadgeList(badges = badges.map { toDatabaseBadge(it) })

    val values = ContentValues(1).apply {
      put(BADGES, badgeList.encode())
    }

    if (update(id, values)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun setCapabilities(id: RecipientId, capabilities: SignalServiceProfile.Capabilities) {
    val values = ContentValues(1).apply {
      put(CAPABILITIES, maskCapabilitiesToLong(capabilities))
    }

    if (update(id, values)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun setMentionSetting(id: RecipientId, mentionSetting: NotificationSetting) {
    val values = ContentValues().apply {
      put(MENTION_SETTING, mentionSetting.id)
    }
    if (update(id, values)) {
      rotateStorageId(id)
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
      StorageSyncHelper.scheduleSyncForDataChange()
    }
  }

  fun setCallNotificationSetting(id: RecipientId, setting: NotificationSetting) {
    val values = ContentValues().apply {
      put(CALL_NOTIFICATION_SETTING, setting.id)
    }
    if (update(id, values)) {
      rotateStorageId(id)
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
      StorageSyncHelper.scheduleSyncForDataChange()
    }
  }

  fun setReplyNotificationSetting(id: RecipientId, setting: NotificationSetting) {
    val values = ContentValues().apply {
      put(REPLY_NOTIFICATION_SETTING, setting.id)
    }
    if (update(id, values)) {
      rotateStorageId(id)
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
      StorageSyncHelper.scheduleSyncForDataChange()
    }
  }

  fun setUnreadReminder(id: RecipientId, setting: NotificationSetting) {
    val values = ContentValues().apply {
      put(UNREAD_REMINDER, setting.id)
    }
    if (update(id, values)) {
      rotateStorageId(id)
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
      StorageSyncHelper.scheduleSyncForDataChange()
    }
  }

  /**
   * Resets sound and while muted settings for all chats.
   */
  fun resetAllChatNotificationSettings() {
    val (idsWithStorageServiceChange, notificationChangeData) = writableDatabase.withinTransaction { db ->
      val idsWithStorageServiceChange = db
        .select(ID)
        .from(TABLE_NAME)
        .where(
          "$MENTION_SETTING != ? OR $CALL_NOTIFICATION_SETTING != ? OR $REPLY_NOTIFICATION_SETTING != ? OR $UNREAD_REMINDER != ?",
          NotificationSetting.SYSTEM_DEFAULT.id,
          NotificationSetting.SYSTEM_DEFAULT.id,
          NotificationSetting.SYSTEM_DEFAULT.id,
          NotificationSetting.SYSTEM_DEFAULT.id
        )
        .run()
        .readToList { RecipientId.from(it.requireLong(ID)) }

      // The channel id has to be read before it's wiped below, otherwise there's nothing left to tell us which system channel to delete.
      val notificationChangeData = db
        .select(ID, NOTIFICATION_CHANNEL)
        .from(TABLE_NAME)
        .where(
          "$NOTIFICATION_CHANNEL IS NOT NULL OR $MESSAGE_RINGTONE IS NOT NULL OR $MESSAGE_VIBRATE != ? OR $CALL_RINGTONE IS NOT NULL OR $CALL_VIBRATE != ?",
          VibrateState.DEFAULT.id,
          VibrateState.DEFAULT.id
        )
        .run()
        .readToList { RecipientId.from(it.requireLong(ID)) to it.requireString(NOTIFICATION_CHANNEL) }

      db
        .updateAll(TABLE_NAME)
        .values(
          NOTIFICATION_CHANNEL to null,
          MESSAGE_RINGTONE to null,
          MESSAGE_VIBRATE to VibrateState.DEFAULT.id,
          CALL_RINGTONE to null,
          CALL_VIBRATE to VibrateState.DEFAULT.id,
          MENTION_SETTING to NotificationSetting.SYSTEM_DEFAULT.id,
          CALL_NOTIFICATION_SETTING to NotificationSetting.SYSTEM_DEFAULT.id,
          REPLY_NOTIFICATION_SETTING to NotificationSetting.SYSTEM_DEFAULT.id,
          UNREAD_REMINDER to NotificationSetting.SYSTEM_DEFAULT.id
        )
        .run()

      idsWithStorageServiceChange to notificationChangeData
    }

    idsWithStorageServiceChange.forEach { id ->
      rotateStorageId(id)
    }

    notificationChangeData.forEach { (_, channel) ->
      NotificationChannels.getInstance().deleteChannel(channel)
    }

    (idsWithStorageServiceChange + notificationChangeData.map { it.first }).distinct().forEach { id ->
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }

    Log.i(TAG, "Resetting. ${idsWithStorageServiceChange.size} recipients updated their storage service. ${notificationChangeData.size} notification channels cleared.")
  }

  /**
   * Updates the profile key.
   *
   * If it changes, it clears out the profile key credential and resets the unidentified access mode.
   * @return true iff changed.
   */
  fun setProfileKey(id: RecipientId, profileKey: ProfileKey): Boolean {
    val selection = "$ID = ?"
    val args = arrayOf(id.serialize())
    val encodedProfileKey = Base64.encodeWithPadding(profileKey.serialize())
    val valuesToCompare = ContentValues(1).apply {
      put(PROFILE_KEY, encodedProfileKey)
    }
    val valuesToSet = ContentValues(3).apply {
      put(PROFILE_KEY, encodedProfileKey)
      putNull(EXPIRING_PROFILE_KEY_CREDENTIAL)
      put(SEALED_SENDER_MODE, SealedSenderAccessMode.UNKNOWN.mode)
      put(LAST_PROFILE_FETCH, 0)
      putNull(PROFILE_ETAG)
    }

    val updateQuery = SqlUtil.buildTrueUpdateQuery(selection, args, valuesToCompare)

    if (update(updateQuery, valuesToSet)) {
      rotateStorageId(id)
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
      StorageSyncHelper.scheduleSyncForDataChange()

      if (id == Recipient.self().id) {
        Log.i(TAG, "Our own profile key was changed.", Throwable())
        ProfileUtil.handleSelfProfileKeyChange()
      }

      return true
    }
    return false
  }

  /**
   * Clears the profile key.
   *
   * It clears out the profile key credential and resets the unidentified access mode.
   */
  fun clearProfileKeyData(id: RecipientId) {
    val selection = "$ID = ?"
    val args = arrayOf(id.serialize())

    val valuesToCompare = contentValuesOf(
      PROFILE_KEY to null
    )

    val valuesToSet = contentValuesOf(
      PROFILE_KEY to null,
      EXPIRING_PROFILE_KEY_CREDENTIAL to null,
      SEALED_SENDER_MODE to SealedSenderAccessMode.UNKNOWN.mode,
      LAST_PROFILE_FETCH to 0,
      PROFILE_ETAG to null
    )

    val updateQuery = SqlUtil.buildTrueUpdateQuery(selection, args, valuesToCompare)

    if (update(updateQuery, valuesToSet)) {
      rotateStorageId(id)
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
      StorageSyncHelper.scheduleSyncForDataChange()
    }
  }

  /**
   * Sets the profile key iff currently null.
   *
   * If it sets it, it also clears out the profile key credential and resets the unidentified access mode.
   * @return true iff changed.
   */
  fun setProfileKeyIfAbsent(id: RecipientId, profileKey: ProfileKey): Boolean {
    val selection = "$ID = ? AND $PROFILE_KEY is NULL"
    val args = arrayOf(id.serialize())
    val valuesToSet = ContentValues(3).apply {
      put(PROFILE_KEY, Base64.encodeWithPadding(profileKey.serialize()))
      putNull(EXPIRING_PROFILE_KEY_CREDENTIAL)
      put(SEALED_SENDER_MODE, SealedSenderAccessMode.UNKNOWN.mode)
      put(LAST_PROFILE_FETCH, 0)
      putNull(PROFILE_ETAG)
    }

    if (writableDatabase.update(TABLE_NAME, valuesToSet, selection, args) > 0) {
      rotateStorageId(id)
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
      return true
    } else {
      return false
    }
  }

  /**
   * Updates the profile key credential as long as the profile key matches.
   */
  fun setProfileKeyCredential(
    id: RecipientId,
    profileKey: ProfileKey,
    expiringProfileKeyCredential: ExpiringProfileKeyCredential
  ): Boolean {
    val selection = "$ID = ? AND $PROFILE_KEY = ?"
    val args = arrayOf(id.serialize(), Base64.encodeWithPadding(profileKey.serialize()))
    val columnData = ExpiringProfileKeyCredentialColumnData.Builder()
      .profileKey(profileKey.serialize().toByteString())
      .expiringProfileKeyCredential(expiringProfileKeyCredential.serialize().toByteString())
      .build()
    val values = ContentValues(1).apply {
      put(EXPIRING_PROFILE_KEY_CREDENTIAL, Base64.encodeWithPadding(columnData.encode()))
    }
    val updateQuery = SqlUtil.buildTrueUpdateQuery(selection, args, values)

    val updated = update(updateQuery, values)
    if (updated) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }

    return updated
  }

  fun clearProfileKeyCredential(id: RecipientId) {
    val values = ContentValues(1)
    values.putNull(EXPIRING_PROFILE_KEY_CREDENTIAL)
    if (update(id, values)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  /**
   * Fills in gaps (nulls) in profile key knowledge from new profile keys.
   *
   *
   * If from authoritative source, this will overwrite local, otherwise it will only write to the
   * database if missing.
   */
  fun persistProfileKeySet(profileKeySet: ProfileKeySet): Set<RecipientId> {
    val profileKeys = profileKeySet.profileKeys
    val authoritativeProfileKeys = profileKeySet.authoritativeProfileKeys
    val totalKeys = profileKeys.size + authoritativeProfileKeys.size

    if (totalKeys == 0) {
      return emptySet()
    }

    Log.i(TAG, "Persisting $totalKeys Profile keys, ${authoritativeProfileKeys.size} of which are authoritative")

    val updated = HashSet<RecipientId>(totalKeys)
    val selfId = Recipient.self().id

    for ((key, value) in profileKeys) {
      val recipientId = getOrInsertFromServiceId(key)
      if (setProfileKeyIfAbsent(recipientId, value)) {
        Log.i(TAG, "Learned new profile key")
        updated.add(recipientId)
      }
    }

    for ((key, value) in authoritativeProfileKeys) {
      val recipientId = getOrInsertFromServiceId(key)

      if (selfId == recipientId) {
        Log.i(TAG, "Seen authoritative update for self")
        if (value != ProfileKeyUtil.getSelfProfileKey()) {
          Log.w(TAG, "Seen authoritative update for self that didn't match local, scheduling storage sync")
          StorageSyncHelper.scheduleSyncForDataChange()
        }
      } else {
        Log.i(TAG, "Profile key from owner $recipientId")
        if (setProfileKey(recipientId, value)) {
          Log.i(TAG, "Learned new profile key from owner")
          updated.add(recipientId)
        }
      }
    }

    return updated
  }

  fun containsId(id: RecipientId): Boolean {
    return readableDatabase
      .exists(TABLE_NAME)
      .where("$ID = ?", id.serialize())
      .run()
  }

  fun setReportingToken(id: RecipientId, reportingToken: ByteArray) {
    val values = ContentValues(1).apply {
      put(REPORTING_TOKEN, reportingToken)
    }

    if (update(id, values)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun getReportingToken(id: RecipientId): ByteArray? {
    readableDatabase
      .select(REPORTING_TOKEN)
      .from(TABLE_NAME)
      .where(ID_WHERE, id)
      .run()
      .use { cursor ->
        if (cursor.moveToFirst()) {
          return cursor.requireBlob(REPORTING_TOKEN)
        } else {
          return null
        }
      }
  }

  fun getSimilarRecipientIds(recipient: Recipient): List<RecipientId> {
    if (!recipient.nickname.isEmpty || recipient.isSystemContact) {
      return emptyList()
    }

    val threadId = threads.getThreadIdFor(recipient.id)
    val isMessageRequestAccepted = RecipientUtil.isMessageRequestAccepted(threadId, recipient)
    if (isMessageRequestAccepted) {
      return emptyList()
    }

    val glob = SqlUtil.buildCaseInsensitiveGlobPattern(recipient.profileName.toString())
    val projection = SqlUtil.buildArgs(ID, "COALESCE(NULLIF($NICKNAME_JOINED_NAME, ''), NULLIF($SYSTEM_JOINED_NAME, ''), NULLIF($PROFILE_JOINED_NAME, '')) AS checked_name")
    val where = "checked_name GLOB ? AND $HIDDEN = ? AND $BLOCKED = ?"
    val arguments = SqlUtil.buildArgs(glob, 0, 0)

    readableDatabase.query(TABLE_NAME, projection, where, arguments, null, null, null).use { cursor ->
      if (cursor == null || cursor.count == 0) {
        return emptyList()
      }
      val results: MutableList<RecipientId> = ArrayList(cursor.count)
      while (cursor.moveToNext()) {
        results.add(RecipientId.from(cursor.requireLong(ID)))
      }
      return results
    }
  }

  fun setSystemContactName(id: RecipientId, systemContactName: String) {
    val values = ContentValues().apply {
      put(SYSTEM_JOINED_NAME, systemContactName)
    }
    if (update(id, values)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  /** Records a name supplied by a third party through a shared contact card. */
  fun setSharedName(id: RecipientId, sharedName: ProfileName) {
    if (sharedName.isEmpty) {
      return
    }

    val updated = writableDatabase
      .update(TABLE_NAME)
      .values(
        SHARED_GIVEN_NAME to sharedName.givenName.nullIfBlank(),
        SHARED_FAMILY_NAME to sharedName.familyName.nullIfBlank()
      )
      .where(
        """
        $ID = ? AND COALESCE(
          NULLIF($NICKNAME_JOINED_NAME, ''),
          NULLIF($NICKNAME_GIVEN_NAME, ''),
          NULLIF($SYSTEM_JOINED_NAME, ''),
          NULLIF($SYSTEM_GIVEN_NAME, ''),
          NULLIF($PROFILE_JOINED_NAME, ''),
          NULLIF($PROFILE_GIVEN_NAME, '')
        ) IS NULL
        """,
        id
      )
      .run()

    if (updated > 0) {
      rotateStorageId(id)
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
      StorageSyncHelper.scheduleSyncForDataChange()
    }
  }

  fun setNicknameAndNote(id: RecipientId, nickname: ProfileName, note: String) {
    val contentValues = contentValuesOf(
      NICKNAME_GIVEN_NAME to nickname.givenName.nullIfBlank(),
      NICKNAME_FAMILY_NAME to nickname.familyName.nullIfBlank(),
      NICKNAME_JOINED_NAME to nickname.toString().nullIfBlank(),
      NOTE to note.nullIfBlank()
    )
    if (update(id, contentValues)) {
      rotateStorageId(id)
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
      StorageSyncHelper.scheduleSyncForDataChange()
    }
  }

  /**
   * Applies multiple profile fields in a single UPDATE statement. Calls [rotateStorageId] and
   * [notifyRecipientChanged] at most once. Designed for bulk profile fetches.
   *
   * Of these fields, only the profile name, username, and shared name live on the storage service
   * contact record, so the storage id is only rotated when one of those actually changes.
   */
  fun applyProfileUpdate(id: RecipientId, update: ProfileUpdate) {
    val clearsUsername = update.clearUsername && hasUsername(id)
    val clearsSharedName = update.clearSharedName && hasSharedName(id)

    val contentValues = ContentValues().apply {
      update.profileName?.let {
        put(PROFILE_GIVEN_NAME, it.givenName.nullIfBlank())
        put(PROFILE_FAMILY_NAME, it.familyName.nullIfBlank())
        put(PROFILE_JOINED_NAME, it.toString().nullIfBlank())
      }
      update.about?.let { (aboutText, emoji) ->
        put(ABOUT, aboutText)
        put(ABOUT_EMOJI, emoji)
      }
      update.badges?.let {
        val badgeList = BadgeList(badges = it.map { badge -> toDatabaseBadge(badge) })
        put(BADGES, badgeList.encode())
      }
      update.capabilities?.let {
        put(CAPABILITIES, maskCapabilitiesToLong(it))
      }
      update.sealedSenderAccessMode?.let {
        put(SEALED_SENDER_MODE, it.mode)
      }
      update.phoneNumberSharing?.let {
        put(PHONE_NUMBER_SHARING, it.id)
      }
      update.expiringProfileKeyCredential?.let { (profileKey, credential) ->
        val columnData = ExpiringProfileKeyCredentialColumnData.Builder()
          .profileKey(profileKey.serialize().toByteString())
          .expiringProfileKeyCredential(credential.serialize().toByteString())
          .build()
        put(EXPIRING_PROFILE_KEY_CREDENTIAL, Base64.encodeWithPadding(columnData.encode()))
      }
      if (clearsUsername) {
        putNull(USERNAME)
      }
      if (clearsSharedName) {
        putNull(SHARED_GIVEN_NAME)
        putNull(SHARED_FAMILY_NAME)
      }
    }

    if (contentValues.size() == 0) {
      return
    }

    if (update(id, contentValues)) {
      val needsStorageRotation = update.profileName != null || clearsUsername || clearsSharedName
      if (needsStorageRotation) {
        rotateStorageId(id)
      }
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  private fun hasUsername(id: RecipientId): Boolean {
    return readableDatabase
      .exists(TABLE_NAME)
      .where("$ID = ? AND $USERNAME NOT NULL", id.serialize())
      .run()
  }

  private fun hasSharedName(id: RecipientId): Boolean {
    return readableDatabase
      .exists(TABLE_NAME)
      .where("$ID = ? AND ($SHARED_GIVEN_NAME NOT NULL OR $SHARED_FAMILY_NAME NOT NULL)", id.serialize())
      .run()
  }

  fun setProfileName(id: RecipientId, profileName: ProfileName) {
    val contentValues = ContentValues(1).apply {
      put(PROFILE_GIVEN_NAME, profileName.givenName.nullIfBlank())
      put(PROFILE_FAMILY_NAME, profileName.familyName.nullIfBlank())
      put(PROFILE_JOINED_NAME, profileName.toString().nullIfBlank())
    }
    if (update(id, contentValues)) {
      rotateStorageId(id)
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
      StorageSyncHelper.scheduleSyncForDataChange()
    }
  }

  fun setProfileAvatar(id: RecipientId, profileAvatar: String?, forceNotify: Boolean = false) {
    val contentValues = ContentValues(1).apply {
      put(PROFILE_AVATAR, profileAvatar)
    }
    if (update(id, contentValues)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
      if (id == Recipient.self().id) {
        rotateStorageId(id)
        StorageSyncHelper.scheduleSyncForDataChange()
      }
    } else if (forceNotify) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun setAbout(id: RecipientId, about: String?, emoji: String?) {
    val contentValues = ContentValues().apply {
      put(ABOUT, about)
      put(ABOUT_EMOJI, emoji)
    }

    if (update(id, contentValues)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun markHidden(id: RecipientId, clearProfileKey: Boolean = false, showMessageRequest: Boolean = false) {
    val contentValues = contentValuesOf(PROFILE_SHARING to 0)

    if (showMessageRequest) {
      contentValues.put(HIDDEN, Recipient.HiddenState.HIDDEN_MESSAGE_REQUEST.serialize())
    } else {
      contentValues.put(HIDDEN, Recipient.HiddenState.HIDDEN.serialize())
      contentValues.put(HIDDEN_AT, System.currentTimeMillis())
    }

    if (clearProfileKey) {
      contentValues.putNull(PROFILE_KEY)
      contentValues.putNull(PROFILE_ETAG)
    }

    val updated = writableDatabase.update(TABLE_NAME, contentValues, "$ID_WHERE AND $TYPE = ?", SqlUtil.buildArgs(id, RecipientType.INDIVIDUAL.id)) > 0
    if (updated) {
      SignalDatabase.distributionLists.removeMemberFromAllLists(id)
      SignalDatabase.messages.deleteStoriesForRecipient(id)
      rotateStorageId(id)
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
      StorageSyncHelper.scheduleSyncForDataChange()
    } else {
      Log.w(TAG, "Failed to hide recipient $id")
    }
  }

  fun setProfileSharing(id: RecipientId, enabled: Boolean) {
    val contentValues = ContentValues(1).apply {
      put(PROFILE_SHARING, if (enabled) 1 else 0)
    }

    if (enabled) {
      contentValues.put(HIDDEN, 0)
      contentValues.put(HIDDEN_AT, 0)
    }

    val profiledUpdated = update(id, contentValues)

    if (profiledUpdated && enabled) {
      val group = groups.getGroup(id)
      if (group.isPresent) {
        setHasGroupsInCommon(group.get().members)
      }
    }

    if (profiledUpdated) {
      rotateStorageId(id)
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
      StorageSyncHelper.scheduleSyncForDataChange()
    }
  }

  fun hasAnyProfileSharingOrSystemContact(ids: Collection<RecipientId>): Boolean {
    return SqlUtil.buildCollectionQuery(ID, ids, "$ID != ${Recipient.self().id.toLong()} AND ($PROFILE_SHARING = 1 OR $SYSTEM_CONTACT_URI NOT NULL) AND")
      .any { query ->
        readableDatabase
          .exists(TABLE_NAME)
          .where(query.where, query.whereArgs)
          .run()
      }
  }

  fun isProfileSharing(groupId: GroupId): Boolean {
    return readableDatabase
      .select(PROFILE_SHARING)
      .from(TABLE_NAME)
      .where("$GROUP_ID = ?", groupId.toString())
      .run()
      .readToSingleBoolean(defaultValue = false)
  }

  fun setNotificationChannel(id: RecipientId, notificationChannel: String?) {
    val contentValues = ContentValues(1).apply {
      put(NOTIFICATION_CHANNEL, notificationChannel)
    }
    if (update(id, contentValues)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun setPhoneNumberSharing(id: RecipientId, phoneNumberSharing: PhoneNumberSharingState) {
    val contentValues = contentValuesOf(
      PHONE_NUMBER_SHARING to phoneNumberSharing.id
    )
    if (update(id, contentValues)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun resetAllWallpaper() {
    val database = writableDatabase
    val selection = SqlUtil.buildArgs(ID, WALLPAPER_URI)
    val where = "$WALLPAPER IS NOT NULL"
    val idWithWallpaper: MutableList<Pair<RecipientId, String?>> = LinkedList()

    database.beginTransaction()
    try {
      database.query(TABLE_NAME, selection, where, null, null, null, null).use { cursor ->
        while (cursor != null && cursor.moveToNext()) {
          idWithWallpaper.add(
            Pair(
              RecipientId.from(cursor.requireInt(ID).toLong()),
              cursor.optionalString(WALLPAPER_URI).orElse(null)
            )
          )
        }
      }

      if (idWithWallpaper.isEmpty()) {
        return
      }

      val values = ContentValues(2).apply {
        putNull(WALLPAPER_URI)
        putNull(WALLPAPER)
      }

      val rowsUpdated = database.update(TABLE_NAME, values, where, null)
      if (rowsUpdated == idWithWallpaper.size) {
        for (pair in idWithWallpaper) {
          AppDependencies.databaseObserver.notifyRecipientChanged(pair.first)
          if (pair.second != null) {
            WallpaperStorage.onWallpaperDeselected(Uri.parse(pair.second))
          }
        }
      } else {
        throw AssertionError("expected " + idWithWallpaper.size + " but got " + rowsUpdated)
      }
    } finally {
      database.setTransactionSuccessful()
      database.endTransaction()
    }
  }

  fun setWallpaper(id: RecipientId, chatWallpaper: ChatWallpaper?, notifyDeselected: Boolean) {
    setWallpaper(id, chatWallpaper?.serialize(), notifyDeselected)
  }

  private fun setWallpaper(id: RecipientId, wallpaper: Wallpaper?, notifyDeselected: Boolean) {
    val existingWallpaperUri = getWallpaperUri(id)
    val values = ContentValues().apply {
      put(WALLPAPER, wallpaper?.encode())
      if (wallpaper?.file_ != null) {
        put(WALLPAPER_URI, wallpaper.file_.uri)
      } else {
        putNull(WALLPAPER_URI)
      }
    }

    if (update(id, values)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }

    if (notifyDeselected && existingWallpaperUri != null) {
      WallpaperStorage.onWallpaperDeselected(existingWallpaperUri)
    }
  }

  fun setDimWallpaperInDarkTheme(id: RecipientId, enabled: Boolean) {
    val wallpaper = getWallpaper(id) ?: throw IllegalStateException("No wallpaper set for $id")
    val updated = wallpaper.newBuilder()
      .dimLevelInDarkTheme(if (enabled) ChatWallpaper.FIXED_DIM_LEVEL_FOR_DARK_THEME else 0f)
      .build()

    setWallpaper(id, updated, false)
  }

  private fun getWallpaper(id: RecipientId): Wallpaper? {
    readableDatabase.query(TABLE_NAME, arrayOf(WALLPAPER), ID_WHERE, SqlUtil.buildArgs(id), null, null, null).use { cursor ->
      if (cursor.moveToFirst()) {
        val raw = cursor.requireBlob(WALLPAPER)
        return if (raw != null) {
          try {
            Wallpaper.ADAPTER.decode(raw)
          } catch (e: IOException) {
            null
          }
        } else {
          null
        }
      }
    }

    return null
  }

  private fun getWallpaperUri(id: RecipientId): Uri? {
    val wallpaper = getWallpaper(id)

    return if (wallpaper != null && wallpaper.file_ != null) {
      Uri.parse(wallpaper.file_.uri)
    } else {
      null
    }
  }

  fun getWallpaperUriUsageCount(uri: Uri): Int {
    val query = "$WALLPAPER_URI = ?"
    val args = SqlUtil.buildArgs(uri)

    readableDatabase.query(TABLE_NAME, arrayOf("COUNT(*)"), query, args, null, null, null).use { cursor ->
      if (cursor.moveToFirst()) {
        return cursor.getInt(0)
      }
    }

    return 0
  }

  /**
   * Migrates all recipients using [legacyUri] for their wallpaper to [newUri].
   * Needed for an app migration.
   */
  fun migrateWallpaperUri(legacyUri: Uri, newUri: Uri?): Int {
    if (newUri == null) {
      return writableDatabase
        .update(TABLE_NAME)
        .values(
          WALLPAPER to null,
          WALLPAPER_URI to null
        )
        .where("$WALLPAPER_URI = ?", legacyUri)
        .run()
    }

    val newWallpaper = ChatWallpaperFactory.create(newUri)

    return writableDatabase
      .update(TABLE_NAME)
      .values(
        WALLPAPER to newWallpaper.serialize().encode(),
        WALLPAPER_URI to newUri.toString()
      )
      .where("$WALLPAPER_URI = ?", legacyUri)
      .run()
  }

  /**
   * A follow up to [migrateWallpaperUri]. This clears out any remaining wallpapers using the old URI scheme, which implies
   * that they were not migrated, which would only happen if they could not be read or were no longer found (the latter being
   * more common, as this would happen after restoring a backup).
   */
  fun clearMissingFileWallpapersPostMigration(): Int {
    return writableDatabase
      .update(TABLE_NAME)
      .values(
        WALLPAPER to null,
        WALLPAPER_URI to null
      )
      .where("$WALLPAPER_URI LIKE ?", "%wallpaper%")
      .run()
  }

  /**
   * Our current backup system does not backup file wallpapers. So we should clear them post-restore to avoid any weird UI issues.
   */
  fun clearFileWallpapersPostBackupRestore() {
    writableDatabase
      .update(TABLE_NAME)
      .values(
        WALLPAPER to null,
        WALLPAPER_URI to null
      )
      .where("$WALLPAPER_URI NOT NULL")
      .run()
  }

  fun getPhoneNumberDiscoverability(id: RecipientId): PhoneNumberDiscoverableState? {
    return readableDatabase
      .select(PHONE_NUMBER_DISCOVERABLE)
      .from(TABLE_NAME)
      .where("$ID = ?", id)
      .run()
      .readToSingleObject { PhoneNumberDiscoverableState.fromId(it.requireInt(PHONE_NUMBER_DISCOVERABLE)) }
  }

  /**
   * Associates the provided IDs together. The assumption here is that all of the IDs correspond to the local user and have been verified.
   * The PNI and E164 are optional, as an account may have no phone number.
   */
  fun linkIdsForSelf(aci: ACI, pni: PNI?, e164: String?) {
    val id: RecipientId = getAndPossiblyMerge(aci = aci, pni = pni, e164 = e164, changeSelf = true, pniVerified = true)
    updatePendingSelfData(id)
  }

  /**
   * Wipes the E164 and PNI off of the self recipient, leaving it ACI-only.
   *
   * Does *not* handle clearing the recipient cache. It is assumed the caller handles this.
   */
  fun clearSelfE164AndPni(selfId: RecipientId) {
    val contentValues = contentValuesOf(
      E164 to null,
      PNI_COLUMN to null
    )

    if (update(selfId, contentValues)) {
      AppDependencies.databaseObserver.notifyRecipientChanged(selfId)
    }
  }

  /**
   * Does *not* handle clearing the recipient cache. It is assumed the caller handles this.
   */
  fun updateSelfE164(e164: String, pni: PNI) {
    val db = writableDatabase

    db.beginTransaction()
    try {
      val id = Recipient.self().id
      val newId = getAndPossiblyMerge(aci = SignalStore.account.requireAci(), pni = pni, e164 = e164, pniVerified = true, changeSelf = true)

      if (id == newId) {
        Log.i(TAG, "[updateSelfPhone] Phone updated for self")
      } else {
        throw AssertionError("[updateSelfPhone] Self recipient id changed when updating e164. old: $id new: $newId")
      }

      db.updateAll(TABLE_NAME)
        .values(NEEDS_PNI_SIGNATURE to 0)
        .run()

      Log.i(TAG, "Resetting KT data due to change number.")
      KeyTransparencyApi.reset(aci = SignalStore.account.requireAci().libSignalAci, field = KeyTransparency.AccountDataField.E164, keyTransparencyStore = KeyTransparencyStore)

      SignalDatabase.pendingPniSignatureMessages.deleteAll()

      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
  }

  fun getUsername(id: RecipientId): String? {
    return writableDatabase.query(TABLE_NAME, arrayOf(USERNAME), "$ID = ?", SqlUtil.buildArgs(id), null, null, null).use {
      if (it.moveToFirst()) {
        it.requireString(USERNAME)
      } else {
        null
      }
    }
  }

  fun setUsername(id: RecipientId, username: String?) {
    writableDatabase.withinTransaction {
      if (username != null) {
        val existingUsername = getByUsername(username)
        if (existingUsername.isPresent && id != existingUsername.get()) {
          Log.i(TAG, "Username was previously thought to be owned by " + existingUsername.get() + ". Clearing their username.")
          setUsername(existingUsername.get(), null)
        }
      }

      if (update(id, contentValuesOf(USERNAME to username))) {
        AppDependencies.databaseObserver.notifyRecipientChanged(id)
        rotateStorageId(id)
        StorageSyncHelper.scheduleSyncForDataChange()
      }

      if (id == Recipient.self().id) {
        Log.i(TAG, "Resetting KT data due to username change.")
        KeyTransparencyApi.reset(aci = SignalStore.account.requireAci().libSignalAci, field = KeyTransparency.AccountDataField.USERNAME_HASH, keyTransparencyStore = KeyTransparencyStore)
      }
    }
  }

  fun setHideStory(id: RecipientId, hideStory: Boolean) {
    updateExtras(id) { it.hideStory(hideStory) }
    rotateStorageId(id)
    StorageSyncHelper.scheduleSyncForDataChange()
  }

  fun updateLastStoryViewTimestamp(id: RecipientId) {
    updateExtras(id) { it.lastStoryView(System.currentTimeMillis()) }
  }

  fun getAllE164s(): Set<String> {
    val results: MutableSet<String> = HashSet()
    readableDatabase.query(TABLE_NAME, arrayOf(E164), null, null, null, null, null).use { cursor ->
      while (cursor != null && cursor.moveToNext()) {
        val number = cursor.getString(cursor.getColumnIndexOrThrow(E164))
        if (!TextUtils.isEmpty(number)) {
          results.add(number)
        }
      }
    }
    return results
  }

  /** A function that's just to help with some temporary bug investigation. */
  private fun getAllPnis(): Set<PNI> {
    return readableDatabase
      .select(PNI_COLUMN)
      .from(TABLE_NAME)
      .where("$PNI_COLUMN NOT NULL")
      .run()
      .readToSet { PNI.parseOrThrow(it.requireString(PNI_COLUMN)) }
  }

  /**
   * Gives you all of the recipientIds of possibly-registered users (i.e. REGISTERED or UNKNOWN) that can be found by the set of
   * provided E164s.
   */
  fun getAllPossiblyRegisteredByE164(e164s: Set<String>): Set<RecipientId> {
    val results: MutableSet<RecipientId> = mutableSetOf()
    val queries: List<SqlUtil.Query> = SqlUtil.buildCollectionQuery(E164, e164s)

    for (query in queries) {
      readableDatabase.query(TABLE_NAME, arrayOf(ID, REGISTERED), query.where, query.whereArgs, null, null, null).use { cursor ->
        while (cursor.moveToNext()) {
          if (RegisteredState.fromId(cursor.requireInt(REGISTERED)) != RegisteredState.NOT_REGISTERED) {
            results += RecipientId.from(cursor.requireLong(ID))
          }
        }
      }
    }

    return results
  }

  fun setPni(id: RecipientId, pni: PNI) {
    writableDatabase
      .update(TABLE_NAME)
      .values(ACI_COLUMN to pni.toString())
      .where("$ID = ? AND ($ACI_COLUMN IS NULL OR $ACI_COLUMN = $PNI_COLUMN)", id)
      .run()

    writableDatabase
      .update(TABLE_NAME)
      .values(PNI_COLUMN to pni.toString())
      .where("$ID = ?", id)
      .run()
  }

  /**
   * @return True if setting the UUID resulted in changed recipientId, otherwise false.
   */
  fun markRegistered(id: RecipientId, serviceId: ServiceId): Boolean {
    val db = writableDatabase

    db.beginTransaction()
    try {
      markRegisteredOrThrow(id, serviceId)
      db.setTransactionSuccessful()
      return false
    } catch (e: SQLiteConstraintException) {
      Log.w(TAG, "[markRegistered] Hit a conflict when trying to update $id. Possibly merging.")

      val existing = getRecord(id)
      val newId = getAndPossiblyMerge(serviceId, existing.e164)
      Log.w(TAG, "[markRegistered] Merged into $newId")

      db.setTransactionSuccessful()
      return newId != existing.id
    } finally {
      db.endTransaction()
    }
  }

  /**
   * Should only use if you are confident that this shouldn't result in any contact merging.
   */
  fun markRegisteredOrThrow(id: RecipientId, serviceId: ServiceId) {
    val contentValues = contentValuesOf(
      REGISTERED to RegisteredState.REGISTERED.id,
      ACI_COLUMN to serviceId.toString().lowercase(),
      UNREGISTERED_TIMESTAMP to 0
    )
    if (update(id, contentValues)) {
      Log.i(TAG, "Newly marked $id as registered.")
      setStorageIdIfNotSet(id)
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun markUnregistered(id: RecipientId) {
    val record = getRecord(id)

    val needsSplit = record.aci != null && record.pni != null
    if (record.registered == RegisteredState.NOT_REGISTERED && !needsSplit) {
      return
    }

    if (needsSplit) {
      markUnregisteredAndSplit(id, record)
    } else {
      markUnregisteredWithoutSplit(id)
    }
  }

  fun markUnregistered(ids: Collection<RecipientId>) {
    if (ids.isEmpty()) {
      return
    }

    ids
      .chunked(100)
      .forEach { chunk ->
        writableDatabase.withinTransaction {
          for (id in chunk) {
            markUnregistered(id)
          }
        }
      }
  }

  /**
   * Marks the user unregistered and also splits it into an ACI-only and PNI-only contact.
   * This is to allow a new user to register the number with a new ACI.
   */
  private fun markUnregisteredAndSplit(id: RecipientId, record: RecipientRecord) {
    check(record.aci != null && record.pni != null)

    val contentValues = contentValuesOf(
      REGISTERED to RegisteredState.NOT_REGISTERED.id,
      UNREGISTERED_TIMESTAMP to System.currentTimeMillis(),
      E164 to null,
      PNI_COLUMN to null,
      PNI_SIGNATURE_VERIFIED to 0
    )

    if (update(id, contentValues)) {
      Log.i(TAG, "[WithSplit] Newly marked $id as unregistered.")
      markNeedsSync(id)
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }

    if (record.e164 == null) {
      Log.w(TAG, "[WithSplit] Missing e164! Not adding the PNI/E164 record.")
      return
    }

    if (!SignalE164Util.isPotentialE164(record.e164)) {
      Log.w(TAG, "[WithSplit] Invalid e164! Not adding the PNI/E164 record.")
      return
    }

    val splitId = getAndPossiblyMerge(null, record.pni, record.e164)
    Log.i(TAG, "Split off new recipient as $splitId (ACI-only recipient is $id)")
  }

  /**
   * Marks the user unregistered without splitting the contact into an ACI-only and PNI-only contact.
   */
  private fun markUnregisteredWithoutSplit(id: RecipientId) {
    val contentValues = contentValuesOf(
      REGISTERED to RegisteredState.NOT_REGISTERED.id,
      UNREGISTERED_TIMESTAMP to System.currentTimeMillis()
    )

    if (update(id, contentValues)) {
      Log.i(TAG, "[WithoutSplit] Newly marked $id as unregistered.")
      markNeedsSync(id)
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  /**
   * Removes the target recipient's E164+PNI, then creates a new recipient with that E164+PNI.
   * Done so we can match a split contact during storage sync.
   */
  fun splitForStorageSyncIfNecessary(aci: ACI) {
    val recipientId = getByAci(aci).getOrNull() ?: return
    val record = getRecord(recipientId)

    val pni = record.pni
    val e164 = record.e164?.takeIf { SignalE164Util.isPotentialNonShortCodeE164(it) }

    if (pni == null && e164 == null) {
      return
    }

    Log.i(TAG, "Splitting $recipientId for storage sync", true)

    writableDatabase
      .update(TABLE_NAME)
      .values(
        PNI_COLUMN to null,
        E164 to null,
        PNI_SIGNATURE_VERIFIED to 0
      )
      .where("$ID = ?", record.id)
      .run()

    getAndPossiblyMerge(null, pni, e164)
  }

  fun processIndividualCdsLookup(aci: ACI?, pni: PNI, e164: String): RecipientId {
    return getAndPossiblyMerge(aci = aci, pni = pni, e164 = e164)
  }

  /**
   * Processes CDSv2 results, merging recipients as necessary. Does not mark users as
   * registered.
   *
   * @return A set of [RecipientId]s that were updated/inserted.
   */
  fun bulkProcessCdsResult(mapping: Map<String, CdsV2Result>): Set<RecipientId> {
    val ids: MutableSet<RecipientId> = mutableSetOf()
    val db = writableDatabase

    db.beginTransaction()
    try {
      for ((e164, result) in mapping) {
        ids += getAndPossiblyMerge(aci = result.aci, pni = result.pni, e164 = e164, pniVerified = false, changeSelf = false)
      }

      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }

    return ids
  }

  fun bulkUpdatedRegisteredStatus(registered: Set<RecipientId>, unregistered: Collection<RecipientId>) {
    writableDatabase.withinTransaction {
      val existingRegistered: Set<RecipientId> = getRegistered()
      val needsMarkRegistered: Set<RecipientId> = registered - existingRegistered

      val registeredValues = contentValuesOf(
        REGISTERED to RegisteredState.REGISTERED.id,
        UNREGISTERED_TIMESTAMP to 0
      )

      val newlyRegistered: MutableSet<RecipientId> = mutableSetOf()

      for (id in needsMarkRegistered) {
        if (update(id, registeredValues)) {
          newlyRegistered += id
          setStorageIdIfNotSet(id)
          AppDependencies.databaseObserver.notifyRecipientChanged(id)
        }
      }

      if (newlyRegistered.isNotEmpty()) {
        Log.i(TAG, "Newly marked the following as registered: $newlyRegistered")
      }

      val newlyUnregistered: MutableSet<RecipientId> = mutableSetOf()

      val unregisteredValues = contentValuesOf(
        REGISTERED to RegisteredState.NOT_REGISTERED.id,
        UNREGISTERED_TIMESTAMP to System.currentTimeMillis()
      )

      for (id in unregistered) {
        if (update(id, unregisteredValues)) {
          newlyUnregistered += id
          AppDependencies.databaseObserver.notifyRecipientChanged(id)
        }
      }

      if (newlyUnregistered.isNotEmpty()) {
        Log.i(TAG, "Newly marked the following as unregistered: $newlyUnregistered")
      }
    }
  }

  /**
   * Takes a tuple of (e164, pni, aci) and incorporates it into our database.
   * It is assumed that we are in a transaction.
   *
   * @return The [RecipientId] of the resulting recipient.
   */
  @VisibleForTesting
  fun processPnpTuple(e164: String?, pni: PNI?, aci: ACI?, pniVerified: Boolean, changeSelf: Boolean = false): ProcessPnpTupleResult {
    val changeSet: PnpChangeSet = processPnpTupleToChangeSet(e164, pni, aci, pniVerified, changeSelf)

    val affectedIds: MutableSet<RecipientId> = mutableSetOf()
    val oldIds: MutableSet<RecipientId> = mutableSetOf()
    var changedNumberId: RecipientId? = null

    for (operation in changeSet.operations) {
      when (operation) {
        is PnpOperation.RemoveE164,
        is PnpOperation.RemovePni,
        is PnpOperation.SetAci,
        is PnpOperation.SetE164,
        is PnpOperation.SetPni -> {
          affectedIds.add(operation.recipientId)
        }

        is PnpOperation.Merge -> {
          oldIds.add(operation.secondaryId)
          affectedIds.add(operation.primaryId)
        }

        is PnpOperation.SessionSwitchoverInsert -> {}
        is PnpOperation.ChangeNumberInsert -> changedNumberId = operation.recipientId
      }
    }

    val finalId: RecipientId = writePnpChangeSetToDisk(changeSet, pni, pniVerified)

    return ProcessPnpTupleResult(
      finalId = finalId,
      requiredInsert = changeSet.id is PnpIdResolver.PnpInsert,
      affectedIds = affectedIds,
      oldIds = oldIds,
      changedNumberId = changedNumberId,
      operations = changeSet.operations.toList(),
      breadCrumbs = changeSet.breadCrumbs
    )
  }

  @VisibleForTesting
  fun writePnpChangeSetToDisk(changeSet: PnpChangeSet, inputPni: PNI?, pniVerified: Boolean): RecipientId {
    var hadThreadMerge = false
    for (operation in changeSet.operations) {
      when (operation) {
        is PnpOperation.RemoveE164 -> {
          writableDatabase
            .update(TABLE_NAME)
            .values(E164 to null)
            .where("$ID = ?", operation.recipientId)
            .run()
        }

        is PnpOperation.RemovePni -> {
          writableDatabase
            .update(TABLE_NAME)
            .values(
              PNI_COLUMN to null,
              PNI_SIGNATURE_VERIFIED to 0
            )
            .where("$ID = ?", operation.recipientId)
            .run()
        }

        is PnpOperation.SetAci -> {
          writableDatabase
            .update(TABLE_NAME)
            .values(
              ACI_COLUMN to operation.aci.toString(),
              REGISTERED to RegisteredState.REGISTERED.id,
              UNREGISTERED_TIMESTAMP to 0,
              PNI_SIGNATURE_VERIFIED to pniVerified.toInt()
            )
            .where("$ID = ?", operation.recipientId)
            .run()
        }

        is PnpOperation.SetE164 -> {
          writableDatabase
            .update(TABLE_NAME)
            .values(E164 to operation.e164)
            .where("$ID = ?", operation.recipientId)
            .run()
        }

        is PnpOperation.SetPni -> {
          writableDatabase
            .update(TABLE_NAME)
            .values(
              PNI_COLUMN to operation.pni.toString(),
              REGISTERED to RegisteredState.REGISTERED.id,
              UNREGISTERED_TIMESTAMP to 0,
              PNI_SIGNATURE_VERIFIED to 0
            )
            .where("$ID = ?", operation.recipientId)
            .run()
        }

        is PnpOperation.Merge -> {
          val mergeResult: MergeResult = merge(operation.primaryId, operation.secondaryId, inputPni, pniVerified)
          hadThreadMerge = hadThreadMerge || mergeResult.neededThreadMerge
        }

        is PnpOperation.SessionSwitchoverInsert -> {
          if (hadThreadMerge) {
            Log.d(TAG, "Skipping SSE insert because we already had a thread merge event.")
          } else {
            val threadId: Long? = threads.getThreadIdFor(operation.recipientId)
            if (threadId != null) {
              val event = SessionSwitchoverEvent(e164 = operation.e164 ?: "")
              try {
                SignalDatabase.messages.insertSessionSwitchoverEvent(operation.recipientId, threadId, event)
              } catch (e: Exception) {
                Log.e(TAG, "About to crash! Breadcrumbs: ${changeSet.breadCrumbs}, Operations: ${changeSet.operations}, ID: ${changeSet.id}", true)

                val allPnis: Set<PNI> = getAllPnis()
                val pnisWithSessions: Set<PNI> = sessions.findAllThatHaveAnySession(allPnis)
                Log.e(TAG, "We know of ${allPnis.size} PNIs, and there are sessions with ${pnisWithSessions.size} of them.", true)

                val record = getRecord(operation.recipientId)
                Log.e(TAG, "ID: ${record.id}, E164: ${record.e164}, ACI: ${record.aci}, PNI: ${record.pni}, Registered: ${record.registered}", true)

                if (record.aci != null && record.aci == SignalStore.account.aci) {
                  if (pnisWithSessions.contains(SignalStore.account.pni!!)) {
                    throw SseWithSelfAci(e)
                  } else {
                    throw SseWithSelfAciNoSession(e)
                  }
                }

                if (record.pni != null && record.pni == SignalStore.account.pni) {
                  if (pnisWithSessions.contains(SignalStore.account.pni!!)) {
                    throw SseWithSelfPni(e)
                  } else {
                    throw SseWithSelfPniNoSession(e)
                  }
                }

                if (record.e164 != null && record.e164 == SignalStore.account.e164) {
                  if (pnisWithSessions.contains(SignalStore.account.pni!!)) {
                    throw SseWithSelfE164(e)
                  } else {
                    throw SseWithSelfE164NoSession(e)
                  }
                }

                if (pnisWithSessions.isEmpty()) {
                  throw SseWithNoPniSessionsException(e)
                } else if (pnisWithSessions.size == 1) {
                  if (pnisWithSessions.first() == SignalStore.account.pni) {
                    throw SseWithASinglePniSessionForSelfException(e)
                  } else {
                    throw SseWithASinglePniSessionException(e)
                  }
                } else {
                  throw SseWithMultiplePniSessionsException(e)
                }
              }
            }
          }
        }

        is PnpOperation.ChangeNumberInsert -> {
          if (changeSet.id is PnpIdResolver.PnpNoopId) {
            SignalDatabase.messages.insertNumberChangeMessages(changeSet.id.recipientId)
          } else {
            throw IllegalStateException("There's a change number event on a newly-inserted recipient?")
          }
        }
      }
    }

    return when (changeSet.id) {
      is PnpIdResolver.PnpNoopId -> {
        changeSet.id.recipientId
      }

      is PnpIdResolver.PnpInsert -> {
        val id: Long = writableDatabase.insert(TABLE_NAME, null, buildContentValuesForNewUser(changeSet.id.e164, changeSet.id.pni, changeSet.id.aci, pniVerified))
        RecipientId.from(id)
      }
    }
  }

  /**
   * Takes a tuple of (e164, pni, aci) and converts that into a list of changes that would need to be made to
   * merge that data into our database.
   *
   * The database will be read, but not written to, during this function.
   * It is assumed that we are in a transaction.
   */
  @VisibleForTesting
  fun processPnpTupleToChangeSet(e164: String?, pni: PNI?, aci: ACI?, pniVerified: Boolean, changeSelf: Boolean = false): PnpChangeSet {
    check(e164 != null || pni != null || aci != null) { "Must provide at least one field!" }

    val breadCrumbs: MutableList<String> = mutableListOf()

    val partialData = PnpDataSet(
      e164 = e164,
      pni = pni,
      aci = aci,
      byE164 = e164?.let { getByE164(it).orElse(null) },
      byPni = pni?.let { getByPni(it).orElse(null) },
      byAci = aci?.let { getByAci(it).orElse(null) }
    )

    val allRequiredDbFields: MutableList<RecipientId?> = mutableListOf()
    if (e164 != null) {
      allRequiredDbFields += partialData.byE164
    }
    if (aci != null) {
      allRequiredDbFields += partialData.byAci
    }
    if (pni != null) {
      allRequiredDbFields += partialData.byPni
    }

    val allRequiredDbFieldPopulated: Boolean = allRequiredDbFields.all { it != null }

    // All IDs agree and the database is up-to-date
    if (partialData.commonId != null && allRequiredDbFieldPopulated) {
      breadCrumbs.add("CommonIdAndUpToDate")
      return PnpChangeSet(id = PnpIdResolver.PnpNoopId(partialData.commonId), breadCrumbs = breadCrumbs)
    }

    // All ID's agree, but we need to update the database
    if (partialData.commonId != null && !allRequiredDbFieldPopulated) {
      breadCrumbs.add("CommonIdButNeedsUpdate")
      return processNonMergePnpUpdate(e164, pni, aci, commonId = partialData.commonId, pniVerified = pniVerified, changeSelf = changeSelf, breadCrumbs = breadCrumbs)
    }

    // Nothing matches
    if (partialData.byE164 == null && partialData.byPni == null && partialData.byAci == null) {
      breadCrumbs += "NothingMatches"
      return PnpChangeSet(
        id = PnpIdResolver.PnpInsert(
          e164 = e164,
          pni = pni,
          aci = aci
        ),
        breadCrumbs = breadCrumbs
      )
    }

    // At this point, we know that records have been found for at least two of the fields,
    // and that there are at least two unique IDs among the records.
    //
    // In other words, *some* sort of merging of data must now occur.
    // It may be that some data just gets shuffled around, or it may be that
    // two or more records get merged into one record, with the others being deleted.

    breadCrumbs += "NeedsMerge"

    val preMergeData = partialData.copy(
      e164Record = partialData.byE164?.let { getRecord(it) },
      pniRecord = partialData.byPni?.let { getRecord(it) },
      aciRecord = partialData.byAci?.let { getRecord(it) }
    )

    check(preMergeData.commonId == null)
    check(listOfNotNull(preMergeData.byE164, preMergeData.byPni, preMergeData.byAci).size >= 2)

    val operations: LinkedHashSet<PnpOperation> = linkedSetOf()

    operations += processPossibleE164PniMerge(preMergeData, pniVerified, changeSelf, breadCrumbs)
    operations += processPossiblePniAciMerge(preMergeData.perform(operations), pniVerified, changeSelf, breadCrumbs)
    operations += processPossibleE164AciMerge(preMergeData.perform(operations), pniVerified, changeSelf, breadCrumbs)

    val postMergeData: PnpDataSet = preMergeData.perform(operations)
    val primaryId: RecipientId = listOfNotNull(postMergeData.byAci, postMergeData.byE164, postMergeData.byPni).first()

    if (postMergeData.byAci == null && aci != null) {
      breadCrumbs += "FinalUpdateAci"
      operations += PnpOperation.SetAci(
        recipientId = primaryId,
        aci = aci
      )

      if (needsSessionSwitchoverEvent(pniVerified, postMergeData.pni, aci)) {
        breadCrumbs += "FinalUpdateAciSSE"
        operations += PnpOperation.SessionSwitchoverInsert(
          recipientId = primaryId,
          e164 = postMergeData.e164
        )
      }
    }

    if (postMergeData.byE164 == null && e164 != null && (changeSelf || notSelf(e164, pni, aci))) {
      breadCrumbs += "FinalUpdateE164"
      operations += PnpOperation.SetE164(
        recipientId = primaryId,
        e164 = e164
      )
    }

    if (postMergeData.byPni == null && pni != null) {
      breadCrumbs += "FinalUpdatePni"
      operations += PnpOperation.SetPni(
        recipientId = primaryId,
        pni = pni
      )
    }

    sessionSwitchoverEventIfNeeded(pniVerified, preMergeData.pniRecord, postMergeData.pniRecord)?.let {
      breadCrumbs += "FinalUpdateSSEPniRecord"
      operations += it
    }

    sessionSwitchoverEventIfNeeded(pniVerified, preMergeData.aciRecord, postMergeData.aciRecord)?.let {
      breadCrumbs += "FinalUpdateSSEPniAciRecord"
      operations += it
    }

    return PnpChangeSet(
      id = PnpIdResolver.PnpNoopId(primaryId),
      operations = operations,
      breadCrumbs = breadCrumbs
    )
  }

  /**
   * If all of the non-null fields match a single recipient, return it. Otherwise null.
   */
  private fun getRecipientIdIfAllFieldsMatch(aci: ACI?, pni: PNI?, e164: String?): RecipientId? {
    if (aci == null && pni == null && e164 == null) {
      return null
    }

    val columns = listOf(
      ACI_COLUMN to aci?.toString(),
      PNI_COLUMN to pni?.toString(),
      E164 to e164
    ).filter { it.second != null }

    val query = columns
      .map { "${it.first} = ?" }
      .joinToString(separator = " AND ")

    val args: Array<String> = columns.map { it.second!! }.toTypedArray()

    val ids: List<Long> = readableDatabase
      .select(ID)
      .from(TABLE_NAME)
      .where(query, args)
      .run()
      .readToList { it.requireLong(ID) }

    return if (ids.size == 1) {
      RecipientId.from(ids[0])
    } else {
      null
    }
  }

  /**
   * A session switchover event indicates a situation where we start communicating with a different session that we were before.
   * If a switchover is "verified" (i.e. proven safe cryptographically by the sender), then this doesn't require a user-visible event.
   * But if it's not verified and we're switching from one established session to another, the user needs to be aware.
   */
  private fun needsSessionSwitchoverEvent(pniVerified: Boolean, oldServiceId: ServiceId?, newServiceId: ServiceId?): Boolean {
    return !pniVerified &&
      oldServiceId != null &&
      newServiceId != null &&
      oldServiceId != newServiceId &&
      sessions.hasAnySessionFor(oldServiceId.toString()) &&
      identities.getIdentityStoreRecord(oldServiceId)?.identityKey != identities.getIdentityStoreRecord(newServiceId)?.identityKey
  }

  /**
   * For details on SSE's, see [needsSessionSwitchoverEvent]. This method is just a helper around comparing service ID's from two
   * records and turning it into a possible event.
   */
  private fun sessionSwitchoverEventIfNeeded(pniVerified: Boolean, oldRecord: RecipientRecord?, newRecord: RecipientRecord?): PnpOperation? {
    return if (oldRecord != null && newRecord != null && oldRecord.serviceId == oldRecord.pni && newRecord.serviceId == newRecord.aci && needsSessionSwitchoverEvent(pniVerified, oldRecord.serviceId, newRecord.serviceId)) {
      PnpOperation.SessionSwitchoverInsert(
        recipientId = newRecord.id,
        e164 = newRecord.e164
      )
    } else {
      null
    }
  }

  private fun notSelf(data: PnpDataSet): Boolean {
    return notSelf(data.e164, data.pni, data.aci)
  }

  private fun notSelf(e164: String?, pni: PNI?, aci: ACI?): Boolean {
    return (e164 == null || e164 != SignalStore.account.e164) &&
      (pni == null || pni != SignalStore.account.pni) &&
      (aci == null || aci != SignalStore.account.aci)
  }

  private fun isSelf(data: PnpDataSet): Boolean {
    return isSelf(data.e164, data.pni, data.aci)
  }

  private fun isSelf(e164: String?, pni: PNI?, aci: ACI?): Boolean {
    return (e164 != null && e164 == SignalStore.account.e164) ||
      (pni != null && pni == SignalStore.account.pni) ||
      (aci != null && aci == SignalStore.account.aci)
  }

  private fun processNonMergePnpUpdate(e164: String?, pni: PNI?, aci: ACI?, pniVerified: Boolean, changeSelf: Boolean, commonId: RecipientId, breadCrumbs: MutableList<String>): PnpChangeSet {
    val record: RecipientRecord = getRecord(commonId)

    val operations: LinkedHashSet<PnpOperation> = linkedSetOf()

    // This is a special case. The ACI passed in doesn't match the common record. We can't change ACIs, so we need to make a new record.
    if (aci != null && aci != record.aci && record.aci != null) {
      breadCrumbs += "AciDoesNotMatchCommonRecord"

      if (record.e164 == e164 && (changeSelf || notSelf(e164, pni, aci))) {
        breadCrumbs += "StealingE164"
        operations += PnpOperation.RemoveE164(record.id)
        operations += PnpOperation.RemovePni(record.id)
      } else if (record.pni == pni) {
        breadCrumbs += "StealingPni"
        operations += PnpOperation.RemovePni(record.id)
      }

      val insertE164: String? = if (changeSelf || notSelf(e164, pni, aci)) e164 else null
      val insertPni: PNI? = if (changeSelf || notSelf(e164, pni, aci)) pni else null

      return PnpChangeSet(
        id = PnpIdResolver.PnpInsert(insertE164, insertPni, aci),
        operations = operations,
        breadCrumbs = breadCrumbs
      )
    }

    var updatedNumber = false
    if (e164 != null && record.e164 != e164 && (changeSelf || notSelf(e164, pni, aci))) {
      operations += PnpOperation.SetE164(
        recipientId = commonId,
        e164 = e164
      )
      updatedNumber = true
    }

    if (pni != null && record.pni != pni) {
      operations += PnpOperation.SetPni(
        recipientId = commonId,
        pni = pni
      )
    }

    if (aci != null && record.aci != aci) {
      operations += PnpOperation.SetAci(
        recipientId = commonId,
        aci = aci
      )
    }

    if (record.e164 != null && updatedNumber && notSelf(e164, pni, aci) && !record.isBlocked) {
      breadCrumbs += "NonMergeChangeNumber"
      operations += PnpOperation.ChangeNumberInsert(
        recipientId = commonId,
        oldE164 = record.e164,
        newE164 = e164!!
      )
    }

    val oldServiceId: ServiceId? = record.aci ?: record.pni
    val newServiceId: ServiceId? = aci ?: pni ?: oldServiceId

    if (needsSessionSwitchoverEvent(pniVerified, oldServiceId, newServiceId)) {
      breadCrumbs += "NonMergeSSE"
      operations += PnpOperation.SessionSwitchoverInsert(recipientId = commonId, e164 = record.e164 ?: e164)
    }

    return PnpChangeSet(
      id = PnpIdResolver.PnpNoopId(commonId),
      operations = operations,
      breadCrumbs = breadCrumbs
    )
  }

  /**
   * Resolves any possible E164-PNI conflicts/merges. In these situations, the E164-based row is more dominant
   * and can "steal" data from PNI-based rows, or merge PNI-based rows into itself.
   *
   * We do have to be careful when merging/stealing data to leave possible ACI's that could be on the PNI
   * row alone: remember, ACI's are forever-bound to a given RecipientId.
   */
  private fun processPossibleE164PniMerge(data: PnpDataSet, pniVerified: Boolean, changeSelf: Boolean, breadCrumbs: MutableList<String>): LinkedHashSet<PnpOperation> {
    // Filter to ensure that we're only looking at situations where a PNI and E164 record both exist but do not match
    if (data.pni == null || data.byPni == null || data.pniRecord == null || data.e164 == null || data.byE164 == null || data.e164Record == null || data.e164Record.id == data.pniRecord.id) {
      return linkedSetOf()
    }

    // We have found records for both the E164 and PNI, and they're different
    breadCrumbs += "E164PniMerge"

    if (!changeSelf && isSelf(data)) {
      breadCrumbs += "ChangeSelfPreventsE164PniMerge"
      return linkedSetOf()
    }

    val operations: LinkedHashSet<PnpOperation> = linkedSetOf()

    if (data.pniRecord.pniOnly()) {
      // The PNI record only has a single identifier. We know we must merge.
      breadCrumbs += "PniOnly"

      if (data.e164Record.pni != null) {
        // The e164 record we're merging into has a PNI already. This means that we've entered an 'unstable PNI mapping' scenario.
        // This isn't expected, but we need to handle it gracefully and merge the two rows together.
        operations += PnpOperation.RemovePni(data.byE164)

        if (needsSessionSwitchoverEvent(pniVerified, data.e164Record.pni, data.pni)) {
          breadCrumbs += "E164IdentityMismatchesPniIdentity"
          operations += PnpOperation.SessionSwitchoverInsert(data.byE164, data.e164)
        }
      }

      operations += PnpOperation.Merge(
        primaryId = data.byE164,
        secondaryId = data.byPni
      )
    } else {
      // The record we're taking data from also has either an ACI or e164, so we need to leave that data behind

      breadCrumbs += if (data.pniRecord.aci != null && data.pniRecord.e164 != null) {
        "PniRecordHasE164AndAci"
      } else if (data.pniRecord.aci != null) {
        "PniRecordHasAci"
      } else {
        "PniRecordHasE164"
      }

      // Move the PNI from the PNI record to the e164 record
      operations += PnpOperation.RemovePni(data.byPni)
      operations += PnpOperation.SetPni(
        recipientId = data.byE164,
        pni = data.pni
      )

      // By migrating the PNI to the e164 record, we may cause an SSE
      if (needsSessionSwitchoverEvent(pniVerified, data.e164Record.serviceId, data.e164Record.aci ?: data.pni)) {
        breadCrumbs += "PniE164SSE"
        operations += PnpOperation.SessionSwitchoverInsert(recipientId = data.byE164, e164 = data.e164Record.e164)
      }

      // This is a defensive move where we put an SSE in the session we stole the PNI from and where we're moving it to in order
      // to avoid a multi-step PNI swap. You could imagine that we might remove the PNI in this function call, but then add one back
      // in the next function call, and each step on it's own would think that no SSE is necessary. Given that this scenario only
      // happens with an unstable PNI-E164 mapping, we get out ahead of it by putting an SSE in both preemptively.
      if (!pniVerified && data.pniRecord.aci == null && sessions.hasAnySessionFor(data.pni.toString())) {
        breadCrumbs += "DefensiveSSEByPni"
        operations += PnpOperation.SessionSwitchoverInsert(recipientId = data.byPni, e164 = data.pniRecord.e164)

        if (data.e164Record.aci == null) {
          breadCrumbs += "DefensiveSSEByE164"
          operations += PnpOperation.SessionSwitchoverInsert(recipientId = data.byE164, e164 = data.e164Record.e164)
        }
      }
    }

    return operations
  }

  /**
   * Resolves any possible PNI-ACI conflicts/merges. In these situations, the ACI-based row is more dominant
   * and can "steal" data from PNI-based rows, or merge PNI-based rows into itself.
   */
  private fun processPossiblePniAciMerge(data: PnpDataSet, pniVerified: Boolean, changeSelf: Boolean, breadCrumbs: MutableList<String>): LinkedHashSet<PnpOperation> {
    // Filter to ensure that we're only looking at situations where a PNI and ACI record both exist but do not match
    if (data.pni == null || data.byPni == null || data.pniRecord == null || data.aci == null || data.byAci == null || data.aciRecord == null || data.pniRecord.id == data.aciRecord.id) {
      return linkedSetOf()
    }

    // We have found records for both the PNI and ACI, and they're different
    breadCrumbs += "PniAciMerge"

    if (!changeSelf && isSelf(data)) {
      breadCrumbs += "ChangeSelfPreventsPniAciMerge"
      return linkedSetOf()
    }

    val operations: LinkedHashSet<PnpOperation> = linkedSetOf()

    // The PNI record only has a single identifier. We know we must merge.
    if (data.pniRecord.pniOnly()) {
      breadCrumbs += "PniOnly"

      if (data.aciRecord.pni != null) {
        operations += PnpOperation.RemovePni(data.byAci)
      }

      operations += PnpOperation.Merge(
        primaryId = data.byAci,
        secondaryId = data.byPni
      )
    } else if (data.pniRecord.aci == null && (data.e164 == null || data.pniRecord.e164 == data.e164)) {
      // The PNI has no ACI and possibly some e164. We're going to be stealing all of it's fields,
      // so this is basically a merge with a little bit of extra prep.
      breadCrumbs += "PniRecordHasNoAci"

      if (data.aciRecord.pni != null) {
        operations += PnpOperation.RemovePni(data.byAci)
      }

      val newE164 = data.pniRecord.e164 ?: data.e164

      if (data.aciRecord.e164 != null && data.aciRecord.e164 != newE164 && newE164 != null) {
        operations += PnpOperation.RemoveE164(data.byAci)

        // This also becomes a change number event
        if (notSelf(data) && !data.aciRecord.isBlocked) {
          breadCrumbs += "PniMatchingE164NoAciChangeNumber"
          operations += PnpOperation.ChangeNumberInsert(
            recipientId = data.byAci,
            oldE164 = data.aciRecord.e164,
            newE164 = newE164
          )
        }
      }

      operations += PnpOperation.Merge(
        primaryId = data.byAci,
        secondaryId = data.byPni
      )
    } else {
      // The PNI record has a different ACI, meaning we need to steal what we need and leave the rest behind

      breadCrumbs += if (data.pniRecord.aci != null && data.pniRecord.e164 != data.e164) {
        "PniRecordHasAci"
      } else if (data.pniRecord.aci != null) {
        "PniRecordHasAci"
      } else {
        "PniRecordHasNonMatchingE164"
      }

      operations += PnpOperation.RemovePni(data.byPni)

      operations += PnpOperation.SetPni(
        recipientId = data.byAci,
        pni = data.pni
      )

      if (data.e164 != null && data.aciRecord.e164 != data.e164) {
        if (data.pniRecord.e164 == data.e164) {
          operations += PnpOperation.RemoveE164(
            recipientId = data.byPni
          )
        }

        operations += PnpOperation.SetE164(
          recipientId = data.byAci,
          e164 = data.e164
        )

        if (data.aciRecord.e164 != null && notSelf(data) && !data.aciRecord.isBlocked) {
          breadCrumbs += "PniHasExtraFieldChangeNumber"
          operations += PnpOperation.ChangeNumberInsert(
            recipientId = data.byAci,
            oldE164 = data.aciRecord.e164,
            newE164 = data.e164
          )
        }
      }
    }

    return operations
  }

  /**
   * Resolves any possible E164-ACI conflicts/merges. In these situations, the ACI-based row is more dominant
   * and can "steal" data from E164-based rows, or merge E164-based rows into itself.
   */
  private fun processPossibleE164AciMerge(data: PnpDataSet, pniVerified: Boolean, changeSelf: Boolean, breadCrumbs: MutableList<String>): List<PnpOperation> {
    // Filter to ensure that we're only looking at situations where a E164 and ACI record both exist but do not match
    if (data.e164 == null || data.byE164 == null || data.e164Record == null || data.aci == null || data.byAci == null || data.aciRecord == null || data.e164Record.id == data.aciRecord.id) {
      return emptyList()
    }

    // We have found records for both the E164 and ACI, and they're different
    breadCrumbs += "E164AciMerge"

    if (!changeSelf && isSelf(data)) {
      breadCrumbs += "ChangeSelfPreventsE164AciMerge"
      return emptyList()
    }

    val operations: MutableList<PnpOperation> = mutableListOf()

    // The E164 record only has a single identifier. We know we must merge.
    if (data.e164Record.e164Only()) {
      breadCrumbs += "E164Only"

      if (data.aciRecord.e164 != null && data.aciRecord.e164 != data.e164) {
        operations += PnpOperation.RemoveE164(data.byAci)
      }

      operations += PnpOperation.Merge(
        primaryId = data.byAci,
        secondaryId = data.byE164
      )

      if (data.aciRecord.e164 != null && data.aciRecord.e164 != data.e164 && notSelf(data) && !data.aciRecord.isBlocked) {
        breadCrumbs += "E164OnlyChangeNumber"
        operations += PnpOperation.ChangeNumberInsert(
          recipientId = data.byAci,
          oldE164 = data.aciRecord.e164,
          newE164 = data.e164
        )
      }
    } else if (data.e164Record.pni != null && data.e164Record.pni == data.pni) {
      // The E164 record also has the PNI on it. We're going to be stealing both fields,
      // so this is basically a merge with a little bit of extra prep.
      breadCrumbs += "E164RecordHasMatchingPni"

      if (data.aciRecord.pni != null) {
        operations += PnpOperation.RemovePni(data.byAci)
      }

      if (data.aciRecord.e164 != null && data.aciRecord.e164 != data.e164) {
        operations += PnpOperation.RemoveE164(data.byAci)
      }

      operations += PnpOperation.Merge(
        primaryId = data.byAci,
        secondaryId = data.byE164
      )

      if (data.aciRecord.e164 != null && data.aciRecord.e164 != data.e164 && notSelf(data) && !data.aciRecord.isBlocked) {
        breadCrumbs += "E164MatchingPniChangeNumber"
        operations += PnpOperation.ChangeNumberInsert(
          recipientId = data.byAci,
          oldE164 = data.aciRecord.e164,
          newE164 = data.e164
        )
      }
    } else {
      check(data.e164Record.pni == null || data.e164Record.pni != data.pni)
      breadCrumbs += "E164RecordHasNonMatchingPni"

      operations += PnpOperation.RemoveE164(data.byE164)

      operations += PnpOperation.SetE164(
        recipientId = data.byAci,
        e164 = data.e164
      )

      if (data.aciRecord.e164 != null && data.aciRecord.e164 != data.e164 && notSelf(data) && !data.aciRecord.isBlocked) {
        breadCrumbs += "E164NonMatchingPniChangeNumber"
        operations += PnpOperation.ChangeNumberInsert(
          recipientId = data.byAci,
          oldE164 = data.aciRecord.e164,
          newE164 = data.e164
        )
      }
    }

    return operations
  }

  fun getRegistered(): Set<RecipientId> {
    val results: MutableSet<RecipientId> = mutableSetOf()

    readableDatabase.query(TABLE_NAME, ID_PROJECTION, "$REGISTERED = ? and $HIDDEN = ?", arrayOf("1", "${Recipient.HiddenState.NOT_HIDDEN.serialize()}"), null, null, null).use { cursor ->
      while (cursor != null && cursor.moveToNext()) {
        results += RecipientId.from(cursor.getLong(cursor.getColumnIndexOrThrow(ID)))
      }
    }

    return results
  }

  fun getSystemContacts(): List<RecipientId> {
    val results: MutableList<RecipientId> = LinkedList()

    readableDatabase.query(TABLE_NAME, ID_PROJECTION, "$SYSTEM_JOINED_NAME IS NOT NULL AND $SYSTEM_JOINED_NAME != \'\'", null, null, null, null).use { cursor ->
      while (cursor != null && cursor.moveToNext()) {
        results.add(RecipientId.from(cursor.getLong(cursor.getColumnIndexOrThrow(ID))))
      }
    }

    return results
  }

  /** True if the recipient exists and is muted, otherwise false. */
  fun isMuted(id: RecipientId): Boolean {
    return readableDatabase
      .select(MUTE_UNTIL)
      .from(TABLE_NAME)
      .where("$ID = ?", id)
      .run()
      .readToSingleBoolean()
  }

  /** True if the recipient exists and is blocked, otherwise false. */
  fun isBlocked(id: RecipientId): Boolean {
    return readableDatabase
      .select(BLOCKED)
      .from(TABLE_NAME)
      .where("$ID = ?", id)
      .run()
      .readToSingleBoolean()
  }

  /** All e164's that are eligible for having a signal link added to their system contact entry. */
  fun getE164sForSystemContactLinks(): Set<String> {
    return readableDatabase
      .select(E164)
      .from(TABLE_NAME)
      .where("$REGISTERED = ? AND $HIDDEN = ? AND $E164 NOT NULL AND $PHONE_NUMBER_DISCOVERABLE != ?", RegisteredState.REGISTERED.id, Recipient.HiddenState.NOT_HIDDEN.serialize(), PhoneNumberDiscoverableState.NOT_DISCOVERABLE.id)
      .run()
      .readToSet { cursor ->
        cursor.requireNonNullString(E164)
      }
  }

  fun queryByInternalFields(query: String): List<RecipientRecord> {
    if (query.isBlank()) {
      return emptyList()
    }

    return readableDatabase
      .select()
      .from(TABLE_NAME)
      .where("$ID LIKE ? OR $ACI_COLUMN LIKE ? OR $PNI_COLUMN LIKE ?", "%$query%", "%$query%", "%$query%")
      .run()
      .readToList { cursor ->
        RecipientTableCursorUtil.getRecord(context, cursor)
      }
  }

  fun getSignalContacts(includeSelfMode: IncludeSelfMode): Cursor {
    return getSignalContacts(includeSelfMode, "$SORT_NAME, $SYSTEM_JOINED_NAME, $SEARCH_PROFILE_NAME, $USERNAME, $E164")
  }

  fun getSignalContactsCount(includeSelfMode: IncludeSelfMode): Int {
    return getSignalContacts(includeSelfMode).count
  }

  /**
   * Every registered recipient linked to a system contact, with that contact's lookup key.
   *
   * The key comes from the uri path, not its last segment, which may be a legacy Data row id or a stale
   * contact id. Two numbers on one contact share a lookup key and are separate Signal accounts, so all of
   * them are kept.
   */
  fun getSystemContactLinks(): List<SystemContactLink> {
    return readableDatabase
      .select(ID, E164, SYSTEM_CONTACT_URI, NICKNAME_JOINED_NAME, NICKNAME_GIVEN_NAME)
      .from(TABLE_NAME)
      .where(
        "$REGISTERED = ? AND $SYSTEM_CONTACT_URI NOT NULL AND $BLOCKED = 0 AND $HIDDEN = 0 AND $ID != ?",
        RegisteredState.REGISTERED.id,
        Recipient.self().id.serialize()
      )
      .orderBy(ID)
      .run()
      .readToList { cursor ->
        val lookupKey = SystemContactsRepository.lookupKeyFromLookupUri(cursor.requireString(SYSTEM_CONTACT_URI))

        if (lookupKey == null) {
          null
        } else {
          SystemContactLink(
            lookupKey = lookupKey,
            recipientId = RecipientId.from(cursor.requireLong(ID)),
            e164 = cursor.requireString(E164),
            nickname = Util.getFirstNonEmpty(cursor.requireString(NICKNAME_JOINED_NAME), cursor.requireString(NICKNAME_GIVEN_NAME)).nullIfBlank()
          )
        }
      }
      .filterNotNull()
  }

  /**
   * Registered recipients for the contact index.
   *
   * [excludeSystemContacts] must be false when the address book is not being read, since those
   * recipients would otherwise be in neither half of the index.
   */
  fun getSignalOnlyContactsForIndex(excludeSystemContacts: Boolean): List<SignalOnlyContact> {
    val systemContactFilter = if (excludeSystemContacts) "$SYSTEM_CONTACT_URI IS NULL AND " else ""

    return readableDatabase
      .select(ID, NICKNAME_JOINED_NAME, NICKNAME_GIVEN_NAME, SYSTEM_JOINED_NAME, SYSTEM_GIVEN_NAME, PROFILE_JOINED_NAME, PROFILE_GIVEN_NAME, USERNAME, E164, EMAIL)
      .from(TABLE_NAME)
      .where(
        "$REGISTERED = ? AND $PROFILE_SHARING = 1 AND $systemContactFilter$GROUP_ID IS NULL AND $BLOCKED = 0 AND $HIDDEN = 0 AND $ID != ?",
        RegisteredState.REGISTERED.id,
        Recipient.self().id.serialize()
      )
      .run()
      .readToList { cursor ->
        SignalOnlyContact(
          recipientId = RecipientId.from(cursor.requireLong(ID)),
          nickname = Util.getFirstNonEmpty(cursor.requireString(NICKNAME_JOINED_NAME), cursor.requireString(NICKNAME_GIVEN_NAME)).nullIfBlank(),
          systemName = Util.getFirstNonEmpty(cursor.requireString(SYSTEM_JOINED_NAME), cursor.requireString(SYSTEM_GIVEN_NAME)).nullIfBlank(),
          profileName = Util.getFirstNonEmpty(cursor.requireString(PROFILE_JOINED_NAME), cursor.requireString(PROFILE_GIVEN_NAME)).nullIfBlank(),
          username = cursor.requireString(USERNAME).nullIfBlank(),
          e164 = cursor.requireString(E164).nullIfBlank(),
          email = cursor.requireString(EMAIL).nullIfBlank()
        )
      }
  }

  data class SystemContactLink(
    val lookupKey: String,
    val recipientId: RecipientId,
    val e164: String?,
    val nickname: String?
  ) {
    override fun toString(): String = "SystemContactLink(recipientId=$recipientId)"
  }

  data class SignalOnlyContact(
    val recipientId: RecipientId,
    val nickname: String?,
    val systemName: String?,
    val profileName: String?,
    val username: String?,
    val e164: String?,
    val email: String?
  )

  private fun searchProjection(includeSelfMode: IncludeSelfMode): Array<String> {
    return when (includeSelfMode) {
      is IncludeSelfMode.IncludeWithRemap -> {
        val selfId = Recipient.self().id.toLong()
        arrayOf(
          ID,
          """CASE WHEN ${TABLE_NAME}.$ID = $selfId THEN '${includeSelfMode.title}' ELSE $SYSTEM_JOINED_NAME END AS $SYSTEM_JOINED_NAME""",
          E164,
          EMAIL,
          SYSTEM_PHONE_LABEL,
          SYSTEM_PHONE_TYPE,
          REGISTERED,
          ABOUT,
          ABOUT_EMOJI,
          EXTRAS,
          GROUPS_IN_COMMON,
          """CASE WHEN ${TABLE_NAME}.$ID = $selfId THEN '${includeSelfMode.title}' ELSE COALESCE(NULLIF($PROFILE_JOINED_NAME, ''), NULLIF($PROFILE_GIVEN_NAME, '')) END AS $SEARCH_PROFILE_NAME""",
          """
            CASE WHEN ${TABLE_NAME}.$ID = $selfId THEN '${includeSelfMode.title.lowercase()}' ELSE
            LOWER(
              COALESCE(
                NULLIF($NICKNAME_JOINED_NAME, ''),
                NULLIF($NICKNAME_GIVEN_NAME, ''),
                NULLIF($SYSTEM_JOINED_NAME, ''),
                NULLIF($SYSTEM_GIVEN_NAME, ''),
                NULLIF($PROFILE_JOINED_NAME, ''),
                NULLIF($PROFILE_GIVEN_NAME, ''),
                NULLIF($SHARED_GIVEN_NAME, ''),
                NULLIF($SHARED_FAMILY_NAME, ''),
                NULLIF($USERNAME, '')
              )
            ) END AS $SORT_NAME
          """
        )
      }

      IncludeSelfMode.IncludeWithoutRemap,
      IncludeSelfMode.Exclude -> SEARCH_PROJECTION_WITHOUT_SELF_REMAP
    }
  }

  private fun getSignalContacts(includeSelfMode: IncludeSelfMode, orderBy: String? = null): Cursor {
    val searchSelection = ContactSearchSelection.Builder()
      .withRegistered(true)
      .withGroups(false)
      .withVerified(true)
      .excludeId(if (includeSelfMode.includeSelf) null else Recipient.self().id)
      .build()
    val selection = searchSelection.where
    val args = searchSelection.args

    return readableDatabase.query(TABLE_NAME, searchProjection(includeSelfMode), selection, args, null, null, orderBy)
  }

  fun querySignalContacts(contactSearchQuery: ContactSearchQuery): Cursor? {
    val query = SqlUtil.buildCaseInsensitiveGlobPattern(contactSearchQuery.query.trim())

    val searchSelection = ContactSearchSelection.Builder()
      .withRegistered(true)
      .withGroups(false)
      .withVerified(true)
      .excludeId(if (contactSearchQuery.includeSelfMode.includeSelf) null else Recipient.self().id)
      .withSearchQuery(query)
      .build()
    val selection = searchSelection.where
    val args = searchSelection.args
    val orderBy = "${if (contactSearchQuery.contactSearchSortOrder == ContactSearchSortOrder.RECENCY) "${ThreadTable.TABLE_NAME}.${ThreadTable.DATE} DESC, " else ""}$SORT_NAME, $SYSTEM_JOINED_NAME, $SEARCH_PROFILE_NAME, $E164"

    //language=roomsql
    val join = if (contactSearchQuery.contactSearchSortOrder == ContactSearchSortOrder.RECENCY) {
      "LEFT OUTER JOIN ${ThreadTable.TABLE_NAME} ON ${ThreadTable.TABLE_NAME}.${ThreadTable.RECIPIENT_ID} = $TABLE_NAME.$ID"
    } else {
      ""
    }

    return if (contactSearchQuery.contactSearchSortOrder == ContactSearchSortOrder.RECENCY) {
      val ambiguous = listOf(ID)
      val projection = searchProjection(contactSearchQuery.includeSelfMode).map {
        if (it in ambiguous) "$TABLE_NAME.$it" else it
      } + "${ThreadTable.TABLE_NAME}.${ThreadTable.DATE}"

      //language=roomsql
      readableDatabase.query(
        """
          SELECT ${projection.joinToString(",")}
          FROM $TABLE_NAME
          $join
          WHERE $selection
          ORDER BY $orderBy
        """.trimIndent(),
        args
      )
    } else {
      readableDatabase.query(TABLE_NAME, searchProjection(contactSearchQuery.includeSelfMode), selection, args, null, null, orderBy)
    }
  }

  fun querySignalContactLetterHeaders(inputQuery: String, includeSelfMode: IncludeSelfMode, includePush: Boolean, includeSms: Boolean): Map<RecipientId, String> {
    val searchSelection = ContactSearchSelection.Builder()
      .withRegistered(includePush)
      .withNonRegistered(includeSms)
      .withGroups(false)
      .withVerified(true)
      .excludeId(if (includeSelfMode.includeSelf) null else Recipient.self().id)
      .withSearchQuery(inputQuery)
      .build()

    return readableDatabase.query(
      """
        SELECT
          _id,
          UPPER(SUBSTR($SORT_NAME, 0, 2)) AS letter_header
        FROM (
          SELECT ${searchProjection(includeSelfMode).joinToString(", ")}
          FROM recipient
          WHERE ${searchSelection.where}
          ORDER BY $SORT_NAME, $SYSTEM_JOINED_NAME, $SEARCH_PROFILE_NAME, $E164
        )
        GROUP BY letter_header
      """,
      searchSelection.args
    ).use { cursor ->
      if (cursor.count == 0) {
        emptyMap()
      } else {
        val resultsMap = mutableMapOf<RecipientId, String>()
        while (cursor.moveToNext()) {
          cursor.requireString("letter_header")?.let {
            resultsMap[RecipientId.from(cursor.requireLong(ID))] = it
          }
        }

        resultsMap
      }
    }
  }

  fun getNonGroupContacts(includeSelfMode: IncludeSelfMode): Cursor? {
    val searchSelection = ContactSearchSelection.Builder()
      .withRegistered(true)
      .withNonRegistered(true)
      .withGroups(false)
      .withVerified(true)
      .excludeId(if (includeSelfMode.includeSelf) null else Recipient.self().id)
      .build()
    val orderBy = orderByPreferringAlphaOverNumeric(SORT_NAME) + ", " + E164
    return readableDatabase.query(TABLE_NAME, searchProjection(includeSelfMode), searchSelection.where, searchSelection.args, null, null, orderBy)
  }

  fun getGroupMemberContacts(): Cursor? {
    val searchSelection = ContactSearchSelection.Builder()
      .withGroupMembers(true)
      .excludeId(Recipient.self().id)
      .build()

    val orderBy = orderByPreferringAlphaOverNumeric(SORT_NAME) + ", " + E164
    return readableDatabase.query(TABLE_NAME, searchProjection(IncludeSelfMode.Exclude), searchSelection.where, searchSelection.args, null, null, orderBy)
  }

  fun queryGroupMemberContacts(inputQuery: String): Cursor? {
    val query = SqlUtil.buildCaseInsensitiveGlobPattern(inputQuery)
    val searchSelection = ContactSearchSelection.Builder()
      .withGroupMembers(true)
      .excludeId(Recipient.self().id)
      .withSearchQuery(query)
      .build()

    val selection = searchSelection.where
    val args = searchSelection.args
    val orderBy = orderByPreferringAlphaOverNumeric(SORT_NAME) + ", " + E164

    return readableDatabase.query(TABLE_NAME, searchProjection(IncludeSelfMode.Exclude), selection, args, null, null, orderBy)
  }

  fun queryGroupMemberContactsForGroup(groupId: GroupId, inputQuery: String, selfTitle: String): Cursor? {
    val orderBy = orderByPreferringAlphaOverNumeric(SORT_NAME) + ", " + E164
    val queryFilter = if (inputQuery.isNotEmpty()) "AND ($SORT_NAME GLOB ? OR $USERNAME GLOB ?)" else ""

    val selection = """
      $ID IN (SELECT ${GroupTable.MembershipTable.RECIPIENT_ID} FROM ${GroupTable.MembershipTable.TABLE_NAME} WHERE ${GroupTable.MembershipTable.GROUP_ID} = ?)
      $queryFilter
    """

    val args = if (queryFilter.isBlank()) {
      mutableListOf(groupId.toString())
    } else {
      val query = SqlUtil.buildCaseInsensitiveGlobPattern(inputQuery)
      mutableListOf(groupId.toString(), query, query)
    }

    return readableDatabase.query(TABLE_NAME, searchProjection(IncludeSelfMode.IncludeWithRemap(selfTitle)), selection, args.toTypedArray(), null, null, orderBy)
  }

  fun queryAllContacts(inputQuery: String, includeSelfMode: IncludeSelfMode): Cursor? {
    val query = SqlUtil.buildCaseInsensitiveGlobPattern(inputQuery)
    val selection =
      """
        $BLOCKED = ? AND
        (
          $SORT_NAME GLOB ? OR 
          $USERNAME GLOB ? OR 
          ${ContactSearchSelection.E164_SEARCH} OR 
          $EMAIL GLOB ?
        )
      """
    val args = SqlUtil.buildArgs(0, query, query, query, query)
    return readableDatabase.query(TABLE_NAME, searchProjection(includeSelfMode), selection, args, null, null, null)
  }

  /**
   * Gets the query used for performing the all contacts search so that it can be injected as a subquery.
   */
  fun getAllContactsSubquery(inputQuery: String, includeSelfMode: IncludeSelfMode): SqlUtil.Query {
    val query = SqlUtil.buildCaseInsensitiveGlobPattern(inputQuery)

    //language=sql
    val subquery = """SELECT $ID FROM (
      SELECT ${searchProjection(includeSelfMode).joinToString(",")} FROM $TABLE_NAME
      WHERE $BLOCKED = ? AND $HIDDEN = ? AND
      (
          $SORT_NAME GLOB ? OR 
          $USERNAME GLOB ? OR 
          ${ContactSearchSelection.E164_SEARCH} OR 
          $EMAIL GLOB ?
      ))
    """

    return SqlUtil.Query(subquery, SqlUtil.buildArgs(0, 0, query, query, query, query))
  }

  /**
   * Queries all contacts without an active thread.
   */
  fun getAllContactsWithoutThreads(inputQuery: String, limit: Int): Cursor {
    val query = SqlUtil.buildCaseInsensitiveGlobPattern(inputQuery)

    //language=sql
    val subquery = """
      SELECT ${searchProjection(IncludeSelfMode.Exclude).joinToString(", ")} FROM $TABLE_NAME
      WHERE $BLOCKED = ? AND $HIDDEN = ? AND ${ContactSearchSelection.SIGNAL_CONTACT} AND NOT EXISTS (SELECT 1 FROM ${ThreadTable.TABLE_NAME} WHERE ${ThreadTable.TABLE_NAME}.${ThreadTable.ACTIVE} = 1 AND ${ThreadTable.TABLE_NAME}.${ThreadTable.RECIPIENT_ID} = $TABLE_NAME.$ID LIMIT 1)
      AND (
          $SORT_NAME GLOB ? OR
          $USERNAME GLOB ? OR
          ${ContactSearchSelection.E164_SEARCH} OR
          $EMAIL GLOB ?
      )
      LIMIT ?
    """

    return readableDatabase.query(subquery, SqlUtil.buildArgs(0, 0, RegisteredState.REGISTERED.id, 1, query, query, query, query, limit))
  }

  @JvmOverloads
  fun queryRecipientsForMentions(inputQuery: String, recipientIds: List<RecipientId>? = null): List<Recipient> {
    val query = SqlUtil.buildCaseInsensitiveGlobPattern(inputQuery)
    var ids: String? = null

    if (Util.hasItems(recipientIds)) {
      ids = TextUtils.join(",", recipientIds?.map { it.serialize() }?.toList() ?: emptyList<String>())
    }

    val selection = "$BLOCKED = 0 AND ${if (ids != null) "$ID IN ($ids) AND " else ""}$SORT_NAME GLOB ?"
    val recipients: MutableList<Recipient> = ArrayList()

    RecipientReader(readableDatabase.query(TABLE_NAME, MENTION_SEARCH_PROJECTION, selection, SqlUtil.buildArgs(query), null, null, SORT_NAME)).use { reader ->
      var recipient: Recipient? = reader.getNext()
      while (recipient != null) {
        if (!recipient.isSelf) {
          recipients.add(recipient)
        }
        recipient = reader.getNext()
      }
    }

    return recipients
  }

  fun getRecipientsForMultiDeviceSync(): List<Recipient> {
    val subquery = "SELECT ${ThreadTable.TABLE_NAME}.${ThreadTable.RECIPIENT_ID} FROM ${ThreadTable.TABLE_NAME}"
    val selection = "$REGISTERED = ? AND $GROUP_ID IS NULL AND $ID != ? AND ($ACI_COLUMN NOT NULL OR $E164 NOT NULL) AND ($SYSTEM_CONTACT_URI NOT NULL OR $ID IN ($subquery))"
    val args = arrayOf(RegisteredState.REGISTERED.id.toString(), Recipient.self().id.serialize())
    val recipients: MutableList<Recipient> = ArrayList()

    readableDatabase.query(TABLE_NAME, ID_PROJECTION, selection, args, null, null, null).use { cursor ->
      while (cursor != null && cursor.moveToNext()) {
        recipients.add(Recipient.resolved(RecipientId.from(cursor.getLong(cursor.getColumnIndexOrThrow(ID)))))
      }
    }
    return recipients
  }

  /**
   * @param lastInteractionThreshold Only include contacts that have been interacted with since this time.
   * @param lastProfileFetchThreshold Only include contacts that haven't their profile fetched after this time.
   * @param limit Only return at most this many contact.
   */
  fun getRecipientsForRoutineProfileFetch(lastInteractionThreshold: Long, lastProfileFetchThreshold: Long, limit: Int): List<RecipientId> {
    val threadDatabase = threads
    val recipientsWithinInteractionThreshold: MutableSet<RecipientId> = LinkedHashSet()

    threadDatabase.readerFor(threadDatabase.getRecentPushConversationList(-1)).use { reader ->
      var record: ThreadWithRecipient? = reader.getNext()

      while (record != null && record.date > lastInteractionThreshold) {
        val recipient = Recipient.resolved(record.recipient.id)
        if (recipient.isGroup) {
          recipientsWithinInteractionThreshold.addAll(recipient.participantIds)
        } else {
          recipientsWithinInteractionThreshold.add(recipient.id)
        }
        record = reader.getNext()
      }
    }

    if (Recipient.isSelfSet) {
      recipientsWithinInteractionThreshold.remove(Recipient.self().id)
    }

    if (recipientsWithinInteractionThreshold.isEmpty()) {
      return emptyList()
    }

    val select = SqlUtil.buildFastCollectionQuery(ID, recipientsWithinInteractionThreshold, "$LAST_PROFILE_FETCH < $lastProfileFetchThreshold AND")

    return readableDatabase
      .select(ID)
      .from(TABLE_NAME)
      .where(select.where, select.whereArgs)
      .limit(limit)
      .run()
      .readToList { RecipientId.from(it.requireLong(ID)) }
  }

  /**
   * The etags of the profiles we last fetched for the given recipients. Recipients without a stored etag are omitted.
   */
  fun getProfileEtags(ids: Collection<RecipientId>): Map<RecipientId, ByteArray> {
    return SqlUtil.buildCollectionQuery(ID, ids, "$PROFILE_ETAG NOT NULL AND")
      .map { query ->
        readableDatabase
          .select(ID, PROFILE_ETAG)
          .from(TABLE_NAME)
          .where(query.where, query.whereArgs)
          .run()
          .readToMap { RecipientId.from(it.requireLong(ID)) to it.requireNonNullBlob(PROFILE_ETAG) }
      }
      .flatMap { it.entries }
      .associate { it.key to it.value }
  }

  /**
   * Stores the etag of the profile we just fetched, as long as the profile key it was fetched with is still current.
   */
  fun setProfileEtag(id: RecipientId, profileKey: ProfileKey, etag: ByteArray?) {
    writableDatabase
      .update(TABLE_NAME)
      .values(PROFILE_ETAG to etag)
      .where("$ID = ? AND $PROFILE_KEY = ?", id.serialize(), Base64.encodeWithPadding(profileKey.serialize()))
      .run()
  }

  fun markProfilesFetched(ids: Collection<RecipientId>, time: Long) {
    writableDatabase.withinTransaction { db ->
      val values = contentValuesOf(LAST_PROFILE_FETCH to time)

      SqlUtil.buildCollectionQuery(ID, ids).forEach { query ->
        db.update(TABLE_NAME, values, query.where, query.whereArgs)
      }
    }
  }

  fun applyBlockedUpdate(blockedE164s: List<BlockedE164>, blockedAcis: List<BlockedAci>, blockedGroups: List<BlockedGroup>) {
    val oldBlockedGV1: Set<GroupId> = readableDatabase
      .select(GROUP_ID)
      .from(TABLE_NAME)
      .where("$BLOCKED = 1 AND $TYPE = ?", SqlUtil.buildArgs(RecipientType.GV1.id))
      .run()
      .readToList {
        try {
          GroupId.parseNullableOrThrow(it.requireString(GROUP_ID))
        } catch (e: BadGroupIdException) {
          Log.w(TAG, "[applyBlockedUpdate] Bad existing GV1 ID!")
          null
        }
      }
      .filterNotNull()
      .toSet()

    writableDatabase.withinTransaction { db ->
      if (SignalStore.releaseChannel.releaseChannelRecipientId != null) {
        db.update(TABLE_NAME)
          .values(BLOCKED to 0, BLOCKED_AT to 0)
          .where("$TYPE != ? AND $ID != ?", RecipientType.GV2.id, SignalStore.releaseChannel.releaseChannelRecipientId!!.toLong())
          .run()
      } else {
        db.update(TABLE_NAME)
          .values(BLOCKED to 0, BLOCKED_AT to 0)
          .where("$TYPE != ?", RecipientType.GV2.id)
          .run()
      }

      for (blockedE164 in blockedE164s) {
        db.update(TABLE_NAME)
          .values(BLOCKED to 1, BLOCKED_AT to blockedE164.blockedAt, PROFILE_SHARING to 0)
          .where("$E164 = ?", blockedE164.e164)
          .run()
      }

      for (blockedAci in blockedAcis) {
        db.update(TABLE_NAME)
          .values(BLOCKED to 1, BLOCKED_AT to blockedAci.blockedAt, PROFILE_SHARING to 0)
          .where("$ACI_COLUMN = ?", blockedAci.aci.toString())
          .run()
      }

      val groupV1Ids: List<V1> = blockedGroups.filter { it.groupId != null }.mapNotNull { blockedGroup ->
        try {
          val groupV1Id = GroupId.v1(blockedGroup.groupId!!)
          db.update(TABLE_NAME)
            .values(BLOCKED to 1, BLOCKED_AT to blockedGroup.blockedAt, PROFILE_SHARING to 0)
            .where("$GROUP_ID = ?", groupV1Id)
            .run()
          groupV1Id
        } catch (e: BadGroupIdException) {
          Log.w(TAG, "[applyBlockedUpdate] Bad GV1 ID!")
          null
        }
      }

      for (groupId in oldBlockedGV1 - groupV1Ids.toSet()) {
        groups.clearGroupIfLeftAndDeleted(groupId)
      }
    }

    AppDependencies.databaseObserver.notifyBlockedUsersObservers()
    AppDependencies.recipientCache.clear()
  }

  fun updateStorageId(recipientId: RecipientId, id: ByteArray?) {
    updateStorageIds(Collections.singletonMap(recipientId, id))
  }

  private fun updateStorageIds(ids: Map<RecipientId, ByteArray?>) {
    val db = writableDatabase
    db.beginTransaction()
    try {
      for ((key, value) in ids) {
        val values = ContentValues().apply {
          put(STORAGE_SERVICE_ID, Base64.encodeWithPadding(value!!))
        }
        db.update(TABLE_NAME, values, ID_WHERE, arrayOf(key.serialize()))
      }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }

    for (id in ids.keys) {
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun markPreMessageRequestRecipientsAsProfileSharingEnabled(messageRequestEnableTime: Long) {
    val whereArgs = SqlUtil.buildArgs(messageRequestEnableTime)
    val select =
      """
        SELECT r.$ID FROM $TABLE_NAME AS r 
        INNER JOIN ${ThreadTable.TABLE_NAME} AS t ON t.${ThreadTable.RECIPIENT_ID} = r.$ID
        WHERE
          r.$PROFILE_SHARING = 0 AND (
            EXISTS(SELECT 1 FROM ${MessageTable.TABLE_NAME} WHERE ${MessageTable.THREAD_ID} = t.${ThreadTable.ID} AND ${MessageTable.DATE_RECEIVED} < ?)
          )
      """

    val idsToUpdate: MutableList<Long> = ArrayList()
    readableDatabase.rawQuery(select, whereArgs).use { cursor ->
      while (cursor.moveToNext()) {
        idsToUpdate.add(cursor.requireLong(ID))
      }
    }

    if (Util.hasItems(idsToUpdate)) {
      val query = SqlUtil.buildSingleCollectionQuery(ID, idsToUpdate)

      val values = contentValuesOf(
        PROFILE_SHARING to 1,
        HIDDEN to 0,
        HIDDEN_AT to 0
      )

      writableDatabase.update(TABLE_NAME, values, query.where, query.whereArgs)

      for (id in idsToUpdate) {
        AppDependencies.databaseObserver.notifyRecipientChanged(RecipientId.from(id))
      }
    }
  }

  /**
   * Indicates that the recipient knows our PNI, and therefore needs to be sent PNI signature messages until we know that they have our PNI-ACI association.
   */
  fun markNeedsPniSignature(recipientId: RecipientId) {
    if (update(recipientId, contentValuesOf(NEEDS_PNI_SIGNATURE to 1))) {
      Log.i(TAG, "Marked $recipientId as needing a PNI signature message.")
      Recipient.live(recipientId).refresh()
    }
  }

  /**
   * Indicates that we successfully told all of this recipient's devices our PNI-ACI association, and therefore no longer needs us to send it to them.
   */
  fun clearNeedsPniSignature(recipientId: RecipientId) {
    if (update(recipientId, contentValuesOf(NEEDS_PNI_SIGNATURE to 0))) {
      Recipient.live(recipientId).refresh()
    }
  }

  fun setHasGroupsInCommon(recipientIds: Collection<RecipientId>) {
    if (recipientIds.isEmpty()) {
      return
    }

    var query = SqlUtil.buildSingleCollectionQuery(ID, recipientIds)
    val db = writableDatabase

    db.query(TABLE_NAME, arrayOf(ID), "${query.where} AND $GROUPS_IN_COMMON = 0", query.whereArgs, null, null, null).use { cursor ->
      val idsToUpdate: MutableList<Long> = ArrayList(cursor.count)

      while (cursor.moveToNext()) {
        idsToUpdate.add(cursor.requireLong(ID))
      }

      if (Util.hasItems(idsToUpdate)) {
        query = SqlUtil.buildSingleCollectionQuery(ID, idsToUpdate)
        val values = ContentValues().apply {
          put(GROUPS_IN_COMMON, 1)
        }

        val count = db.update(TABLE_NAME, values, query.where, query.whereArgs)
        if (count > 0) {
          for (id in idsToUpdate) {
            AppDependencies.databaseObserver.notifyRecipientChanged(RecipientId.from(id))
          }
        }
      }
    }
  }

  fun clearHasGroupsInCommon(recipientId: RecipientId) {
    if (update(recipientId, contentValuesOf(GROUPS_IN_COMMON to 0))) {
      Log.i(TAG, "Reset $recipientId to have no groups in common.")
      Recipient.live(recipientId).refresh()
    }
  }

  fun manuallyUpdateShowAvatar(recipientId: RecipientId, showAvatar: Boolean) {
    updateExtras(recipientId) { b: RecipientExtras.Builder -> b.manuallyShownAvatar(showAvatar) }
  }

  fun getCapabilities(id: RecipientId): RecipientRecord.Capabilities? {
    readableDatabase
      .select(CAPABILITIES)
      .from(TABLE_NAME)
      .where("$ID = ?", id)
      .run()
      .use { cursor ->
        return if (cursor.moveToFirst()) {
          RecipientTableCursorUtil.readCapabilities(cursor)
        } else {
          null
        }
      }
  }

  fun updatePhoneNumberDiscoverability(presentInCds: Set<RecipientId>, missingFromCds: Set<RecipientId>) {
    SqlUtil.buildCollectionQuery(ID, presentInCds).forEach { query ->
      writableDatabase
        .update(TABLE_NAME)
        .values(PHONE_NUMBER_DISCOVERABLE to PhoneNumberDiscoverableState.DISCOVERABLE.id)
        .where(query.where, query.whereArgs)
        .run()
    }

    SqlUtil.buildCollectionQuery(ID, missingFromCds).forEach { query ->
      writableDatabase
        .update(TABLE_NAME)
        .values(PHONE_NUMBER_DISCOVERABLE to PhoneNumberDiscoverableState.NOT_DISCOVERABLE.id)
        .where(query.where, query.whereArgs)
        .run()
    }
  }

  private fun updateExtras(recipientId: RecipientId, updater: java.util.function.Function<RecipientExtras.Builder, RecipientExtras.Builder>) {
    val db = writableDatabase
    db.beginTransaction()
    try {
      db.query(TABLE_NAME, arrayOf(ID, EXTRAS), ID_WHERE, SqlUtil.buildArgs(recipientId), null, null, null).use { cursor ->
        if (cursor.moveToNext()) {
          val state = getRecipientExtras(cursor)
          val builder = state?.newBuilder() ?: RecipientExtras.Builder()
          val updatedState = updater.apply(builder).build().encode()
          val values = ContentValues(1).apply {
            put(EXTRAS, updatedState)
          }
          db.update(TABLE_NAME, values, ID_WHERE, SqlUtil.buildArgs(cursor.requireLong(ID)))
        }
      }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
    AppDependencies.databaseObserver.notifyRecipientChanged(recipientId)
  }

  /**
   * Does not trigger any recipient refreshes -- it is assumed the caller handles this.
   * Will *not* give storageIds to those that shouldn't get them (e.g. MMS groups, unregistered
   * users) but will rotate ids if one already exists regardless of state.
   */
  fun rotateStorageId(recipientId: RecipientId, logFailure: Boolean = false) {
    val selfId = Recipient.self().id

    if (recipientId != selfId && recipientId == SignalStore.releaseChannel.releaseChannelRecipientId) {
      // Release channel info is stored on the account record (self)
      rotateStorageId(selfId)
    }

    val values = ContentValues(1).apply {
      put(STORAGE_SERVICE_ID, Base64.encodeWithPadding(StorageSyncHelper.generateKey()))
    }

    val query = "$ID = ? AND ($TYPE IN (?, ?, ?, ?) OR $REGISTERED = ? OR $ID = ? OR $STORAGE_SERVICE_ID IS NOT NULL)"
    val args = SqlUtil.buildArgs(recipientId, RecipientType.GV1.id, RecipientType.GV2.id, RecipientType.DISTRIBUTION_LIST.id, RecipientType.CALL_LINK.id, RegisteredState.REGISTERED.id, selfId.toLong())

    writableDatabase.update(TABLE_NAME, values, query, args).also { updateCount ->
      Log.d(TAG, "[rotateStorageId] updateCount: $updateCount")
      if (logFailure && updateCount == 0) {
        val typeRegistered = readableDatabase
          .select(TYPE, REGISTERED)
          .from(TABLE_NAME)
          .where(ID_WHERE, recipientId)
          .run()
          .readToSingleObject { it.requireInt(TYPE) to it.requireInt(REGISTERED) }

        Log.w(TAG, "[rotateStorageId] No records updated for $recipientId, exists=${typeRegistered != null} type=${typeRegistered?.first} registered=${typeRegistered?.second}")
      }
    }
  }

  /**
   * A group row left with the default type is never matched by [rotateStorageId].
   */
  private fun repairGroupV2RecipientType(recipientId: RecipientId, groupId: GroupId.V2) {
    val updateCount = writableDatabase
      .update(TABLE_NAME)
      .values(
        TYPE to RecipientType.GV2.id,
        STORAGE_SERVICE_ID to Base64.encodeWithPadding(StorageSyncHelper.generateKey())
      )
      .where("$ID = ? AND $GROUP_ID = ?", recipientId, groupId.toString())
      .run()

    if (updateCount > 0) {
      Recipient.live(recipientId).refresh()
    }
  }

  /**
   * Does not trigger any recipient refreshes -- it is assumed the caller handles this.
   */
  fun setStorageIdIfNotSet(recipientId: RecipientId) {
    val values = ContentValues(1).apply {
      put(STORAGE_SERVICE_ID, Base64.encodeWithPadding(StorageSyncHelper.generateKey()))
    }

    val query = "$ID = ? AND $STORAGE_SERVICE_ID IS NULL"
    val args = SqlUtil.buildArgs(recipientId)
    writableDatabase.update(TABLE_NAME, values, query, args)
  }

  /**
   * Updates a group recipient with a new V2 group ID. Should only be done as a part of GV1->GV2
   * migration.
   */
  fun updateGroupId(v1Id: V1, v2Id: V2) {
    val values = ContentValues().apply {
      put(GROUP_ID, v2Id.toString())
      put(TYPE, RecipientType.GV2.id)
    }

    val query = SqlUtil.buildTrueUpdateQuery("$GROUP_ID = ?", SqlUtil.buildArgs(v1Id), values)
    if (update(query, values)) {
      val id = getByGroupId(v2Id).get()
      rotateStorageId(id)
      AppDependencies.databaseObserver.notifyRecipientChanged(id)
    }
  }

  fun getExpiresInSeconds(id: RecipientId): Long {
    return readableDatabase
      .select(MESSAGE_EXPIRATION_TIME)
      .from(TABLE_NAME)
      .where(ID_WHERE, id)
      .run()
      .readToSingleLong(0L)
  }

  fun getKeyTransparencyData(aci: ACI): ByteArray? {
    return readableDatabase
      .select(KEY_TRANSPARENCY_DATA)
      .from(TABLE_NAME)
      .where("$ACI_COLUMN = ?", aci.toString())
      .run()
      .readToSingleObject { cursor ->
        cursor.requireBlob(KEY_TRANSPARENCY_DATA)
      }
  }

  fun setKeyTransparencyData(aci: ACI, data: ByteArray?) {
    writableDatabase
      .update(TABLE_NAME)
      .values(KEY_TRANSPARENCY_DATA to data)
      .where("$ACI_COLUMN = ?", aci.toString())
      .run()
  }

  fun clearAllKeyTransparencyData() {
    Log.i(TAG, "Clearing all key transparency data.")
    writableDatabase
      .update(TABLE_NAME)
      .values(KEY_TRANSPARENCY_DATA to null)
      .where("$KEY_TRANSPARENCY_DATA IS NOT NULL")
      .run()
  }

  fun clearSelfKeyTransparencyData() {
    val aci = SignalStore.account.aci
    if (aci == null) {
      Log.i(TAG, "Missing ACI, skipping clearing key transparency data.")
      return
    }
    val updated = writableDatabase
      .update(TABLE_NAME)
      .values(KEY_TRANSPARENCY_DATA to null)
      .where("$ACI_COLUMN = ? AND $KEY_TRANSPARENCY_DATA IS NOT NULL", aci.toString())
      .run() > 0
    Log.i(TAG, "Clearing self key transparency data $updated")
  }

  /**
   * Will update the database with the content values you specified. It will make an intelligent
   * query such that this will only return true if a row was *actually* updated.
   */
  private fun update(id: RecipientId, contentValues: ContentValues): Boolean {
    val updateQuery = SqlUtil.buildTrueUpdateQuery(ID_WHERE, SqlUtil.buildArgs(id), contentValues)
    return update(updateQuery, contentValues)
  }

  /**
   * Will update the database with the {@param contentValues} you specified.
   *
   *
   * This will only return true if a row was *actually* updated with respect to the where clause of the {@param updateQuery}.
   */
  private fun update(updateQuery: SqlUtil.Query, contentValues: ContentValues): Boolean {
    return writableDatabase.update(TABLE_NAME, contentValues, updateQuery.where, updateQuery.whereArgs) > 0
  }

  private fun getByColumn(column: String, value: String): Optional<RecipientId> {
    val query = "$column = ?"
    val args = arrayOf(value)

    readableDatabase.query(TABLE_NAME, ID_PROJECTION, query, args, null, null, null).use { cursor ->
      return if (cursor != null && cursor.moveToFirst()) {
        Optional.of(RecipientId.from(cursor.getLong(cursor.getColumnIndexOrThrow(ID))))
      } else {
        Optional.empty()
      }
    }
  }

  private fun getOrInsertByColumn(column: String, value: String, contentValues: ContentValues = contentValuesOf(column to value)): GetOrInsertResult {
    if (TextUtils.isEmpty(value)) {
      throw AssertionError("$column cannot be empty.")
    }

    var existing = getByColumn(column, value)

    if (existing.isPresent) {
      return GetOrInsertResult(existing.get(), false)
    } else {
      val id = writableDatabase.insert(TABLE_NAME, null, contentValues)
      if (id < 0) {
        existing = getByColumn(column, value)
        if (existing.isPresent) {
          return GetOrInsertResult(existing.get(), false)
        } else {
          throw AssertionError("Failed to insert recipient!")
        }
      } else {
        return GetOrInsertResult(RecipientId.from(id), true)
      }
    }
  }

  /**
   * Exposes the merge functionality for the sake of an app migration.
   */
  fun mergeForMigration(primaryId: RecipientId, secondaryId: RecipientId) {
    merge(primaryId, secondaryId, pniVerified = true)
  }

  /**
   * Merges one ACI recipient with an E164 recipient. It is assumed that the E164 recipient does
   * *not* have an ACI.
   */
  private fun merge(primaryId: RecipientId, secondaryId: RecipientId, newPni: PNI? = null, pniVerified: Boolean): MergeResult {
    ensureInTransaction()
    val db = writableDatabase
    val primaryRecord = getRecord(primaryId)
    val secondaryRecord = getRecord(secondaryId)

    // Clean up any E164-based identities (legacy stuff)
    if (secondaryRecord.e164 != null) {
      AppDependencies.protocolStore.aci().identities().delete(secondaryRecord.e164)
    }

    // Threads
    val threadMerge: ThreadTable.MergeResult = threads.merge(primaryId, secondaryId)
    threads.setLastScrolled(threadMerge.threadId, 0)
    threads.update(threadMerge.threadId, false, false)

    // Recipient remaps
    for (table in recipientIdDatabaseTables) {
      table.remapRecipient(secondaryId, primaryId)
    }

    // Thread Merge Event (remaps happen inside ThreadTable#merge)
    if (threadMerge.neededMerge) {
      val mergeEvent: ThreadMergeEvent.Builder = ThreadMergeEvent.Builder()

      if (secondaryRecord.e164 != null) {
        mergeEvent.previousE164 = secondaryRecord.e164
      }

      SignalDatabase.messages.insertThreadMergeEvent(primaryRecord.id, threadMerge.threadId, mergeEvent.build())
    }

    // Recipient
    Log.w(TAG, "Deleting recipient $secondaryId", true)
    db.delete(TABLE_NAME, ID_WHERE, SqlUtil.buildArgs(secondaryId))
    RemappedRecords.getInstance().addRecipient(secondaryId, primaryId)

    val uuidValues = contentValuesOf(
      E164 to (secondaryRecord.e164 ?: primaryRecord.e164),
      ACI_COLUMN to (primaryRecord.aci ?: secondaryRecord.aci)?.toString(),
      PNI_COLUMN to (newPni ?: secondaryRecord.pni ?: primaryRecord.pni)?.toString(),
      BLOCKED to (secondaryRecord.isBlocked || primaryRecord.isBlocked),
      BLOCKED_AT to max(primaryRecord.blockedAt, secondaryRecord.blockedAt),
      MESSAGE_RINGTONE to Optional.ofNullable(primaryRecord.messageRingtone).or(Optional.ofNullable(secondaryRecord.messageRingtone)).map { obj: Uri? -> obj.toString() }.orElse(null),
      MESSAGE_VIBRATE to if (primaryRecord.messageVibrateState != VibrateState.DEFAULT) primaryRecord.messageVibrateState.id else secondaryRecord.messageVibrateState.id,
      CALL_RINGTONE to Optional.ofNullable(primaryRecord.callRingtone).or(Optional.ofNullable(secondaryRecord.callRingtone)).map { obj: Uri? -> obj.toString() }.orElse(null),
      CALL_VIBRATE to if (primaryRecord.callVibrateState != VibrateState.DEFAULT) primaryRecord.callVibrateState.id else secondaryRecord.callVibrateState.id,
      NOTIFICATION_CHANNEL to (primaryRecord.notificationChannel ?: secondaryRecord.notificationChannel),
      MUTE_UNTIL to if (primaryRecord.muteUntil > 0) primaryRecord.muteUntil else secondaryRecord.muteUntil,
      CHAT_COLORS to Optional.ofNullable(primaryRecord.chatColors).or(Optional.ofNullable(secondaryRecord.chatColors)).map { colors: ChatColors? -> colors!!.serialize().encode() }.orElse(null),
      AVATAR_COLOR to primaryRecord.avatarColor.serialize(),
      CUSTOM_CHAT_COLORS_ID to Optional.ofNullable(primaryRecord.chatColors).or(Optional.ofNullable(secondaryRecord.chatColors)).map { colors: ChatColors? -> colors!!.id.longValue }.orElse(null),
      MESSAGE_EXPIRATION_TIME to if (primaryRecord.expireMessages > 0) primaryRecord.expireMessages else secondaryRecord.expireMessages,
      MESSAGE_EXPIRATION_TIME_VERSION to max(primaryRecord.expireTimerVersion, secondaryRecord.expireTimerVersion),
      REGISTERED to RegisteredState.REGISTERED.id,
      SYSTEM_GIVEN_NAME to secondaryRecord.systemProfileName.givenName,
      SYSTEM_FAMILY_NAME to secondaryRecord.systemProfileName.familyName,
      SYSTEM_JOINED_NAME to secondaryRecord.systemProfileName.toString(),
      SYSTEM_PHOTO_URI to secondaryRecord.systemContactPhotoUri,
      SYSTEM_PHONE_LABEL to secondaryRecord.systemPhoneLabel,
      SYSTEM_CONTACT_URI to secondaryRecord.systemContactUri,
      PROFILE_SHARING to (primaryRecord.profileSharing || secondaryRecord.profileSharing),
      CAPABILITIES to max(primaryRecord.capabilities.rawBits, secondaryRecord.capabilities.rawBits),
      MENTION_SETTING to if (primaryRecord.mentionSetting != NotificationSetting.ALWAYS_NOTIFY) primaryRecord.mentionSetting.id else secondaryRecord.mentionSetting.id,
      PNI_SIGNATURE_VERIFIED to pniVerified.toInt()
    )

    if (primaryRecord.profileSharing || secondaryRecord.profileSharing) {
      uuidValues.put(HIDDEN, 0)
      uuidValues.put(HIDDEN_AT, 0)
    }

    if (primaryRecord.profileKey != null) {
      updateProfileValuesForMerge(uuidValues, primaryRecord)
    } else if (secondaryRecord.profileKey != null) {
      updateProfileValuesForMerge(uuidValues, secondaryRecord)
    }

    db.update(TABLE_NAME, uuidValues, ID_WHERE, SqlUtil.buildArgs(primaryId))

    return MergeResult(
      finalId = primaryId,
      neededThreadMerge = threadMerge.neededMerge
    )
  }

  private fun ensureInTransaction() {
    check(writableDatabase.inTransaction()) { "Must be in a transaction!" }
  }

  private fun buildContentValuesForNewUser(e164: String?, pni: PNI?, aci: ACI?, pniVerified: Boolean): ContentValues {
    check(e164 != null || pni != null || aci != null) { "Must provide some sort of identifier!" }

    val values = contentValuesOf(
      E164 to e164.nullIfBlank()?.let { SignalE164Util.formatAsE164(it) },
      ACI_COLUMN to aci?.toString(),
      PNI_COLUMN to pni?.toString(),
      PNI_SIGNATURE_VERIFIED to pniVerified.toInt(),
      STORAGE_SERVICE_ID to Base64.encodeWithPadding(StorageSyncHelper.generateKey()),
      AVATAR_COLOR to AvatarColorHash.forAddress((aci ?: pni), e164).serialize()
    )

    if (pni != null || aci != null) {
      values.put(REGISTERED, RegisteredState.REGISTERED.id)
      values.put(UNREGISTERED_TIMESTAMP, 0)
    }

    return values
  }

  private fun getValuesForStorageContact(contact: SignalContactRecord, isInsert: Boolean): ContentValues {
    return ContentValues().apply {
      val profileName = ProfileName.fromParts(contact.proto.givenName.nullIfBlank(), contact.proto.familyName.nullIfBlank())
      val systemName = ProfileName.fromParts(contact.proto.systemGivenName.nullIfBlank(), contact.proto.systemFamilyName.nullIfBlank())
      val username = contact.proto.username.nullIfBlank()
      val nickname = ProfileName.fromParts(contact.proto.nickname?.given, contact.proto.nickname?.family)
      val sharedName = ProfileName.fromParts(contact.proto.sharedName?.given, contact.proto.sharedName?.family)

      put(ACI_COLUMN, contact.proto.signalAci?.toString())
      put(PNI_COLUMN, contact.proto.signalPni?.toString())
      put(E164, contact.proto.e164.nullIfBlank()?.let { SignalE164Util.formatAsE164(it) })
      put(PROFILE_GIVEN_NAME, profileName.givenName)
      put(PROFILE_FAMILY_NAME, profileName.familyName)
      put(PROFILE_JOINED_NAME, profileName.toString())
      put(SYSTEM_GIVEN_NAME, systemName.givenName)
      put(SYSTEM_FAMILY_NAME, systemName.familyName)
      put(SYSTEM_JOINED_NAME, systemName.toString())
      put(SYSTEM_NICKNAME, contact.proto.systemNickname.nullIfBlank())
      put(PROFILE_KEY, contact.proto.profileKey.takeIf { it.isNotEmpty() }?.let { source -> Base64.encodeWithPadding(source.toByteArray()) })
      put(USERNAME, if (TextUtils.isEmpty(username)) null else username)
      put(PROFILE_SHARING, contact.proto.whitelisted.toInt())
      put(BLOCKED, contact.proto.blocked.toInt())
      put(BLOCKED_AT, if (contact.proto.blocked) contact.proto.blockedAtTimestamp else 0)
      put(MUTE_UNTIL, contact.proto.mutedUntilTimestamp)
      put(STORAGE_SERVICE_ID, Base64.encodeWithPadding(contact.id.raw))
      put(HIDDEN, contact.proto.hidden)
      put(HIDDEN_AT, if (contact.proto.hidden) contact.proto.hiddenAtTimestamp else 0)
      put(PNI_SIGNATURE_VERIFIED, (contact.proto.pniSignatureVerified && contact.proto.signalPni?.isValid == true).toInt())
      put(NICKNAME_GIVEN_NAME, nickname.givenName.nullIfBlank())
      put(NICKNAME_FAMILY_NAME, nickname.familyName.nullIfBlank())
      put(NICKNAME_JOINED_NAME, nickname.toString().nullIfBlank())
      put(NOTE, contact.proto.note.nullIfBlank())
      put(SHARED_GIVEN_NAME, sharedName.givenName.nullIfBlank())
      put(SHARED_FAMILY_NAME, sharedName.familyName.nullIfBlank())
      put(CALL_NOTIFICATION_SETTING, NotificationSetting.fromOptionalBool(contact.proto.notifyForCallsIfMuted).id)
      put(UNREAD_REMINDER, NotificationSetting.fromOptionalBool(contact.proto.showUnreadReminders).id)

      if (contact.proto.hasUnknownFields()) {
        put(STORAGE_SERVICE_PROTO, Base64.encodeWithPadding(contact.serializedUnknowns!!))
      } else {
        putNull(STORAGE_SERVICE_PROTO)
      }

      put(UNREGISTERED_TIMESTAMP, contact.proto.unregisteredAtTimestamp)
      if (contact.proto.unregisteredAtTimestamp > 0L) {
        put(REGISTERED, RegisteredState.NOT_REGISTERED.id)
      } else if (contact.proto.signalAci?.isValid == true || contact.proto.signalPni?.isValid == true) {
        put(REGISTERED, RegisteredState.REGISTERED.id)
      } else {
        Log.w(TAG, "Contact is marked as registered, but has no serviceId! Can't locally mark registered. (Phone: ${contact.proto.e164.nullIfBlank()}, Username: ${username?.isNotEmpty()})")
      }

      if (SignalStore.account.isLinkedDevice) {
        val avatarColor = StorageSyncModels.remoteToLocalAvatarColor(contact.proto.avatarColor) ?: AvatarColorHash.forAddress(contact.proto.signalAci ?: contact.proto.signalPni, contact.proto.e164)
        put(AVATAR_COLOR, avatarColor.serialize())
      } else if (isInsert) {
        put(AVATAR_COLOR, AvatarColorHash.forAddress(contact.proto.signalAci ?: contact.proto.signalPni, contact.proto.e164).serialize())
      }
    }
  }

  private fun getValuesForStorageGroupV2(groupV2: SignalGroupV2Record, isInsert: Boolean): ContentValues {
    return ContentValues().apply {
      val groupId = GroupId.v2(GroupMasterKey(groupV2.proto.masterKey.toByteArray()))

      put(GROUP_ID, groupId.toString())
      put(TYPE, RecipientType.GV2.id)
      put(PROFILE_SHARING, if (groupV2.proto.whitelisted) "1" else "0")
      put(BLOCKED, if (groupV2.proto.blocked) "1" else "0")
      put(BLOCKED_AT, if (groupV2.proto.blocked) groupV2.proto.blockedAtTimestamp else 0)
      put(MUTE_UNTIL, groupV2.proto.mutedUntilTimestamp)
      put(STORAGE_SERVICE_ID, Base64.encodeWithPadding(groupV2.id.raw))
      put(MENTION_SETTING, if (groupV2.proto.dontNotifyForMentionsIfMuted) NotificationSetting.DO_NOT_NOTIFY.id else NotificationSetting.fromOptionalBool(groupV2.proto.notifyForMentionsIfMuted).id)
      put(CALL_NOTIFICATION_SETTING, NotificationSetting.fromOptionalBool(groupV2.proto.notifyForCallsIfMuted).id)
      put(REPLY_NOTIFICATION_SETTING, NotificationSetting.fromOptionalBool(groupV2.proto.notifyForRepliesIfMuted).id)
      put(UNREAD_REMINDER, NotificationSetting.fromOptionalBool(groupV2.proto.showUnreadReminders).id)

      if (groupV2.proto.hasUnknownFields()) {
        put(STORAGE_SERVICE_PROTO, Base64.encodeWithPadding(groupV2.serializedUnknowns!!))
      } else {
        putNull(STORAGE_SERVICE_PROTO)
      }

      if (SignalStore.account.isLinkedDevice) {
        val avatarColor = StorageSyncModels.remoteToLocalAvatarColor(groupV2.proto.avatarColor) ?: AvatarColorHash.forGroupId(groupId)
        put(AVATAR_COLOR, avatarColor.serialize())
      } else if (isInsert) {
        put(AVATAR_COLOR, AvatarColorHash.forGroupId(groupId).serialize())
      }
    }
  }

  /**
   * Blanks out every column for a group's recipient row except [ID], [GROUP_ID], [TYPE], [BLOCKED], [BLOCKED_AT], and [STORAGE_SERVICE_ID].
   */
  fun clearGroupRecipient(recipientId: RecipientId, keepIdentifier: Boolean): Boolean {
    deleteNotificationChannel(recipientId)

    val cleared = if (keepIdentifier) {
      writableDatabase
        .update(TABLE_NAME)
        .values(buildCoreClearRecipientValues())
        .where("$ID = ?", recipientId)
        .run()
    } else {
      writableDatabase
        .delete(TABLE_NAME)
        .where("$ID = ?", recipientId)
        .run()
    }

    for (table in recipientIdDatabaseTables) {
      table.onDeletedRecipient(recipientId)
    }

    Log.i(TAG, "Cleared group recipient data for $recipientId, cleared: $cleared")

    return cleared > 0
  }

  /**
   * Blanks out every column of a contact's recipient row except [ID] and [TYPE], leaving a row that nothing can be matched to.
   */
  fun clearContactRecipient(recipientId: RecipientId) {
    deleteNotificationChannel(recipientId)

    val values = buildCoreClearRecipientValues().apply {
      put(BLOCKED, 0)
      put(BLOCKED_AT, 0)
      putNull(STORAGE_SERVICE_ID)
    }

    writableDatabase
      .update(TABLE_NAME)
      .values(values)
      .where("$ID = ? AND $TYPE = ?", recipientId, RecipientType.INDIVIDUAL.id)
      .run()

    Log.i(TAG, "Cleared contact recipient data for $recipientId")
  }

  /**
   * Whether [recipientId] is a contact that [clearContactRecipient] blanked and that hasn't been removed by [remapToDeletedContact] yet.
   */
  fun isClearedContact(recipientId: RecipientId): Boolean {
    return readableDatabase
      .exists(TABLE_NAME)
      .where("$ID = ? AND $TYPE = ? AND $ACI_COLUMN IS NULL AND $PNI_COLUMN IS NULL AND $E164 IS NULL AND $USERNAME IS NULL", recipientId, RecipientType.INDIVIDUAL.id)
      .run()
  }

  /**
   * The single recipient that every deleted contact is remapped to. Created on demand, since a backup restore recreates the table without it.
   */
  fun getOrCreateDeletedContactId(): RecipientId {
    return writableDatabase.withinTransaction { db ->
      val existing = db
        .select(ID)
        .from(TABLE_NAME)
        .where("$TYPE = ?", RecipientType.DELETED_CONTACT.id)
        .run()
        .readToSingleLongOrNull()

      RecipientId.from(existing ?: insertDeletedContactAtCreationTime(db))
    }
  }

  /**
   * Erases what each table holds for [recipientId] via [RecipientIdDatabaseReference.onDeletedRecipient], remaps every remaining reference onto the deleted
   * contact, and removes [recipientId]'s row, so that it resolves to "Deleted contact" from then on.
   */
  fun remapToDeletedContact(recipientId: RecipientId): RecipientId {
    return writableDatabase.withinTransaction { db ->
      val deletedContactId = getOrCreateDeletedContactId()

      deleteNotificationChannel(recipientId)

      for (table in recipientIdDatabaseTables) {
        table.onDeletedRecipient(recipientId)
      }

      for (table in recipientIdDatabaseTables) {
        table.remapRecipient(recipientId, deletedContactId)
      }

      db.delete(TABLE_NAME)
        .where("$ID = ? AND $TYPE = ?", recipientId, RecipientType.INDIVIDUAL.id)
        .run()

      RemappedRecords.getInstance().addRecipient(recipientId, deletedContactId)
      Log.i(TAG, "Remapped $recipientId to the deleted contact $deletedContactId")

      deletedContactId
    }
  }

  private fun deleteNotificationChannel(recipientId: RecipientId) {
    readableDatabase
      .select(NOTIFICATION_CHANNEL)
      .from(TABLE_NAME)
      .where("$ID = ? AND $NOTIFICATION_CHANNEL IS NOT NULL", recipientId)
      .run()
      .use { cursor ->
        if (cursor.moveToFirst()) {
          NotificationChannels.getInstance().deleteChannel(cursor.requireString(NOTIFICATION_CHANNEL))
        }
      }
  }

  /**
   * A set of values that will clear the bulk of the data saved for a contact. Based on whether you're clearing a group or individual,
   * you may have to clear additional values.
   *
   * Every column must appear here except the ones intentionally preserved. See [RecipientTableTest] which enforces this.
   */
  @VisibleForTesting
  fun buildCoreClearRecipientValues(): ContentValues {
    return contentValuesOf(
      E164 to null,
      ACI_COLUMN to null,
      PNI_COLUMN to null,
      USERNAME to null,
      EMAIL to null,
      DISTRIBUTION_LIST_ID to null,
      CALL_LINK_ROOM_ID to null,
      REGISTERED to RegisteredState.UNKNOWN.id,
      UNREGISTERED_TIMESTAMP to 0,
      HIDDEN to 0,
      HIDDEN_AT to 0,
      PROFILE_KEY to null,
      EXPIRING_PROFILE_KEY_CREDENTIAL to null,
      PROFILE_SHARING to 0,
      PROFILE_GIVEN_NAME to null,
      PROFILE_FAMILY_NAME to null,
      PROFILE_JOINED_NAME to null,
      PROFILE_AVATAR to null,
      LAST_PROFILE_FETCH to 0,
      PROFILE_ETAG to null,
      SYSTEM_GIVEN_NAME to null,
      SYSTEM_FAMILY_NAME to null,
      SYSTEM_JOINED_NAME to null,
      SYSTEM_NICKNAME to null,
      SYSTEM_PHOTO_URI to null,
      SYSTEM_PHONE_LABEL to null,
      SYSTEM_PHONE_TYPE to -1,
      SYSTEM_CONTACT_URI to null,
      SYSTEM_INFO_PENDING to 0,
      NOTIFICATION_CHANNEL to null,
      MESSAGE_RINGTONE to null,
      MESSAGE_VIBRATE to VibrateState.DEFAULT.id,
      CALL_RINGTONE to null,
      CALL_VIBRATE to VibrateState.DEFAULT.id,
      MUTE_UNTIL to 0,
      MESSAGE_EXPIRATION_TIME to 0,
      MESSAGE_EXPIRATION_TIME_VERSION to 1,
      SEALED_SENDER_MODE to 0,
      STORAGE_SERVICE_PROTO to null,
      MENTION_SETTING to NotificationSetting.SYSTEM_DEFAULT.id,
      CALL_NOTIFICATION_SETTING to NotificationSetting.SYSTEM_DEFAULT.id,
      REPLY_NOTIFICATION_SETTING to NotificationSetting.SYSTEM_DEFAULT.id,
      UNREAD_REMINDER to NotificationSetting.SYSTEM_DEFAULT.id,
      CAPABILITIES to 0,
      LAST_SESSION_RESET to null,
      WALLPAPER to null,
      WALLPAPER_URI to null,
      ABOUT to null,
      ABOUT_EMOJI to null,
      EXTRAS to null,
      GROUPS_IN_COMMON to 0,
      AVATAR_COLOR to null,
      CHAT_COLORS to null,
      CUSTOM_CHAT_COLORS_ID to 0,
      BADGES to null,
      NEEDS_PNI_SIGNATURE to 0,
      REPORTING_TOKEN to null,
      PHONE_NUMBER_SHARING to PhoneNumberSharingState.UNKNOWN.id,
      PHONE_NUMBER_DISCOVERABLE to PhoneNumberDiscoverableState.UNKNOWN.id,
      PNI_SIGNATURE_VERIFIED to 0,
      NICKNAME_GIVEN_NAME to null,
      NICKNAME_FAMILY_NAME to null,
      NICKNAME_JOINED_NAME to null,
      SHARED_GIVEN_NAME to null,
      SHARED_FAMILY_NAME to null,
      NOTE to null,
      KEY_TRANSPARENCY_DATA to null
    )
  }

  /**
   * Should be called immediately after we create a recipient for self.
   * This clears up any placeholders we put in the database for the local user, which is typically only done in database migrations.
   */
  fun updatePendingSelfData(selfId: RecipientId) {
    SignalDatabase.messages.updatePendingSelfData(RecipientId.from(PLACEHOLDER_SELF_ID), selfId)

    val deletes = writableDatabase
      .delete(TABLE_NAME)
      .where("$ID = ?", PLACEHOLDER_SELF_ID)
      .run()

    if (deletes > 0) {
      Log.w(TAG, "Deleted a PLACEHOLDER_SELF from the table.")
    } else {
      Log.i(TAG, "No PLACEHOLDER_SELF in the table.")
    }
  }

  /**
   * Should only be used for debugging! A very destructive action that clears all known serviceIds from people with phone numbers (so that we could eventually
   * get them back through CDS).
   */
  fun debugClearServiceIds(recipientId: RecipientId? = null) {
    check(RemoteConfig.internalUser)

    writableDatabase
      .update(TABLE_NAME)
      .values(
        ACI_COLUMN to null,
        PNI_COLUMN to null
      )
      .run {
        if (recipientId == null) {
          where("$ID != ? AND $E164 NOT NULL", Recipient.self().id)
        } else {
          where("$ID = ? AND $E164 NOT NULL", recipientId)
        }
      }
      .run()

    AppDependencies.recipientCache.clear()
    RecipientIds.clearCache()
  }

  /**
   * Should only be used for debugging! A very destructive action that clears all known profile keys and credentials.
   */
  fun debugClearProfileData(recipientId: RecipientId? = null) {
    check(RemoteConfig.internalUser)

    writableDatabase
      .update(TABLE_NAME)
      .values(
        PROFILE_KEY to null,
        EXPIRING_PROFILE_KEY_CREDENTIAL to null,
        PROFILE_GIVEN_NAME to null,
        PROFILE_FAMILY_NAME to null,
        PROFILE_JOINED_NAME to null,
        LAST_PROFILE_FETCH to 0,
        PROFILE_ETAG to null,
        PROFILE_AVATAR to null,
        PROFILE_SHARING to 0
      )
      .run {
        if (recipientId == null) {
          where("$ID != ?", Recipient.self().id)
        } else {
          where("$ID = ?", recipientId)
        }
      }
      .run()

    AppDependencies.recipientCache.clear()
    RecipientIds.clearCache()
  }

  /**
   * Should only be used for debugging! Clears the E164 and PNI from a recipient.
   */
  fun debugClearE164AndPni(recipientId: RecipientId) {
    check(RemoteConfig.internalUser)

    writableDatabase
      .update(TABLE_NAME)
      .values(
        E164 to null,
        PNI_COLUMN to null
      )
      .where(ID_WHERE, recipientId)
      .run()

    AppDependencies.recipientCache.clear()
    RecipientIds.clearCache()
  }

  /**
   * Should only be used for debugging! Clears the ACI from a contact.
   * Only works if the recipient has a PNI.
   */
  fun debugRemoveAci(recipientId: RecipientId) {
    check(RemoteConfig.internalUser)

    writableDatabase.execSQL(
      """
        UPDATE $TABLE_NAME
        SET $ACI_COLUMN = $PNI_COLUMN
        WHERE $ID = ? AND $PNI_COLUMN NOT NULL
      """,
      SqlUtil.buildArgs(recipientId)
    )

    AppDependencies.recipientCache.clear()
    RecipientIds.clearCache()
  }

  private fun updateProfileValuesForMerge(values: ContentValues, record: RecipientRecord) {
    values.apply {
      put(PROFILE_KEY, if (record.profileKey != null) Base64.encodeWithPadding(record.profileKey) else null)
      putNull(EXPIRING_PROFILE_KEY_CREDENTIAL)
      putNull(PROFILE_ETAG)
      put(PROFILE_AVATAR, record.signalProfileAvatar)
      put(PROFILE_GIVEN_NAME, record.signalProfileName.givenName)
      put(PROFILE_FAMILY_NAME, record.signalProfileName.familyName)
      put(PROFILE_JOINED_NAME, record.signalProfileName.toString())
    }
  }

  /**
   * By default, SQLite will prefer numbers over letters when sorting. e.g. (b, a, 1) is sorted as (1, a, b).
   * This order by will using a GLOB pattern to instead sort it as (a, b, 1). We also put null names (eg deleted accounts) at the end
   *
   * @param column The name of the column to sort by
   */
  private fun orderByPreferringAlphaOverNumeric(column: String): String {
    return "CASE WHEN $column IS NULL THEN 2 WHEN $column GLOB '[0-9]*' THEN 1 ELSE 0 END, $column"
  }

  private fun <T> Optional<T>.isAbsent(): Boolean {
    return !this.isPresent
  }

  private data class MergeResult(
    val finalId: RecipientId,
    val neededThreadMerge: Boolean
  )

  inner class BulkOperationsHandle internal constructor(private val database: SQLiteDatabase) {
    private val changedRecipients: MutableSet<RecipientId> = mutableSetOf()
    private val storageChangedRecipients: MutableSet<RecipientId> = mutableSetOf()

    fun setSystemContactInfo(
      id: RecipientId,
      systemProfileName: ProfileName,
      systemDisplayName: String?,
      photoUri: String?,
      systemPhoneLabel: String?,
      systemPhoneType: Int,
      systemContactUri: String?
    ) {
      val selection = "$ID = ? AND $PHONE_NUMBER_DISCOVERABLE != ?"
      val selectionArgs = SqlUtil.buildArgs(id, PhoneNumberDiscoverableState.NOT_DISCOVERABLE.id)

      val refreshQualifyingValues = ContentValues().apply {
        put(SYSTEM_GIVEN_NAME, systemProfileName.givenName)
        put(SYSTEM_FAMILY_NAME, systemProfileName.familyName)
        put(SYSTEM_JOINED_NAME, Util.firstNonNull(systemDisplayName, systemProfileName.toString()))
        put(SYSTEM_PHOTO_URI, photoUri)
        put(SYSTEM_PHONE_LABEL, systemPhoneLabel)
        put(SYSTEM_PHONE_TYPE, systemPhoneType)
      }
      val systemInfoChanged = update(SqlUtil.buildTrueUpdateQuery(selection, selectionArgs, refreshQualifyingValues), refreshQualifyingValues)

      val systemContactPresenceChanged = writableDatabase
        .update(TABLE_NAME)
        .values(SYSTEM_CONTACT_URI to systemContactUri)
        .where("$selection AND $SYSTEM_CONTACT_URI ${if (systemContactUri == null) "NOT NULL" else "IS NULL"}", selectionArgs)
        .run() > 0

      val contactUriValues = ContentValues().apply {
        put(SYSTEM_CONTACT_URI, systemContactUri)
      }
      val contactUriChanged = update(SqlUtil.buildTrueUpdateQuery(selection, selectionArgs, contactUriValues), contactUriValues)

      if (systemInfoChanged || systemContactPresenceChanged) {
        storageChangedRecipients.add(id)
      }

      if (systemInfoChanged || systemContactPresenceChanged || contactUriChanged) {
        changedRecipients.add(id)
      }

      writableDatabase
        .update(TABLE_NAME)
        .values(SYSTEM_INFO_PENDING to 0)
        .where(selection, selectionArgs)
        .run()
    }

    fun finish() {
      markAllRelevantEntriesDirty()
      clearSystemDataForPendingInfo()
      database.setTransactionSuccessful()
      database.endTransaction()
      changedRecipients.forEach { id -> AppDependencies.databaseObserver.notifyRecipientChanged(id) }
    }

    private fun markAllRelevantEntriesDirty() {
      val query = "$SYSTEM_INFO_PENDING = ? AND $STORAGE_SERVICE_ID NOT NULL"
      val args = SqlUtil.buildArgs("1")

      database.query(TABLE_NAME, ID_PROJECTION, query, args, null, null, null).use { cursor ->
        while (cursor.moveToNext()) {
          val id = RecipientId.from(cursor.requireNonNullString(ID))
          rotateStorageId(id)
        }
      }

      storageChangedRecipients.forEach { id -> rotateStorageId(id) }
    }

    private fun clearSystemDataForPendingInfo() {
      writableDatabase.rawQuery(
        """
        UPDATE $TABLE_NAME
        SET
          $SYSTEM_INFO_PENDING = 0,
          $SYSTEM_GIVEN_NAME = NULL,
          $SYSTEM_FAMILY_NAME = NULL,
          $SYSTEM_JOINED_NAME = NULL,
          $SYSTEM_PHOTO_URI = NULL,
          $SYSTEM_PHONE_LABEL = NULL,
          $SYSTEM_CONTACT_URI = NULL
        WHERE $SYSTEM_INFO_PENDING = 1
        RETURNING $ID
        """,
        null
      ).forEach { cursor ->
        val id = RecipientId.from(cursor.requireLong(ID))
        AppDependencies.databaseObserver.notifyRecipientChanged(id)
      }
    }
  }

  interface ColorUpdater {
    fun update(name: String, materialColor: MaterialColor?): ChatColors?
  }

  class RecipientReader internal constructor(private val cursor: Cursor) : Closeable {

    fun getCurrent(): Recipient {
      val id = RecipientId.from(cursor.requireLong(ID))
      return Recipient.resolved(id)
    }

    fun getNext(): Recipient? {
      return if (cursor.moveToNext()) {
        getCurrent()
      } else {
        null
      }
    }

    val count: Int
      get() = cursor.count

    override fun close() {
      cursor.close()
    }
  }

  class RecipientIterator(
    private val context: Context,
    private val cursor: Cursor
  ) : Iterator<RecipientRecord>, Closeable {

    override fun hasNext(): Boolean {
      return cursor.count != 0 && !cursor.isLast
    }

    override fun next(): RecipientRecord {
      if (!cursor.moveToNext()) {
        throw NoSuchElementException()
      }

      return RecipientTableCursorUtil.getRecord(context, cursor)
    }

    override fun close() {
      cursor.close()
    }
  }

  class MissingRecipientException(id: RecipientId?) : IllegalStateException("Failed to find recipient with ID: $id")

  private class GetOrInsertResult(val recipientId: RecipientId, val neededInsert: Boolean)

  data class ContactSearchQuery(
    val query: String,
    val includeSelfMode: IncludeSelfMode,
    val contactSearchSortOrder: ContactSearchSortOrder = ContactSearchSortOrder.NATURAL
  )

  sealed interface IncludeSelfMode {
    val includeSelf: Boolean
      get() = this is IncludeWithRemap || this == IncludeWithoutRemap

    data object Exclude : IncludeSelfMode
    data object IncludeWithoutRemap : IncludeSelfMode
    data class IncludeWithRemap(val title: String) : IncludeSelfMode
  }

  @VisibleForTesting
  internal class ContactSearchSelection private constructor(val where: String, val args: Array<String>) {

    @VisibleForTesting
    internal class Builder {
      private var includeRegistered = false
      private var includeNonRegistered = false
      private var includeGroupMembers = false
      private var includeVerified = false
      private var excludeId: RecipientId? = null
      private var excludeGroups = false
      private var searchQuery: String? = null

      fun withRegistered(includeRegistered: Boolean): Builder {
        this.includeRegistered = includeRegistered
        return this
      }

      fun withNonRegistered(includeNonRegistered: Boolean): Builder {
        this.includeNonRegistered = includeNonRegistered
        return this
      }

      fun withGroupMembers(includeGroupMembers: Boolean): Builder {
        this.includeGroupMembers = includeGroupMembers
        return this
      }

      fun withVerified(includeVerified: Boolean): Builder {
        this.includeVerified = includeVerified
        return this
      }

      fun excludeId(recipientId: RecipientId?): Builder {
        excludeId = recipientId
        return this
      }

      fun withGroups(includeGroups: Boolean): Builder {
        excludeGroups = !includeGroups
        return this
      }

      fun withSearchQuery(searchQuery: String): Builder {
        this.searchQuery = searchQuery
        return this
      }

      fun build(): ContactSearchSelection {
        check(!(!includeRegistered && !includeNonRegistered && !includeGroupMembers && !includeVerified)) { "Must include either registered, non-registered, group member, or verified recipients in search" }
        val stringBuilder = StringBuilder("(")
        val args: MutableList<Any?> = LinkedList()
        var hasPreceedingSection = false

        if (includeRegistered) {
          hasPreceedingSection = true
          stringBuilder.append("(")
          args.add(RegisteredState.REGISTERED.id)
          args.add(1)
          if (Util.isEmpty(searchQuery)) {
            stringBuilder.append(SIGNAL_CONTACT)
          } else {
            stringBuilder.append(QUERY_SIGNAL_CONTACT)
            args.add(searchQuery)
            args.add(searchQuery)
            args.add(searchQuery)
          }
          stringBuilder.append(")")
        }

        if (hasPreceedingSection && includeNonRegistered) {
          stringBuilder.append(" OR ")
        }

        if (includeNonRegistered) {
          hasPreceedingSection = true
          stringBuilder.append("(")
          args.add(RegisteredState.REGISTERED.id)

          if (Util.isEmpty(searchQuery)) {
            stringBuilder.append(NON_SIGNAL_CONTACT)
          } else {
            stringBuilder.append(QUERY_NON_SIGNAL_CONTACT)
            args.add(searchQuery)
            args.add(searchQuery)
            args.add(searchQuery)
          }

          stringBuilder.append(")")
        }

        if (hasPreceedingSection && includeGroupMembers) {
          stringBuilder.append(" OR ")
        }

        if (includeGroupMembers) {
          hasPreceedingSection = true
          stringBuilder.append("(")
          args.add(RegisteredState.REGISTERED.id)
          args.add(1)
          if (Util.isEmpty(searchQuery)) {
            stringBuilder.append(GROUP_MEMBER_CONTACT)
          } else {
            stringBuilder.append(QUERY_GROUP_MEMBER_CONTACT)
            args.add(searchQuery)
            args.add(searchQuery)
            args.add(searchQuery)
          }

          stringBuilder.append(")")
        }

        if (hasPreceedingSection && includeVerified) {
          stringBuilder.append(" OR ")
        }

        if (includeVerified) {
          stringBuilder.append("(")
          if (Util.isEmpty(searchQuery)) {
            stringBuilder.append(VERIFIED_CONTACT)
          } else {
            stringBuilder.append(QUERY_VERIFIED_CONTACT)
            args.add(searchQuery)
            args.add(searchQuery)
            args.add(searchQuery)
          }

          stringBuilder.append(")")
        }

        stringBuilder.append(")")
        stringBuilder.append(FILTER_BLOCKED)
        args.add(0)

        stringBuilder.append(FILTER_HIDDEN)
        args.add(0)

        if (excludeGroups) {
          stringBuilder.append(FILTER_GROUPS)
        }

        if (excludeId != null) {
          stringBuilder.append(FILTER_ID)
          args.add(excludeId!!.serialize())
        }

        return ContactSearchSelection(stringBuilder.toString(), args.map { obj: Any? -> obj.toString() }.toTypedArray())
      }
    }

    companion object {
      //language=sql
      private val HAS_GROUP_IN_COMMON = """
        EXISTS (
            SELECT 1 
            FROM ${GroupTable.MembershipTable.TABLE_NAME}
            INNER JOIN ${GroupTable.TABLE_NAME} ON ${GroupTable.TABLE_NAME}.${GroupTable.GROUP_ID} = ${GroupTable.MembershipTable.TABLE_NAME}.${GroupTable.MembershipTable.GROUP_ID}
            WHERE ${GroupTable.MembershipTable.TABLE_NAME}.${GroupTable.MembershipTable.RECIPIENT_ID} = $TABLE_NAME.$ID AND ${GroupTable.TABLE_NAME}.${GroupTable.IS_MEMBER} = 1 AND ${GroupTable.TABLE_NAME}.${GroupTable.TERMINATED_BY} = 0 AND ${GroupTable.TABLE_NAME}.${GroupTable.MMS} = 0
        )
      """
      val E164_SEARCH = "(($PHONE_NUMBER_SHARING != ${PhoneNumberSharingState.DISABLED.id} OR $SYSTEM_CONTACT_URI NOT NULL) AND $E164 GLOB ?)"
      const val FILTER_GROUPS = " AND $GROUP_ID IS NULL"
      const val FILTER_ID = " AND $ID != ?"
      const val FILTER_BLOCKED = " AND $BLOCKED = ?"
      const val FILTER_HIDDEN = " AND $HIDDEN = ?"
      const val NON_SIGNAL_CONTACT = "$REGISTERED != ? AND $SYSTEM_CONTACT_URI NOT NULL AND ($E164 NOT NULL OR $EMAIL NOT NULL)"
      val QUERY_NON_SIGNAL_CONTACT = "$NON_SIGNAL_CONTACT AND ($E164_SEARCH OR $EMAIL GLOB ? OR $SYSTEM_JOINED_NAME GLOB ?)"
      const val SIGNAL_CONTACT = "$REGISTERED = ? AND (NULLIF($SYSTEM_JOINED_NAME, '') NOT NULL OR $PROFILE_SHARING = ?) AND ($SORT_NAME NOT NULL OR $USERNAME NOT NULL)"
      val QUERY_SIGNAL_CONTACT = "$SIGNAL_CONTACT AND ($E164_SEARCH OR $SORT_NAME GLOB ? OR $USERNAME GLOB ?)"
      val GROUP_MEMBER_CONTACT = "$REGISTERED = ? AND $HAS_GROUP_IN_COMMON AND NOT (NULLIF($SYSTEM_JOINED_NAME, '') NOT NULL OR $PROFILE_SHARING = ?) AND ($SORT_NAME NOT NULL OR $USERNAME NOT NULL)"
      val QUERY_GROUP_MEMBER_CONTACT = "$GROUP_MEMBER_CONTACT AND ($E164_SEARCH OR $SORT_NAME GLOB ? OR $USERNAME GLOB ?)"
      val VERIFIED_CONTACT = "$ACI_COLUMN IN (SELECT ${IdentityTable.ADDRESS} FROM ${IdentityTable.TABLE_NAME} WHERE ${IdentityTable.VERIFIED} = ${VerifiedStatus.VERIFIED.toInt()})"
      val QUERY_VERIFIED_CONTACT = "$VERIFIED_CONTACT AND ($E164_SEARCH OR $SORT_NAME GLOB ? OR $USERNAME GLOB ?)"
    }
  }

  /**
   * Values that represent the index in the capabilities bitmask. Each index can store a 2-bit
   * value, which in this case is the value of [Recipient.Capability].
   */
  internal object Capabilities {
    const val BIT_LENGTH = 2

//    const val GROUPS_V2 = 0
//    const val GROUPS_V1_MIGRATION = 1
//    const val SENDER_KEY = 2
//    const val ANNOUNCEMENT_GROUPS = 3
//    const val CHANGE_NUMBER = 4
//    const val STORIES = 5
//    const val GIFT_BADGES = 6
//    const val PNP = 7
//    const val PAYMENT_ACTIVATION = 8
//    const val DELETE_SYNC = 9
//    const val VERSIONED_EXPIRATION_TIMER = 10
    const val STORAGE_SERVICE_ENCRYPTION_V2 = 11
    const val USERNAME_SYNC_MESSAGES = 12
    const val OPTIONAL_PHONE_NUMBER = 13
    const val REPLY_PRIVATELY = 14
    const val ADMIN_REMOVE_AND_DELETE = 15

    // IMPORTANT: We cannot store more than 32 capabilities in the bitmask.
  }

  enum class VibrateState(val id: Int) {
    DEFAULT(0),
    ENABLED(1),
    DISABLED(2);

    companion object {
      fun fromId(id: Int): VibrateState {
        return entries[id]
      }

      fun fromBoolean(enabled: Boolean): VibrateState {
        return if (enabled) ENABLED else DISABLED
      }
    }
  }

  enum class RegisteredState(val id: Int) {
    UNKNOWN(0),
    REGISTERED(1),
    NOT_REGISTERED(2);

    companion object {
      fun fromId(id: Int): RegisteredState {
        return entries[id]
      }
    }
  }

  enum class SealedSenderAccessMode(val mode: Int) {
    UNKNOWN(0),
    DISABLED(1),
    ENABLED(2),
    UNRESTRICTED(3);

    companion object {
      fun fromMode(mode: Int): SealedSenderAccessMode {
        return entries[mode]
      }
    }
  }

  enum class InsightsBannerTier(val id: Int) {
    NO_TIER(0),
    TIER_ONE(1),
    TIER_TWO(2);

    fun seen(tier: InsightsBannerTier): Boolean {
      return tier.id <= id
    }

    companion object {
      fun fromId(id: Int): InsightsBannerTier {
        return entries[id]
      }
    }
  }

  enum class RecipientType(val id: Int) {
    INDIVIDUAL(0),
    MMS(1),
    GV1(2),
    GV2(3),
    DISTRIBUTION_LIST(4),
    CALL_LINK(5),
    DELETED_CONTACT(6);

    companion object {
      fun fromId(id: Int): RecipientType {
        return entries[id]
      }
    }
  }

  enum class NotificationSetting(val id: Int) {
    SYSTEM_DEFAULT(0),
    DO_NOT_NOTIFY(1),
    ALWAYS_NOTIFY(2);

    companion object {
      fun fromId(id: Int): NotificationSetting {
        return entries[id]
      }

      fun resolve(setting: NotificationSetting, allowedByDefault: Boolean): NotificationSetting {
        return if (setting == SYSTEM_DEFAULT) {
          if (allowedByDefault) ALWAYS_NOTIFY else DO_NOT_NOTIFY
        } else {
          setting
        }
      }

      fun toBoolean(setting: NotificationSetting): Boolean? {
        return when (setting) {
          SYSTEM_DEFAULT -> null
          DO_NOT_NOTIFY -> false
          ALWAYS_NOTIFY -> true
        }
      }

      fun fromBoolean(value: Boolean?): NotificationSetting {
        return when (value) {
          null -> SYSTEM_DEFAULT
          false -> DO_NOT_NOTIFY
          true -> ALWAYS_NOTIFY
        }
      }

      fun toOptionalBool(setting: NotificationSetting): OptionalBool {
        return toBoolean(setting).toOptionalBool()
      }

      fun fromOptionalBool(optionalBool: OptionalBool): NotificationSetting {
        return fromBoolean(optionalBool.toBool())
      }
    }
  }

  enum class PhoneNumberSharingState(val id: Int) {
    UNKNOWN(0),
    ENABLED(1),
    DISABLED(2);

    val enabled
      get() = this == ENABLED || this == UNKNOWN

    companion object {
      fun fromId(id: Int): PhoneNumberSharingState {
        return entries[id]
      }
    }
  }

  enum class PhoneNumberDiscoverableState(val id: Int) {
    UNKNOWN(0),
    DISCOVERABLE(1),
    NOT_DISCOVERABLE(2);

    companion object {
      fun fromId(id: Int): PhoneNumberDiscoverableState {
        return entries[id]
      }
    }
  }

  data class CdsV2Result(
    val pni: PNI,
    val aci: ACI?
  )

  data class ProcessPnpTupleResult(
    val finalId: RecipientId,
    val requiredInsert: Boolean,
    val affectedIds: Set<RecipientId>,
    val oldIds: Set<RecipientId>,
    val changedNumberId: RecipientId?,
    val operations: List<PnpOperation>,
    val breadCrumbs: List<String>
  )

  class SseWithSelfAci(cause: Exception) : IllegalStateException(cause)
  class SseWithSelfAciNoSession(cause: Exception) : IllegalStateException(cause)
  class SseWithSelfPni(cause: Exception) : IllegalStateException(cause)
  class SseWithSelfPniNoSession(cause: Exception) : IllegalStateException(cause)
  class SseWithSelfE164(cause: Exception) : IllegalStateException(cause)
  class SseWithSelfE164NoSession(cause: Exception) : IllegalStateException(cause)
  class SseWithNoPniSessionsException(cause: Exception) : IllegalStateException(cause)
  class SseWithASinglePniSessionForSelfException(cause: Exception) : IllegalStateException(cause)
  class SseWithASinglePniSessionException(cause: Exception) : IllegalStateException(cause)
  class SseWithMultiplePniSessionsException(cause: Exception) : IllegalStateException(cause)

  data class ProfileUpdate(
    val profileName: ProfileName? = null,
    val about: Pair<String?, String?>? = null,
    val badges: List<Badge>? = null,
    val capabilities: SignalServiceProfile.Capabilities? = null,
    val sealedSenderAccessMode: SealedSenderAccessMode? = null,
    val phoneNumberSharing: PhoneNumberSharingState? = null,
    val expiringProfileKeyCredential: Pair<ProfileKey, ExpiringProfileKeyCredential>? = null,
    val clearUsername: Boolean = false,
    val clearSharedName: Boolean = false
  )

  data class RecipientNotificationData(val id: RecipientId, val channel: String)

  data class BlockedE164(val e164: String, val blockedAt: Long = 0)

  data class BlockedAci(val aci: ACI, val blockedAt: Long = 0)

  data class BlockedGroup(val groupId: ByteArray?, val blockedAt: Long)
}
