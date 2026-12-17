/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.messages

import org.thoughtcrime.securesms.keyvalue.SignalStore
import org.thoughtcrime.securesms.net.DeviceTransferBlockingInterceptor
import org.thoughtcrime.securesms.util.Environment

/**
 * The account level reasons the auth websocket may not connect at all. Used by the socket itself and by [IncomingMessageObserver],
 * so the observer waits on the same conditions the socket enforces.
 */
object AuthWebSocketGate {

  @JvmStatic
  fun blockedReason(): NotConnectingReason? {
    return when {
      !SignalStore.account.isRegistered -> NotConnectingReason.NOT_REGISTERED
      SignalStore.account.isUnauthorizedReceived -> NotConnectingReason.UNAUTHORIZED
      SignalStore.misc.isClientDeprecated -> NotConnectingReason.CLIENT_DEPRECATED
      DeviceTransferBlockingInterceptor.getInstance().isBlockingNetwork -> NotConnectingReason.DEVICE_TRANSFER
      Environment.IS_INSTRUMENTATION -> NotConnectingReason.INSTRUMENTATION
      else -> null
    }
  }

  @JvmStatic
  fun canConnect(): Boolean {
    return blockedReason() == null
  }
}

enum class NotConnectingReason {
  NOT_REGISTERED,
  UNAUTHORIZED,
  CLIENT_DEPRECATED,
  DEVICE_TRANSFER,
  INSTRUMENTATION,
  CLOCK_SKEW,
  NO_NETWORK,
  BACKGROUND_IDLE
}
