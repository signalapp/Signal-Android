/*
 * Copyright 2025 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.whispersystems.signalservice.api.websocket

import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.addTo
import io.reactivex.rxjava3.kotlin.subscribeBy
import io.reactivex.rxjava3.schedulers.Schedulers
import io.reactivex.rxjava3.subjects.BehaviorSubject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.signal.core.util.SleepTimer
import org.signal.core.util.concurrent.SignalDispatchers
import org.signal.core.util.logging.Log
import org.signal.core.util.orNull
import org.signal.libsignal.internal.CompletableFuture
import org.signal.libsignal.net.AuthenticatedChatConnection
import org.signal.libsignal.net.BadRequestError
import org.signal.libsignal.net.ChatConnection
import org.signal.libsignal.net.RequestResult
import org.signal.libsignal.net.UnauthenticatedChatConnection
import org.signal.network.crypto.SealedSenderAccess
import org.signal.network.websocket.WebSocketRequestMessage
import org.signal.network.websocket.WebSocketResponseMessage
import org.signal.network.websocket.WebsocketResponse
import org.whispersystems.signalservice.api.messages.EnvelopeResponse
import org.whispersystems.signalservice.internal.push.Envelope
import org.whispersystems.signalservice.internal.util.awaitRequest
import org.whispersystems.signalservice.internal.websocket.WebSocketConnection
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletionException
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeoutException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

private typealias Listener = () -> Unit

/**
 * Base wrapper around a [WebSocketConnection] to provide a more developer friend interface to websocket
 * interactions.
 */
