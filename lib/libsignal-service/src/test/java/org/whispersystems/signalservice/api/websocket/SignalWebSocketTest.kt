package org.whispersystems.signalservice.api.websocket

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.reactivex.rxjava3.core.Observable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.signal.core.util.concurrent.SignalDispatchers
import org.signal.libsignal.internal.CompletableFuture
import org.signal.libsignal.net.RequestResult
import org.signal.network.websocket.WebSocketRequestMessage
import org.signal.network.websocket.WebSocketResponseMessage
import org.whispersystems.signalservice.api.messages.EnvelopeResponse
import org.whispersystems.signalservice.internal.push.Envelope
import org.whispersystems.signalservice.internal.websocket.WebSocketConnection
import java.io.IOException
import java.util.Optional

class SignalWebSocketTest {

  private val connections = mutableListOf<WebSocketConnection>()
  private val testDispatcher = StandardTestDispatcher()
  private lateinit var webSocket: SignalWebSocket.AuthenticatedWebSocket

  @Before
  fun setUp() {
    SignalDispatchers.setDispatcherProvider(
      object : SignalDispatchers.DispatcherProvider {
        override val main: CoroutineDispatcher = testDispatcher
        override val io: CoroutineDispatcher = testDispatcher
        override val default: CoroutineDispatcher = testDispatcher
        override val unconfined: CoroutineDispatcher = testDispatcher
      }
    )

    val factory = WebSocketFactory {
      newConnection().also { connections += it }
    }
    webSocket = SignalWebSocket.AuthenticatedWebSocket(factory, { true }, { }, 60_000)
  }

  @After
  fun tearDown() {
    SignalDispatchers.setDispatcherProvider()
  }

  @Test
  fun `readMessageBatch fails without opening a connection when none exists`() {
    assertFailure { webSocket.readMessageBatch(1000, 30) { } }.isInstanceOf(IOException::class)

    assertThat(connections).hasSize(0)
  }

  @Test
  fun `readMessageBatch does not replace a connection that died mid batch`() {
    webSocket.connect()
    val connection = connections.single()
    every { connection.readRequest(any()) } returns envelopeRequest(id = 1)
    every { connection.readRequestIfAvailable() } answers {
      every { connection.isDead() } returns true
      Optional.of(envelopeRequest(id = 2))
    } andThen Optional.of(queueEmptyRequest())

    val batch = mutableListOf<EnvelopeResponse>()
    webSocket.readMessageBatch(1000, 30) { batch += it }

    assertThat(connections).hasSize(1)
    assertThat(batch).hasSize(2)
  }

  @Test
  fun `sendAck responds on the delivering connection`() {
    webSocket.connect()
    val connection = connections.single()
    every { connection.readRequest(any()) } returns envelopeRequest(id = 7)
    every { connection.readRequestIfAvailable() } returns Optional.of(queueEmptyRequest())

    val batch = mutableListOf<EnvelopeResponse>()
    webSocket.readMessageBatch(1000, 30) { batch += it }

    val response = slot<WebSocketResponseMessage>()
    every { connection.sendResponse(capture(response)) } returns Unit
    webSocket.sendAck(batch.single())

    assertThat(response.captured.id).isEqualTo(7L)
  }

  @Test
  fun `sendAck throws instead of acking on a replacement connection`() {
    webSocket.connect()
    val connection = connections.single()
    every { connection.readRequest(any()) } returns envelopeRequest(id = 7)
    every { connection.readRequestIfAvailable() } returns Optional.of(queueEmptyRequest())

    val batch = mutableListOf<EnvelopeResponse>()
    webSocket.readMessageBatch(1000, 30) { batch += it }

    webSocket.forceNewWebSocket()
    webSocket.connect()
    assertThat(connections).hasSize(2)

    assertFailure { webSocket.sendAck(batch.single()) }.isInstanceOf(IOException::class)
    verify(exactly = 0) { connection.sendResponse(any()) }
    verify(exactly = 0) { connections[1].sendResponse(any()) }
  }

  @Test
  fun `sendAck throws and does not reconnect when the delivering connection is dead`() {
    webSocket.connect()
    val connection = connections.single()
    every { connection.readRequest(any()) } returns envelopeRequest(id = 1)
    every { connection.readRequestIfAvailable() } returns Optional.of(queueEmptyRequest())

    val batch = mutableListOf<EnvelopeResponse>()
    webSocket.readMessageBatch(1000, 30) { batch += it }
    every { connection.isDead() } returns true

    assertFailure { webSocket.sendAck(batch.single()) }.isInstanceOf(IOException::class)

    assertThat(connections).hasSize(1)
    verify(exactly = 0) { connection.sendResponse(any()) }
  }

