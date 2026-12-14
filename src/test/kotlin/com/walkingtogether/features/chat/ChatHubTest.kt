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

    // -----------------------------------------------------------------------
    // User-level fan-out (all routes of a user)
    // -----------------------------------------------------------------------

    @Test
    fun `user session receives events of allowed routes only`() = runBlocking {
        // bob (2) may read routes 1 and 3, nobody may read route 2, route 99 is unknown.
        val audienceByRoute = mapOf(1L to setOf(2L), 3L to setOf(2L))
        val userHub = ChatHub(routeAudience = { routeId -> audienceByRoute[routeId].orEmpty() })
        val bob = FakeSession()
        userHub.registerUser(2L, bob)

        userHub.broadcast(1L, """{"type":"deleted","routeId":1,"messageId":1}""")
        userHub.broadcast(2L, """{"type":"deleted","routeId":2,"messageId":2}""")
        userHub.broadcast(3L, """{"type":"deleted","routeId":3,"messageId":3}""")
        userHub.broadcast(99L, """{"type":"deleted","routeId":99,"messageId":99}""")

        assertEquals(2, bob.sent.size)
        assertEquals(listOf(1L, 3L), bob.sent.map { jsonOf(it.text()).number("routeId") })
        assertEquals(1, userHub.userSessionCount(2L))
        assertEquals(1, userHub.totalSessionCount())
    }

    @Test
    fun `route sessions and user sessions of the same route both receive the event`() = runBlocking {
        val userHub = ChatHub(routeAudience = { setOf(2L, 3L) })
        val routeSession = FakeSession()
        val bobSession = FakeSession()
        userHub.register(1L, routeSession)
        userHub.registerUser(2L, bobSession)

        userHub.broadcast(1L, """{"type":"deleted","routeId":1,"messageId":42}""")

        assertEquals("deleted", jsonOf(routeSession.sent.single().text()).text("type"))
        assertEquals("deleted", jsonOf(bobSession.sent.single().text()).text("type"))
        assertEquals(1, userHub.sessionCount(1L))
        assertEquals(1, userHub.userSessionCount(2L))
        assertEquals(2, userHub.totalSessionCount())
    }

    @Test
    fun `stranger user session gets nothing`() = runBlocking {
        val userHub = ChatHub(routeAudience = { setOf(1L, 2L) })
        val carol = FakeSession()
        userHub.registerUser(3L, carol)

        userHub.broadcast(1L, """{"type":"deleted","routeId":1,"messageId":1}""")

        assertEquals(0, carol.sent.size)
        assertTrue(userHub.isUserRegistered(3L, carol))
    }

    @Test
    fun `a socket registered for the route and the user is not sent the event twice`() = runBlocking {
        val userHub = ChatHub(routeAudience = { setOf(2L) })
        val session = FakeSession()
        userHub.register(1L, session)
        userHub.registerUser(2L, session)

        userHub.broadcast(1L, """{"type":"deleted","routeId":1,"messageId":7}""")

        assertEquals(1, session.sent.size)
    }

    @Test
    fun `each route event uses the current audience, not a cached one`() = runBlocking {
        var audience = setOf<Long>()
        val userHub = ChatHub(routeAudience = { audience })
        val bob = FakeSession()
        userHub.registerUser(2L, bob)

        // Before joining the route bob is not in the audience.
        userHub.broadcast(1L, """{"type":"deleted","routeId":1,"messageId":1}""")
        assertEquals(0, bob.sent.size)

        // Join happened: the very next broadcast reaches him without reconnecting.
        audience = setOf(1L, 2L)
        userHub.broadcast(1L, """{"type":"deleted","routeId":1,"messageId":2}""")
        assertEquals(1, bob.sent.size)

        // Leaving takes effect immediately as well.
        audience = setOf(1L)
        userHub.broadcast(1L, """{"type":"deleted","routeId":1,"messageId":3}""")
        assertEquals(1, bob.sent.size)
    }

    @Test
    fun `dead user session is dropped from the registry`() = runBlocking {
        val userHub = ChatHub(routeAudience = { setOf(2L) })
        val dead = FakeSession(failOnSend = true)
        val live = FakeSession()
        userHub.register(1L, dead)
        userHub.registerUser(2L, dead)
        userHub.registerUser(2L, live)

        userHub.broadcast(1L, """{"type":"message"}""")

        assertFalse(userHub.isUserRegistered(2L, dead))
        assertTrue(userHub.isUserRegistered(2L, live))
        assertEquals(1, live.sent.size)
        // The dead session was also removed from the per-route group it belonged to.
        assertFalse(userHub.isRegistered(1L, dead))
        assertEquals(0, userHub.sessionCount(1L))
    }

    @Test
    fun `unregisterUser removes only that session and drops the empty user entry`() = runBlocking {
        val userHub = ChatHub(routeAudience = { setOf(2L) })
        val first = FakeSession()
        val second = FakeSession()
        userHub.registerUser(2L, first)
        userHub.registerUser(2L, second)

        userHub.unregisterUser(2L, first)

        assertFalse(userHub.isUserRegistered(2L, first))
        assertTrue(userHub.isUserRegistered(2L, second))
        assertEquals(1, userHub.userSessionCount(2L))

        userHub.unregisterUser(2L, second)
        assertEquals(0, userHub.userSessionCount(2L))
        assertEquals(0, userHub.totalSessionCount())

        // Unknown user/session ids are a no-op, never a crash.
        userHub.unregisterUser(99L, first)
        userHub.unregisterUser(2L, second)
    }

    @Test
    fun `no audience query is made while nobody uses the user-level socket`() = runBlocking {
        var audienceCalls = 0
        val userHub = ChatHub(routeAudience = { audienceCalls++; emptySet() })
        userHub.register(1L, FakeSession())

        userHub.broadcast(1L, """{"type":"message"}""")

        assertEquals(0, audienceCalls)
    }

    @Test
    fun `dispatch fans out asynchronously and can be awaited`() = runBlocking {
        val userHub = ChatHub(routeAudience = { setOf(2L) })
        val bob = FakeSession()
        userHub.registerUser(2L, bob)

        userHub.dispatch(1L, ChatSocketEvent.MessageDeleted(routeId = 1L, messageId = 11L)).join()

        assertEquals("""{"type":"deleted","routeId":1,"messageId":11}""", bob.sent.single().text())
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
