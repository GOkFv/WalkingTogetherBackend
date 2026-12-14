package com.walkingtogether.features.chat

import com.walkingtogether.features.bearer
import com.walkingtogether.features.chat.models.SendChatMessageRequest
import com.walkingtogether.features.domainJwtService
import com.walkingtogether.features.installDomainApp
import com.walkingtogether.features.jsonOf
import com.walkingtogether.features.number
import com.walkingtogether.features.obj
import com.walkingtogether.features.participants.InMemoryParticipantRepository
import com.walkingtogether.features.routes.InMemoryRouteRepository
import com.walkingtogether.features.text
import com.walkingtogether.features.walks.InMemoryWalkRepository
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.delete
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Integration coverage for the user-level feed `GET /api/v1/chat/ws`: the socket
 * follows every route where the authenticated user is the owner or a participant,
 * unlike [ChatWebSocketApiTest] which pins one socket to one route.
 */
class ChatUserWebSocketApiTest {

    private val jwtService = domainJwtService()
    private val aliceToken = jwtService.generateToken(1L)
    private val bobToken = jwtService.generateToken(2L)
    private val carolToken = jwtService.generateToken(3L)

    private val usernames = mapOf(1L to "alice", 2L to "bob", 3L to "carol")
    private val routeRepository = InMemoryRouteRepository(usernames = usernames)
    private val walkRepository = InMemoryWalkRepository()
    private val participantRepository = InMemoryParticipantRepository(routeRepository, usernames)
    private val chatRepository = InMemoryChatRepository(routeRepository, participantRepository, usernames)

    // Mirrors the production wiring: the hub resolves the route audience (owner +
    // participants) through the repository at broadcast time.
    private val chatHub = ChatHub(routeAudience = chatRepository::routeAudience)

    private fun ApplicationTestBuilder.installApp() = installDomainApp(
        jwtService,
        routeRepository,
        walkRepository,
        participantRepository,
        chatRepository = chatRepository,
        chatHub = chatHub,
    )

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private fun ApplicationTestBuilder.webSocketClient(): HttpClient = createClient {
        install(WebSockets)
    }

    private suspend fun HttpClient.createRoute(token: String = aliceToken): Long {
        val response = post("/api/v1/routes") {
            bearer(token)
            contentType(ContentType.Application.Json)
            setBody("""{"title":"Прогулка"}""")
        }
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        return jsonOf(response.bodyAsText()).number("id")
    }

    private suspend fun HttpClient.join(routeId: Long, token: String) {
        val response = post("/api/v1/routes/$routeId/join") { bearer(token) }
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
    }

    private suspend fun HttpClient.sendMessage(
        routeId: Long,
        message: String,
        token: String,
    ): HttpResponse = post("/api/v1/routes/$routeId/messages") {
        bearer(token)
        contentType(ContentType.Application.Json)
        setBody(
            Json.encodeToString(
                SendChatMessageRequest.serializer(),
                SendChatMessageRequest(message = message),
            ),
        )
    }

    private suspend fun HttpClient.deleteMessage(
        routeId: Long,
        messageId: Long,
        token: String,
    ): HttpResponse = delete("/api/v1/routes/$routeId/messages/$messageId") { bearer(token) }

    /** Opens `GET /api/v1/chat/ws` using the `Authorization` header. */
    private suspend fun HttpClient.openUserSocket(token: String) = webSocketSession {
        url("/api/v1/chat/ws")
        bearer(token)
    }

    /** Opens `GET /api/v1/chat/ws` using the `?token=` fallback (no auth header). */
    private suspend fun HttpClient.openUserSocketWithQueryToken(token: String) = webSocketSession {
        url("/api/v1/chat/ws?token=$token")
    }

    private fun Frame.textPayload(): String = (this as Frame.Text).readText()

    /**
     * The client sees `101 Switching Protocols` slightly before the server handler
     * runs `ChatHub.registerUser`; tests that POST immediately must wait for the
     * subscription, otherwise the broadcast can race the registration.
     */
    private suspend fun awaitUserSessions(userId: Long, expected: Int = 1) {
        withTimeout(5.seconds) {
            while (chatHub.userSessionCount(userId) < expected) delay(10)
        }
    }

    private suspend fun awaitNoUserSessions(userId: Long) {
        withTimeout(5.seconds) {
            while (chatHub.userSessionCount(userId) > 0) delay(10)
        }
    }

    /** Receives one event and parses it; fails instead of hanging when none arrives. */
    private suspend fun DefaultClientWebSocketSession.nextEvent() =
        jsonOf(withTimeout(5.seconds) { incoming.receive() }.textPayload())

    // -----------------------------------------------------------------------
    // Fan-out across routes
    // -----------------------------------------------------------------------

