package org.whispersystems.signalservice.internal.websocket

import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.core.Single
import org.signal.libsignal.net.ChatConnection
import org.signal.network.websocket.WebSocketRequestMessage
import org.signal.network.websocket.WebSocketResponseMessage
import org.signal.network.websocket.WebsocketResponse
import org.whispersystems.signalservice.api.websocket.WebSocketConnectionState
import java.io.IOException
import java.util.Optional
import java.util.concurrent.TimeoutException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Common interface for the web socket connection API. [LibSignalChatConnection] is the production implementation.
 */
interface WebSocketConnection {
  companion object {
    val DEFAULT_SEND_TIMEOUT = 10.seconds
  }

  val name: String

  fun connect(): Observable<WebSocketConnectionState>

  fun isDead(): Boolean

  /** Whether the connection is currently established directly, rather than through a reflector or proxy. False while not connected. */
  fun isConnectedDirectly(): Boolean = false

  fun disconnect()

  /**
   * Unlike [disconnect], this connection should not be reused after calling this method.
   */
  fun shutdown() {
    disconnect()
  }

  /** Waits for a disconnect in progress to finish. Returns false if it is still closing after [timeout]. */
  fun awaitClosed(timeout: Duration): Boolean = true

  @Throws(IOException::class)
  fun sendRequest(request: WebSocketRequestMessage): Single<WebsocketResponse> {
    return sendRequest(request, DEFAULT_SEND_TIMEOUT.inWholeSeconds)
  }

  @Throws(IOException::class)
  fun sendRequest(request: WebSocketRequestMessage, timeoutSeconds: Long): Single<WebsocketResponse>

  suspend fun sendRequestSuspend(request: WebSocketRequestMessage, timeout: Duration = DEFAULT_SEND_TIMEOUT): WebsocketResponse

  @Throws(IOException::class)
  fun sendKeepAlive()

  fun readRequestIfAvailable(): Optional<WebSocketRequestMessage>

  @Throws(TimeoutException::class, IOException::class)
  fun readRequest(timeoutMillis: Long): WebSocketRequestMessage

  @Throws(IOException::class)
  fun sendResponse(response: WebSocketResponseMessage)

  suspend fun <T> runWithChatConnection(callback: (ChatConnection) -> T): T
}
