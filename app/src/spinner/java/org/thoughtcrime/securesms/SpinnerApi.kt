/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms

import org.signal.core.util.logging.Log
import org.signal.network.util.JsonUtil
import org.signal.spinner.PluginResult
import org.thoughtcrime.securesms.groups.GroupId

typealias ApiParams = Map<String, List<String>>

@PublishedApi
internal val SPINNER_API_TAG = Log.tag(ApiSpec::class)

data class ApiSpec(
  val handler: (ApiParams) -> PluginResult,
  val params: List<Param>
)

data class Param(
  val name: String,
  val default: String,
  val placeholder: String? = null
)

fun ApiParams.string(key: String): String? = this[key]?.firstOrNull()?.takeIf { it.isNotEmpty() }

fun ApiParams.long(key: String): Long? = string(key)?.toLongOrNull()

fun ApiParams.int(key: String): Int? = string(key)?.toIntOrNull()

fun ApiParams.bool(key: String, default: Boolean): Boolean = string(key)?.toBooleanStrictOrNull() ?: default

fun ApiParams.list(key: String): List<String> = string(key)?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

fun parseGroupId(encoded: String): GroupId? = runCatching { GroupId.parse(encoded) }.getOrNull()

fun jsonResult(value: Any?): PluginResult.JsonResult = PluginResult.JsonResult(JsonUtil.toJson(value))

fun Any.toJsonResult(): PluginResult.JsonResult = jsonResult(this)

fun errorResult(message: String): PluginResult.ErrorResult = PluginResult.ErrorResult(message = message)

inline fun guarded(name: String, block: () -> PluginResult): PluginResult {
  return try {
    block()
  } catch (e: Exception) {
    Log.w(SPINNER_API_TAG, "$name failed", e)
    errorResult("$name failed: ${e.javaClass.simpleName}: ${e.message}")
  }
}