    @Test
    fun `user socket receives messages from every joined route`() = testApplication {
        installApp()
        val firstRouteId = client.createRoute()
        val secondRouteId = client.createRoute()
        client.join(firstRouteId, bobToken)
        client.join(secondRouteId, bobToken)

        val session = webSocketClient().openUserSocket(bobToken)
        awaitUserSessions(2L)
        try {
            client.sendMessage(firstRouteId, "first route", aliceToken)
            val first = session.nextEvent()
            assertEquals("message", first.text("type"))
            assertEquals(firstRouteId, first.obj("message").number("routeId"))
            assertEquals("first route", first.obj("message").text("message"))
            assertTrue(first.obj("message").number("id") > 0)

            client.sendMessage(secondRouteId, "second route", aliceToken)
            val second = session.nextEvent()
            assertEquals("message", second.text("type"))
            assertEquals(secondRouteId, second.obj("message").number("routeId"))
            assertEquals("second route", second.obj("message").text("message"))
        } finally {
            session.close()
        }
        awaitNoUserSessions(2L)
    }

    @Test
    fun `route owner receives events without joining`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)

        val session = webSocketClient().openUserSocket(aliceToken)
        awaitUserSessions(1L)
        try {
            client.sendMessage(routeId, "owner sees this", bobToken)

            val event = session.nextEvent()
            assertEquals("message", event.text("type"))
            val message = event.obj("message")
            assertEquals(routeId, message.number("routeId"))
            assertEquals(2L, message.number("senderId"))
            assertEquals("bob", message.text("senderName"))
            assertEquals("owner sees this", message.text("message"))
        } finally {
            session.close()
        }
        awaitNoUserSessions(1L)
    }

    @Test
    fun `stranger user socket receives nothing`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)

        val session = webSocketClient().openUserSocket(carolToken)
        awaitUserSessions(3L)
        try {
            client.sendMessage(routeId, "not for carol", bobToken)

            assertNull(withTimeoutOrNull(700) { session.incoming.receive() })
        } finally {
            session.close()
        }
        awaitNoUserSessions(3L)
    }

    @Test
    fun `user socket opened before joining starts receiving after the join`() = testApplication {
        installApp()
        val routeId = client.createRoute()

        val session = webSocketClient().openUserSocket(bobToken)
        awaitUserSessions(2L)
        try {
            // No cached audience: the join happens while the socket is already open.
            client.join(routeId, bobToken)
            client.sendMessage(routeId, "after join", aliceToken)

            val event = session.nextEvent()
            assertEquals("message", event.text("type"))
            assertEquals(routeId, event.obj("message").number("routeId"))
        } finally {
            session.close()
        }
        awaitNoUserSessions(2L)
    }

    @Test
    fun `deleted event reaches the user socket`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)

        val session = webSocketClient().openUserSocket(bobToken)
        awaitUserSessions(2L)
        try {
            val created = client.sendMessage(routeId, "delete me", aliceToken)
            val messageId = jsonOf(created.bodyAsText()).number("id")
            assertEquals("message", session.nextEvent().text("type"))

            assertEquals(
                HttpStatusCode.NoContent,
                client.deleteMessage(routeId, messageId, aliceToken).status,
            )

            val deleted = session.nextEvent()
            assertEquals("deleted", deleted.text("type"))
            assertEquals(routeId, deleted.number("routeId"))
            assertEquals(messageId, deleted.number("messageId"))
        } finally {
            session.close()
        }
        awaitNoUserSessions(2L)
    }

    @Test
    fun `query token opens the user socket`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)

        val session = webSocketClient().openUserSocketWithQueryToken(bobToken)
        awaitUserSessions(2L)
        try {
            client.sendMessage(routeId, "query auth", aliceToken)

            val event = session.nextEvent()
            assertEquals("message", event.text("type"))
            assertEquals("query auth", event.obj("message").text("message"))
        } finally {
            session.close()
        }
        awaitNoUserSessions(2L)
    }

    // -----------------------------------------------------------------------
    // Handshake authorization
    // -----------------------------------------------------------------------

    /**
     * Any non-101 handshake surfaces as `IllegalStateException` in the Ktor test
     * client; the assertions prove the handshake was rejected before a session was
     * registered. The `401` mapping itself is covered by `ChatWebSocketAuthTest`.
     */
    private suspend fun HttpClient.assertUserSocketRejected(token: String? = null) {
        assertFailsWith<IllegalStateException> {
            withTimeout(5.seconds) {
                if (token == null) {
                    webSocketSession { url("/api/v1/chat/ws") }
                } else {
                    webSocketSession { url("/api/v1/chat/ws?token=$token") }
                }
            }
        }
        assertEquals(0, chatHub.totalSessionCount())
    }

    @Test
    fun `user socket without a token is rejected`() = testApplication {
        installApp()
        webSocketClient().assertUserSocketRejected()
    }

    @Test
    fun `user socket with an invalid token is rejected`() = testApplication {
        installApp()
        webSocketClient().assertUserSocketRejected(token = "not-a-jwt")
    }
}
