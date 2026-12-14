package com.walkingtogether.features.chat

import com.walkingtogether.features.chat.models.ChatMessageDto
import com.walkingtogether.features.chat.models.ChatSocketEvent
import com.walkingtogether.features.jsonOf
import com.walkingtogether.features.number
import com.walkingtogether.features.obj
import com.walkingtogether.features.text
import io.ktor.server.application.ApplicationCall
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketExtension
import io.ktor.websocket.readText
import io.ktor.utils.io.InternalAPI
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.runBlocking
import java.util.Collections
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChatHubTest {

    private val hub = ChatHub()

    @Test
    fun `broadcast reaches only sessions of the requested route`() = runBlocking {
        val first = FakeSession()
        val second = FakeSession()
        val otherRoute = FakeSession()
        hub.register(1L, first)
        hub.register(1L, second)
        hub.register(2L, otherRoute)

        hub.broadcast(1L, """{"type":"deleted","routeId":1,"messageId":42}""")

        assertEquals(1, first.sent.size)
        assertEquals(1, second.sent.size)
        assertEquals(0, otherRoute.sent.size)
        val json = jsonOf(first.sent.single().text())
        assertEquals("deleted", json.text("type"))
        assertEquals(1L, json.number("routeId"))
        assertEquals(42L, json.number("messageId"))
        assertEquals(2, hub.sessionCount(1L))
        assertEquals(3, hub.totalSessionCount())
    }

    @Test
    fun `message event has the documented json shape`() = runBlocking {
        val session = FakeSession()
        hub.register(5L, session)

        hub.broadcast(
            5L,
            ChatSocketEvent.NewMessage(
                ChatMessageDto(
                    id = 11L,
                    routeId = 5L,
                    senderId = 2L,
                    senderName = "bob",
                    message = "Привет",
                    clientId = "11111111-1111-1111-1111-111111111111",
                    createdAt = "2026-01-01T10:00:00Z",
                ),
            ),
        )

        val raw = session.sent.single().text()
        assertTrue(raw.startsWith("""{"type":"message","""), raw)
        val message = jsonOf(raw).obj("message")
        assertEquals(11L, message.number("id"))
        assertEquals(5L, message.number("routeId"))
        assertEquals(2L, message.number("senderId"))
        assertEquals("bob", message.text("senderName"))
        assertEquals("Привет", message.text("message"))
        assertEquals("11111111-1111-1111-1111-111111111111", message.text("clientId"))
        assertEquals("2026-01-01T10:00:00Z", message.text("createdAt"))
    }

    @Test
    fun `deleted event has the documented json shape`() = runBlocking {
        val session = FakeSession()
        hub.register(5L, session)

        hub.broadcast(5L, ChatSocketEvent.MessageDeleted(routeId = 5L, messageId = 11L))

        assertEquals("""{"type":"deleted","routeId":5,"messageId":11}""", session.sent.single().text())
    }

    @Test
    fun `unregister removes the session and drops the empty route entry`() = runBlocking {
        val first = FakeSession()
        val second = FakeSession()
        hub.register(1L, first)
        hub.register(1L, second)

        hub.unregister(1L, first)

        assertFalse(hub.isRegistered(1L, first))
        assertTrue(hub.isRegistered(1L, second))
        assertEquals(1, hub.sessionCount(1L))

        hub.unregister(1L, second)
        assertEquals(0, hub.sessionCount(1L))
        assertEquals(0, hub.totalSessionCount())

        // Unknown route/session ids are a no-op, never a crash.
        hub.unregister(99L, first)
        hub.unregister(1L, second)
    }

    @Test
    fun `broadcast drops sessions whose send fails`() = runBlocking {
        val dead = FakeSession(failOnSend = true)
        val live = FakeSession()
        hub.register(7L, dead)
        hub.register(7L, live)

        hub.broadcast(7L, """{"type":"message"}""")

        assertFalse(hub.isRegistered(7L, dead))
        assertTrue(hub.isRegistered(7L, live))
        assertEquals(1, live.sent.size)

        // The remaining session still receives later broadcasts.
        hub.broadcast(7L, """{"type":"message"}""")
        assertEquals(2, live.sent.size)
    }

    @Test
    fun `broadcast to a route without sessions is a no-op`() = runBlocking {
        hub.broadcast(123L, """{"type":"message"}""")
        assertEquals(0, hub.totalSessionCount())
    }

    @Test
    fun `registering the same session twice keeps a single subscription`() = runBlocking {
        val session = FakeSession()
        hub.register(3L, session)
        hub.register(3L, session)

        hub.broadcast(3L, """{"type":"message"}""")

        assertEquals(1, hub.sessionCount(3L))
        assertEquals(1, session.sent.size)
    }

    /**
     * Minimal [DefaultWebSocketServerSession] double: the hub only calls `send`,
     * so the transport/application-call members are never exercised.
     */
    @OptIn(InternalAPI::class)
    @Suppress("OVERRIDE_DEPRECATION")
    private class FakeSession(
        private val failOnSend: Boolean = false,
    ) : DefaultWebSocketServerSession {

        val sent: MutableList<Frame> = Collections.synchronizedList(mutableListOf())

        override val call: ApplicationCall
            get() = error("ApplicationCall is not used by ChatHub")

        override var masking: Boolean = false
        override var maxFrameSize: Long = Long.MAX_VALUE
        override var pingIntervalMillis: Long = 0L
        override var timeoutMillis: Long = 0L

        override val closeReason: Deferred<CloseReason> = CompletableDeferred()
        override val incoming: ReceiveChannel<Frame> = Channel(Channel.UNLIMITED)
        override val outgoing: SendChannel<Frame> = Channel(Channel.UNLIMITED)
        override val extensions: List<WebSocketExtension<*>> = emptyList()
        override val coroutineContext: CoroutineContext = Job()

        override suspend fun send(frame: Frame) {
            if (failOnSend) error("session is dead")
            sent += frame
        }

        override suspend fun flush() = Unit

        override fun terminate() = Unit

        override fun start(negotiatedExtensions: List<WebSocketExtension<*>>) = Unit
    }
}

/** Text payload of a sent frame; the hub only ever sends [Frame.Text]. */
private fun Frame.text(): String = (this as Frame.Text).readText()