  @Test
  fun `new connection waits for the previous one to finish closing`() {
    webSocket.connect()
    val first = connections.single()

    webSocket.disconnect()
    webSocket.connect()

    assertThat(connections).hasSize(2)
    verify(exactly = 1) { first.awaitClosed(any()) }
  }

  @Test
  fun `registering a keep alive token without connecting does not open a connection`() {
    webSocket.registerKeepAliveToken("test", connect = false)
    testDispatcher.scheduler.advanceUntilIdle()

    assertThat(connections).hasSize(0)
    assertThat(webSocket.hasKeepAliveTokens()).isTrue()
  }

  @Test
  fun `registering a keep alive token connects in the background`() {
    webSocket.registerKeepAliveToken("test")
    testDispatcher.scheduler.advanceUntilIdle()

    assertThat(connections).hasSize(1)
  }

  @Test
  fun `scheduled disconnect waits until the queue is drained`() {
    val shortTimeoutWebSocket = SignalWebSocket.AuthenticatedWebSocket(WebSocketFactory { newConnection().also { connections += it } }, { true }, { }, 50)
    shortTimeoutWebSocket.connect()
    val connection = connections.single()

    advanceSeconds(10)
    verify(exactly = 0) { connection.shutdown() }

    every { connection.readRequest(any()) } returns queueEmptyRequest()
    shortTimeoutWebSocket.readMessageBatch(1000, 30) { }

    advanceSeconds(2)
    verify(exactly = 1) { connection.shutdown() }
  }

  @Test
  fun `scheduled disconnect waits for the batch in progress to be acked`() {
    val shortTimeoutWebSocket = SignalWebSocket.AuthenticatedWebSocket(WebSocketFactory { newConnection().also { connections += it } }, { true }, { }, 50)
    shortTimeoutWebSocket.connect()
    val connection = connections.single()
    every { connection.readRequest(any()) } returns envelopeRequest(id = 1)
    every { connection.readRequestIfAvailable() } returns Optional.of(queueEmptyRequest())

    shortTimeoutWebSocket.readMessageBatch(1000, 30) {
      advanceSeconds(10)
      verify(exactly = 0) { connection.shutdown() }
    }

    advanceSeconds(2)
    verify(exactly = 1) { connection.shutdown() }
  }

  @Test
  fun `runCatchingWithChatConnection restarts the scheduled disconnect`() {
    val response = CompletableFuture<RequestResult<Unit, Nothing>>().apply { complete(RequestResult.Success(Unit)) }

    assertRestartsScheduledDisconnect(chatConnectionResult = response) { it.runCatchingWithChatConnection<Unit, Nothing> { response } }
  }

  @Test
  fun `withChatConnection restarts the scheduled disconnect`() {
    assertRestartsScheduledDisconnect(chatConnectionResult = Unit) { it.withChatConnection { } }
  }

  private fun assertRestartsScheduledDisconnect(chatConnectionResult: Any, request: suspend (SignalWebSocket.UnauthenticatedWebSocket) -> Unit) {
    val unauthWebSocket = SignalWebSocket.UnauthenticatedWebSocket(WebSocketFactory { newConnection().also { connections += it } }, { true }, { }, 60_000)
    unauthWebSocket.connect()
    val connection = connections.single()
    coEvery { connection.runWithChatConnection<Any>(any()) } returns chatConnectionResult

    advanceSeconds(40)
    runBlocking { request(unauthWebSocket) }

    advanceSeconds(40)
    verify(exactly = 0) { connection.shutdown() }

    advanceSeconds(30)
    verify(exactly = 1) { connection.shutdown() }
  }

  private fun advanceSeconds(seconds: Long) {
    testDispatcher.scheduler.advanceTimeBy(seconds * 1000)
    testDispatcher.scheduler.runCurrent()
  }

  private fun newConnection(): WebSocketConnection {
    return mockk(relaxed = true) {
      every { name } returns "test"
      every { isDead() } returns false
      every { connect() } returns Observable.never()
    }
  }

  private fun envelopeRequest(id: Long): WebSocketRequestMessage {
    return WebSocketRequestMessage(
      verb = "PUT",
      path = "/api/v1/message",
      id = id,
      body = Envelope(clientTimestamp = id).encode().toByteString()
    )
  }

  private fun queueEmptyRequest(): WebSocketRequestMessage {
    return WebSocketRequestMessage(verb = "PUT", path = "/api/v1/queue/empty", id = 100)
  }
}
