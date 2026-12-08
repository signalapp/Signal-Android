/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms

import android.content.Context
import org.signal.spinner.PluginResult
import org.thoughtcrime.securesms.apkupdate.ApkUpdateRefreshListener
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.service.AnalyzeDatabaseAlarmListener
import org.thoughtcrime.securesms.service.ArchiveCredentialRefreshListener
import org.thoughtcrime.securesms.service.DirectoryRefreshListener
import org.thoughtcrime.securesms.service.LocalBackupListener
import org.thoughtcrime.securesms.service.MessageBackupListener
import org.thoughtcrime.securesms.service.PersistentAlarmManagerListener
import org.thoughtcrime.securesms.service.RotateSenderCertificateListener
import org.thoughtcrime.securesms.service.RotateSignedPreKeyListener

/**
 * Runs a [PersistentAlarmManagerListener]'s alarm work now, instead of backdating its stored time and waiting for the alarm.
 */
object AlarmApis {

  private val alarms: Map<String, () -> PersistentAlarmManagerListener> = linkedMapOf(
    "localBackup" to { LocalBackupListener() },
    "remoteBackup" to { MessageBackupListener() },
    "archiveCredentialRefresh" to { ArchiveCredentialRefreshListener() },
    "directoryRefresh" to { DirectoryRefreshListener() },
    "rotateSignedPreKey" to { RotateSignedPreKeyListener() },
    "rotateSenderCertificate" to { RotateSenderCertificateListener() },
    "analyzeDatabase" to { AnalyzeDatabaseAlarmListener() },
    "apkUpdate" to { ApkUpdateRefreshListener() }
  )

  private val onAlarm by lazy {
    PersistentAlarmManagerListener::class.java.getDeclaredMethod("onAlarm", Context::class.java, Long::class.javaPrimitiveType).apply { isAccessible = true }
  }

  val apis: Map<String, ApiSpec> = mapOf(
    "fireAlarm" to ApiSpec(::fireAlarm, listOf(Param("name", "localBackup", placeholder = alarms.keys.joinToString("|"))))
  )

  private fun fireAlarm(params: ApiParams): PluginResult = guarded("fireAlarm") {
    val name = params.string("name") ?: return errorResult("Missing 'name'. Use one of ${alarms.keys.joinToString()}")
    val listener = alarms[name]?.invoke() ?: return errorResult("Unknown alarm '$name'. Use one of ${alarms.keys.joinToString()}")

    val now = System.currentTimeMillis()
    val next = onAlarm.invoke(listener, AppDependencies.application, now) as Long
    jsonResult(mapOf("fired" to name, "nextScheduledTime" to next, "nextInMs" to next - now))
  }
}