sealed class SignalWebSocket(
  private val connectionFactory: WebSocketFactory,
  private val canConnect: CanConnect,
  val sleepTimer: SleepTimer,
  private val disconnectTimeout: Duration
) {

  companion object {
    private val TAG = Log.tag(SignalWebSocket::class)

    const val SERVER_DELIVERED_TIMESTAMP_HEADER = "X-Signal-Timestamp"

    const val FOREGROUND_KEEPALIVE = "Foregrounded"

    private val PREVIOUS_CONNECTION_CLOSE_WAIT = 1.seconds
    private val PREVIOUS_CONNECTION_CLOSE_LOG_THRESHOLD = 10.milliseconds
    private val MAX_DISCONNECT_DEFERRAL = 2.minutes
    private val DISCONNECT_DEFERRAL_CHECK_INTERVAL = 1.seconds
  }

  @Volatile
  private var connection: WebSocketConnection? = null
  val connectionName
    get() = connection?.name ?: "[null]"

  private val _state: BehaviorSubject<WebSocketConnectionState> = BehaviorSubject.createDefault(WebSocketConnectionState.DISCONNECTED)
  protected var disposable: CompositeDisposable = CompositeDisposable()

  private val keepAliveTokens: MutableSet<String> = CopyOnWriteArraySet()
  private val keepAliveChangeListeners: MutableSet<Listener> = CopyOnWriteArraySet()

  private val scope = CoroutineScope(SupervisorJob() + SignalDispatchers.IO)

  @Volatile
  private var delayedDisconnectJob: Job? = null

  private var closingConnection: WebSocketConnection? = null

  private var connectionId = 0L

  val state: Observable<WebSocketConnectionState> = _state
  val stateSnapshot: WebSocketConnectionState
    get() = _state.value!!

  /** See [WebSocketConnection.isConnectedDirectly]. */
  val isConnectedDirectly: Boolean
    get() = connection?.isConnectedDirectly() == true

  /**
   * Indicate that WebSocketConnection can now be made and attempt to connect.
   */
  @Synchronized
  @Throws(WebSocketUnavailableException::class)
  fun connect() {
    getWebSocket()
  }

  /**
   * Indicate that WebSocketConnection can no longer be made and disconnect.
   */
  @Synchronized
  fun disconnect() {
    if (connection != null) {
      disposable.dispose()

      connection!!.shutdown()
      closingConnection = connection
      connection = null

      if (!_state.value!!.isFailure) {
        _state.onNext(WebSocketConnectionState.DISCONNECTED)
      }
    }
  }

  @Synchronized
  @Throws(IOException::class)
  fun sendKeepAlive() {
    if (canConnect.canConnect()) {
      Log.v(TAG, "$connectionName keepAliveTokens: $keepAliveTokens")
      getWebSocket().sendKeepAlive()
    }
  }

  fun hasKeepAliveTokens(): Boolean {
    return keepAliveTokens.isNotEmpty()
  }

  @JvmOverloads
  fun registerKeepAliveToken(token: String, connect: Boolean = true) {
    val changed = keepAliveTokens.add(token)
    if (changed) {
      Log.v(TAG, "$connectionName Adding keepAliveToken: $token, current: $keepAliveTokens")
    }

    synchronized(this) {
      delayedDisconnectJob?.cancel()
      delayedDisconnectJob = null
    }

    if (!connect) {
      Log.v(TAG, "$connectionName Not connecting for keepAliveToken: $token")
    } else if (canConnect.canConnect()) {
      val callSite = IllegalStateException("Background connect for keepAliveToken $token failed")
      scope.launch {
        try {
          connect()
        } catch (e: WebSocketUnavailableException) {
          Log.w(TAG, "$connectionName Keep alive requested, but connection not available", e)
        } catch (e: RuntimeException) {
          throw callSite.initCause(e)
        }
      }
    } else {
      Log.w(TAG, "$connectionName Keep alive requested, but connection not available")
    }

    if (changed) {
      keepAliveChangeListeners.forEach { it() }
    }
  }

  fun removeKeepAliveToken(token: String) {
    if (keepAliveTokens.remove(token)) {
      Log.v(TAG, "$connectionName Removing keepAliveToken: $token, remaining: $keepAliveTokens")
      synchronized(this) {
        startDelayedDisconnectIfNecessary()
      }
    }

    keepAliveChangeListeners.forEach { it() }
  }

  fun addKeepAliveChangeListener(listener: Listener) {
    keepAliveChangeListeners.add(listener)
  }

  fun removeKeepAliveChangeListener(listener: Listener) {
    keepAliveChangeListeners.remove(listener)
  }

  fun request(request: WebSocketRequestMessage): Single<WebsocketResponse> {
    return try {
      restartDelayedDisconnectIfNecessary()
      getWebSocket().sendRequest(request)
    } catch (e: IOException) {
      Single.error(e)
    }
  }

  fun request(request: WebSocketRequestMessage, timeout: Duration): Single<WebsocketResponse> {
    return try {
      restartDelayedDisconnectIfNecessary()
      getWebSocket().sendRequest(request, timeout.inWholeSeconds)
    } catch (e: IOException) {
      Single.error(e)
    }
  }

  /**
   * Coroutine-friendly variant of [request].
   */
  suspend fun requestSuspend(request: WebSocketRequestMessage, timeout: Duration = WebSocketConnection.DEFAULT_SEND_TIMEOUT): WebsocketResponse {
    restartDelayedDisconnectIfNecessary()
    return getWebSocket().sendRequestSuspend(request, timeout)
  }

  /** Acks only on the delivering connection, since ack ids are per connection and would confirm a different envelope elsewhere. */
  @Synchronized
  @Throws(IOException::class)
  fun sendAck(response: EnvelopeResponse) {
    val current = connection
    val isDeliveringConnection = response.connectionId == connectionId

    if (current != null && isDeliveringConnection && !current.isDead()) {
      current.sendResponse(response.websocketRequest.getWebSocketResponse())
    } else {
      throw IOException("Connection that delivered the envelope is closed")
    }
  }

  /**
   * Issues a libsignal future-returning request on the chat connection, awaits the result,
   * and converts any failure into a [RequestResult] error variant.
   *
   * Bounded by [timeout] so a caller can't hang indefinitely acquiring a connection or waiting
   * on a connection that has stopped responding.
   */
  protected suspend fun <Result, Error : BadRequestError> runCatchingWithChatConnectionInternal(
    timeout: Duration = WebSocketConnection.DEFAULT_SEND_TIMEOUT,
    callback: (ChatConnection) -> CompletableFuture<RequestResult<Result, Error>>
  ): RequestResult<Result, Error> {
    return try {
      restartDelayedDisconnectIfNecessary()
      withTimeout(timeout) {
        getWebSocket().runWithChatConnection(callback).awaitRequest()
      }
    } catch (e: TimeoutCancellationException) {
      Log.w(TAG, "$connectionName [runCatchingWithChatConnection] Timed out after $timeout")
      RequestResult.RetryableNetworkError(SocketTimeoutException("Timed out waiting for chat connection response").apply { initCause(e) })
    } catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    } catch (throwable: Throwable) {
      throwable.toNetworkRequestResult()
    }
  }

  @Synchronized
  @Throws(WebSocketUnavailableException::class, IOException::class)
  protected fun getExistingWebSocket(): Pair<WebSocketConnection, Long> {
    if (!canConnect.canConnect()) {
      throw WebSocketUnavailableException()
    }

    return (connection ?: throw IOException("No open connection")) to connectionId
  }

  @Throws(WebSocketUnavailableException::class)
  protected fun getWebSocket(): WebSocketConnection {
    if (!canConnect.canConnect()) {
      throw WebSocketUnavailableException()
    }

    connection?.takeIf { !it.isDead() }?.let { return it }

    return getOrCreateWebSocketLocked()
  }

  @Synchronized
  @Throws(WebSocketUnavailableException::class)
  private fun getOrCreateWebSocketLocked(): WebSocketConnection {
    if (!canConnect.canConnect()) {
      throw WebSocketUnavailableException()
    }

    if (connection == null || connection?.isDead() == true) {
      connection?.shutdown()
      disposable.dispose()

      val previous = connection ?: closingConnection
      closingConnection = null
      if (previous != null) {
        awaitPreviousConnectionClosed(previous)
      }

      disposable = CompositeDisposable()
      val newConnection = connectionFactory.createConnection()

      newConnection
        .connect()
        .subscribeOn(Schedulers.io())
        .observeOn(Schedulers.io())
        .subscribeBy { _state.onNext(it) }
        .addTo(disposable)

      this.connection = newConnection
      connectionId++
      onNewConnection()

      startDelayedDisconnectIfNecessary()
    }

    return connection!!
  }

  private fun awaitPreviousConnectionClosed(previous: WebSocketConnection) {
    val startTime = System.nanoTime()
    val closed = previous.awaitClosed(PREVIOUS_CONNECTION_CLOSE_WAIT)
    val waited = (System.nanoTime() - startTime).nanoseconds

    if (!closed) {
      Log.w(TAG, "${previous.name} still closing after $PREVIOUS_CONNECTION_CLOSE_WAIT, connecting anyway")
    } else if (waited >= PREVIOUS_CONNECTION_CLOSE_LOG_THRESHOLD) {
      Log.i(TAG, "${previous.name} took $waited to finish closing before reconnecting")
    }
  }

  private fun startDelayedDisconnectIfNecessary() {
    if (connection.isAlive() && keepAliveTokens.isEmpty()) {
      delayedDisconnectJob?.cancel()
      delayedDisconnectJob = scope.launch {
        Log.v(TAG, "$connectionName Disconnect scheduled in $disconnectTimeout")
        delay(disconnectTimeout)

        if (isDeliveryInProgress()) {
          Log.i(TAG, "$connectionName Deferring scheduled disconnect until delivered messages are drained and acked")
          val drained = withTimeoutOrNull(MAX_DISCONNECT_DEFERRAL) {
            while (isDeliveryInProgress()) {
              delay(DISCONNECT_DEFERRAL_CHECK_INTERVAL)
            }
          }
          if (drained == null) {
            Log.w(TAG, "$connectionName Messages still in flight after $MAX_DISCONNECT_DEFERRAL, disconnecting anyway")
          }
        }

        synchronized(this@SignalWebSocket) {
          if (!hasKeepAliveTokens()) {
            disconnect()
          }
        }
      }
    }
  }

  protected open fun isDeliveryInProgress(): Boolean = false

  protected open fun onNewConnection() = Unit

  protected fun restartDelayedDisconnectIfNecessary() {
    if (delayedDisconnectJob?.isActive != true) {
      return
    }
    synchronized(this) {
      if (delayedDisconnectJob?.isActive == true) {
        startDelayedDisconnectIfNecessary()
      }
    }
  }

  @Synchronized
  fun forceNewWebSocket() {
    Log.i(TAG, "$connectionName Forcing new WebSocket, canConnect: ${canConnect.canConnect()}")
    disconnect()
  }

  private fun WebSocketConnection?.isAlive(): Boolean {
    return this?.isDead() == false
  }

  protected fun WebSocketRequestMessage.isSignalServiceEnvelope(): Boolean {
    return "PUT" == this.verb && "/api/v1/message" == this.path
  }

  protected fun WebSocketRequestMessage.isSocketEmptyRequest(): Boolean {
    return "PUT" == this.verb && "/api/v1/queue/empty" == this.path
  }

  private fun WebSocketRequestMessage.getWebSocketResponse(): WebSocketResponseMessage {
    return if (this.isSignalServiceEnvelope()) {
      WebSocketResponseMessage.Builder()
        .id(this.id)
        .status(200)
        .message("OK")
        .build()
    } else {
      WebSocketResponseMessage.Builder()
        .id(this.id)
        .status(400)
        .message("Unknown")
        .build()
    }
  }

  /**
   * WebSocket type for communicating with the server without authenticating. Also known as "unidentified".
   */
  class UnauthenticatedWebSocket(connectionFactory: WebSocketFactory, canConnect: CanConnect, sleepTimer: SleepTimer, disconnectTimeoutMs: Long) : SignalWebSocket(connectionFactory, canConnect, sleepTimer, disconnectTimeoutMs.milliseconds) {
    fun request(requestMessage: WebSocketRequestMessage, sealedSenderAccess: SealedSenderAccess): Single<WebsocketResponse> {
      val headers: MutableList<String> = requestMessage.headers.toMutableList()
      if (sealedSenderAccess.applyHeader()) {
        headers.add(sealedSenderAccess.header)
      }

      val message = requestMessage
        .newBuilder()
        .headers(headers)
        .build()

      try {
        return request(message)
          .flatMap<WebsocketResponse> { response ->
            if (response.status == 401) {
              val fallback = sealedSenderAccess.switchToFallback()
              if (fallback != null) {
                return@flatMap request(requestMessage, fallback)
              }
            }
            Single.just(response)
          }
      } catch (e: IOException) {
        return Single.error(e)
      }
    }

    /**
     * Coroutine-friendly variant of the sealed-sender [request].
     */
    suspend fun requestSuspend(requestMessage: WebSocketRequestMessage, sealedSenderAccess: SealedSenderAccess): WebsocketResponse {
      val headers: MutableList<String> = requestMessage.headers.toMutableList()
      if (sealedSenderAccess.applyHeader()) {
        headers.add(sealedSenderAccess.header)
      }

      val message = requestMessage
        .newBuilder()
        .headers(headers)
        .build()

      val response = requestSuspend(message)
      if (response.status == 401) {
        val fallback = sealedSenderAccess.switchToFallback()
        if (fallback != null) {
          return requestSuspend(requestMessage, fallback)
        }
      }
      return response
    }

    suspend fun <Result, Error : BadRequestError> runCatchingWithChatConnection(
      timeout: Duration = WebSocketConnection.DEFAULT_SEND_TIMEOUT,
      callback: (UnauthenticatedChatConnection) -> CompletableFuture<RequestResult<Result, Error>>
    ): RequestResult<Result, Error> = runCatchingWithChatConnectionInternal(timeout) { callback(it as UnauthenticatedChatConnection) }

    /**
     * Companion to [runCatchingWithChatConnection] for libsignal's streaming endpoints, which hand back a [kotlinx.coroutines.flow.Flow] rather than a future.
     * The stream is started on the chat connection here; collecting it (and classifying whatever it throws) is up to the caller.
     */
    suspend fun <T> withChatConnection(callback: (UnauthenticatedChatConnection) -> T): T {
      restartDelayedDisconnectIfNecessary()
      return getWebSocket().runWithChatConnection { callback(it as UnauthenticatedChatConnection) }
    }
  }

  /**
   * WebSocket type for communicating with the server with authentication. Also known as "identified".
   */
  class AuthenticatedWebSocket(connectionFactory: WebSocketFactory, canConnect: CanConnect, sleepTimer: SleepTimer, disconnectTimeoutMs: Long) : SignalWebSocket(connectionFactory, canConnect, sleepTimer, disconnectTimeoutMs.milliseconds) {

    @Volatile
    private var batchInProgress = false

    @Volatile
    private var drained = false

    suspend fun <Result, Error : BadRequestError> runCatchingWithChatConnection(
      timeout: Duration = WebSocketConnection.DEFAULT_SEND_TIMEOUT,
      callback: (AuthenticatedChatConnection) -> CompletableFuture<RequestResult<Result, Error>>
    ): RequestResult<Result, Error> = runCatchingWithChatConnectionInternal(timeout) { callback(it as AuthenticatedChatConnection) }

    /**
     * The reads a batch of messages off of the websocket.
     *
     * Rather than just provide you the batch as a return value, it will invoke the provided callback with the
     * batch as an argument. If you are able to successfully process them, this method will then ack all of the
     * messages so that they won't be re-delivered in the future.
     *
     * The return value of this method is a boolean indicating whether or not there are more messages in the
     * queue to be read (true if there's still more, or false if you've drained everything).
     *
     * However, this return value is only really useful the first time you read from the websocket. That's because
     * the websocket will only ever let you know if it's drained *once* for any given connection. So if this method
     * returns false, a subsequent call while using the same websocket connection will simply block until we either
     * get a new message or hit the timeout.
     *
     * Concerning the requested batch size, it's worth noting that this is simply an upper bound. This method will
     * not wait extra time until the batch has "filled up". Instead, it will wait for a single message, and then
     * take any extra messages that are also available up until you've hit your batch size.
     */
    @Throws(TimeoutException::class, WebSocketUnavailableException::class, IOException::class)
    fun readMessageBatch(timeout: Long, batchSize: Int, callback: MessageReceivedCallback): Boolean {
      val responses: MutableList<EnvelopeResponse> = ArrayList()
      var hitEndOfQueue = false

      val (connection, connectionId) = getExistingWebSocket()
      val firstEnvelope: EnvelopeResponse? = waitForSingleMessage(connection, connectionId, timeout)

      if (firstEnvelope != null) {
        responses.add(firstEnvelope)
      } else {
        hitEndOfQueue = true
      }

      if (!hitEndOfQueue) {
        for (i in 1 until batchSize) {
          val request = connection.readRequestIfAvailable().orNull()

          if (request != null) {
            if (request.isSignalServiceEnvelope()) {
              responses.add(request.toEnvelopeResponse(connectionId))
            } else if (request.isSocketEmptyRequest()) {
              hitEndOfQueue = true
              break
            }
          } else {
            break
          }
        }
      }

      if (responses.size > 0) {
        batchInProgress = true
        try {
          callback.onMessageBatch(responses)
        } finally {
          batchInProgress = false
        }
      }

      if (hitEndOfQueue) {
        drained = true
      }

      return !hitEndOfQueue
    }

    override fun isDeliveryInProgress(): Boolean {
      return batchInProgress || !drained
    }

    override fun onNewConnection() {
      drained = false
    }

    @Throws(TimeoutException::class, WebSocketUnavailableException::class, IOException::class)
    private fun waitForSingleMessage(connection: WebSocketConnection, connectionId: Long, timeout: Long): EnvelopeResponse? {
      while (true) {
        val request = connection.readRequest(timeout)

        if (request.isSignalServiceEnvelope()) {
          return request.toEnvelopeResponse(connectionId)
        } else if (request.isSocketEmptyRequest()) {
          return null
        }
      }
    }

    private fun WebSocketRequestMessage.toEnvelopeResponse(connectionId: Long): EnvelopeResponse {
      val timestamp = this.findHeader()

      if (timestamp == null) {
        Log.w(TAG, "Failed to parse $SERVER_DELIVERED_TIMESTAMP_HEADER")
      }

      val envelope = try {
        Envelope.ADAPTER.decode(this.body!!.toByteArray())
      } catch (e: Exception) {
        Log.w(TAG, "Failed to parse envelope!", e)
        return EnvelopeResponse.Unparseable(this, connectionId)
      }

      return EnvelopeResponse.Parsed(envelope, timestamp ?: 0, this, connectionId)
    }

    private fun WebSocketRequestMessage.findHeader(): Long? {
      if (this.headers.isEmpty()) {
        return null
      }

      return this.headers
        .asSequence()
        .filter { it.startsWith(SERVER_DELIVERED_TIMESTAMP_HEADER) }
        .map { it.split(":") }
        .filter { it.size == 2 && it[0].trim().lowercase() == SERVER_DELIVERED_TIMESTAMP_HEADER.lowercase() }
        .map { it[1].trim() }
        .filter { it.isNotEmpty() }
        .firstOrNull()
        ?.toLongOrNull()
    }

    /**
     * For receiving a callback when a new message has been
     * received.
     */
    fun interface MessageReceivedCallback {
      /** Called with the batch of envelopes. You are responsible for sending acks.  */
      fun onMessageBatch(envelopeResponses: List<EnvelopeResponse>)
    }
  }

  fun interface CanConnect {
    fun canConnect(): Boolean
  }
}

private fun <T, E : BadRequestError> Throwable.toNetworkRequestResult(): RequestResult<T, E> {
  val cause = if (this is CompletionException && this.cause != null) {
    this.cause!!
  } else {
    this
  }
  return when (cause) {
    is IOException -> RequestResult.RetryableNetworkError(cause)
    is CancellationException -> RequestResult.RetryableNetworkError(IOException("Request cancelled", cause))
    else -> RequestResult.ApplicationError(cause)
  }
}
