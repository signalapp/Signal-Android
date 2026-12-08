/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms

import android.Manifest
import android.content.ContentProviderOperation
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import androidx.core.content.ContextCompat
import org.signal.spinner.PluginResult
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.jobs.DirectoryRefreshJob

/**
 * Seeds the device address book with throwaway contacts under a fake local account, which never syncs anywhere.
 */
object ContactApis {

  private const val ACCOUNT_TYPE = "org.signal.spinner"
  private const val ACCOUNT_NAME = "spinner-test-contacts"

  val apis: Map<String, ApiSpec> = mapOf(
    "contactAdd" to ApiSpec(
      ::contactAdd,
      listOf(
        Param("given", "Test"),
        Param("family", ""),
        Param("phoneticGiven", ""),
        Param("phoneticFamily", ""),
        Param("e164", "", placeholder = "+15551234567"),
        Param("refresh", "false", placeholder = "true = run a directory refresh afterward")
      )
    ),
    "contactClear" to ApiSpec(::contactClear, listOf(Param("refresh", "false")))
  )

  private fun contactAdd(params: ApiParams): PluginResult = guarded("contactAdd") {
    permissionError()?.let { return it }

    val operations = arrayListOf(
      ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
        .withValue(RawContacts.ACCOUNT_TYPE, ACCOUNT_TYPE)
        .withValue(RawContacts.ACCOUNT_NAME, ACCOUNT_NAME)
        .build(),
      ContentProviderOperation.newInsert(Data.CONTENT_URI)
        .withValueBackReference(Data.RAW_CONTACT_ID, 0)
        .withValue(Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
        .withValue(StructuredName.GIVEN_NAME, params.string("given"))
        .withValue(StructuredName.FAMILY_NAME, params.string("family"))
        .withValue(StructuredName.PHONETIC_GIVEN_NAME, params.string("phoneticGiven"))
        .withValue(StructuredName.PHONETIC_FAMILY_NAME, params.string("phoneticFamily"))
        .build()
    )

    params.string("e164")?.let { number ->
      operations += ContentProviderOperation.newInsert(Data.CONTENT_URI)
        .withValueBackReference(Data.RAW_CONTACT_ID, 0)
        .withValue(Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
        .withValue(Phone.NUMBER, number)
        .withValue(Phone.TYPE, Phone.TYPE_MOBILE)
        .build()
    }

    val results = AppDependencies.application.contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
    val rawContactId = results.firstOrNull()?.uri?.lastPathSegment?.toLongOrNull()
    maybeRefresh(params)

    jsonResult(mapOf("rawContactId" to rawContactId))
  }

  private fun contactClear(params: ApiParams): PluginResult = guarded("contactClear") {
    permissionError()?.let { return it }

    val uri = RawContacts.CONTENT_URI.buildUpon().appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true").build()
    val deleted = AppDependencies.application.contentResolver.delete(
      uri,
      "${RawContacts.ACCOUNT_TYPE} = ? AND ${RawContacts.ACCOUNT_NAME} = ?",
      arrayOf(ACCOUNT_TYPE, ACCOUNT_NAME)
    )
    maybeRefresh(params)

    jsonResult(mapOf("deleted" to deleted))
  }

  private fun maybeRefresh(params: ApiParams) {
    if (params.bool("refresh", false)) {
      AppDependencies.jobManager.add(DirectoryRefreshJob(false))
    }
  }

  private fun permissionError(): PluginResult? {
    val context = AppDependencies.application
    val missing = listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
      .filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }

    if (missing.isEmpty()) return null
    return errorResult("Missing ${missing.joinToString()}. Run: " + missing.joinToString("; ") { "adb shell pm grant ${context.packageName} $it" })
  }
}
