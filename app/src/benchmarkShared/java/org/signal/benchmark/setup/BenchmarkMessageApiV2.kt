/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.signal.benchmark.setup

import org.signal.core.models.ServiceId
import org.signal.libsignal.net.MultiRecipientMessageResponse
import org.signal.libsignal.net.MultiRecipientSendAuthorization
import org.signal.libsignal.net.MultiRecipientSendFailure
import org.signal.libsignal.net.RequestResult
import org.signal.libsignal.net.SealedSendFailure
import org.signal.libsignal.net.SingleOutboundSealedSenderMessage
import org.signal.libsignal.net.SingleOutboundUnsealedMessage
import org.signal.libsignal.net.SyncSendFailure
import org.signal.libsignal.net.UnsealedSendFailure
import org.signal.network.api.MessageApiV2
import org.signal.network.crypto.SealedSenderAccess
import org.whispersystems.signalservice.api.websocket.SignalWebSocket

/**
 * A [MessageApiV2] where every send succeeds without touching the network.
 */
class BenchmarkMessageApiV2(
  authWebSocket: SignalWebSocket.AuthenticatedWebSocket,
  unauthWebSocket: SignalWebSocket.UnauthenticatedWebSocket
) : MessageApiV2(authWebSocket, unauthWebSocket) {

  override suspend fun sendSealedSenderMessage(
    serviceId: ServiceId,
    timestamp: Long,
    contents: List<SingleOutboundSealedSenderMessage>,
    sealedSenderAccess: SealedSenderAccess,
    onlineOnly: Boolean,
    urgent: Boolean
  ): RequestResult<Unit, SealedSendFailure> = RequestResult.Success(Unit)

  override suspend fun sendMultiRecipientMessage(
    payload: ByteArray,
    timestamp: Long,
    auth: MultiRecipientSendAuthorization,
    onlineOnly: Boolean,
    urgent: Boolean
  ): RequestResult<MultiRecipientMessageResponse, MultiRecipientSendFailure> = RequestResult.Success(MultiRecipientMessageResponse(emptyList()))

  override suspend fun sendUnsealedSenderMessage(
    serviceId: ServiceId,
    timestamp: Long,
    contents: List<SingleOutboundUnsealedMessage>,
    onlineOnly: Boolean,
    urgent: Boolean
  ): RequestResult<Unit, UnsealedSendFailure> = RequestResult.Success(Unit)

  override suspend fun sendSyncMessage(
    timestamp: Long,
    contents: List<SingleOutboundUnsealedMessage>,
    urgent: Boolean
  ): RequestResult<Unit, SyncSendFailure> = RequestResult.Success(Unit)
}
