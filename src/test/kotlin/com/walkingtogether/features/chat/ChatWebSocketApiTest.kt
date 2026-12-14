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

class ChatWebSocketApiTest {

    private val jwtService = domainJwtService()
    private val aliceToken = jwtService.generateToken(1L)
    private val bobToken = jwtService.generateToken(2L)
    private val carolToken = jwtService.generateToken(3L)

    private val usernames = mapOf(1L to "alice", 2L to "bob", 3L to "carol")
    private val routeRepository = InMemoryRouteRepository(usernames = usernames)
    private val walkRepository = InMemoryWalkRepository()
    private val participantRepository = InMemoryParticipantRepository(routeRepository, usernames)
    private val chatRepository = InMemoryChatRepository(routeRepository, participantRepository, usernames)
    private val chatHub = ChatHub()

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
        token: String = bobToken,
        clientId: String? = null,
    ): HttpResponse = post("/api/v1/routes/$routeId/messages") {
        bearer(token)
        contentType(ContentType.Application.Json)
        setBody(
            Json.encodeToString(
                SendChatMessageRequest.serializer(),
                SendChatMessageRequest(clientId = clientId, message = message),
            ),
        )
    }

    private suspend fun HttpClient.deleteMessage(
        routeId: Long,
        messageId: Long,
        token: String,
    ): HttpResponse = delete("/api/v1/routes/$routeId/messages/$messageId") { bearer(token) }

    /** Opens the chat socket using the `Authorization` header. */
    private suspend fun HttpClient.openChatSocket(routeId: Long, token: String) =
        webSocketSession {
            url("/api/v1/routes/$routeId/chat/ws")
            bearer(token)
        }

    /** Opens the chat socket using the `?token=` fallback (no auth header). */
    private suspend fun HttpClient.openChatSocketWithQueryToken(routeId: Long, token: String) =
        webSocketSession {
            url("/api/v1/routes/$routeId/chat/ws?token=$token")
        }

    private fun Frame.textPayload(): String = (this as Frame.Text).readText()

    private suspend fun awaitNoSessions(routeId: Long) {
        withTimeout(5.seconds) {
            while (chatHub.sessionCount(routeId) > 0) delay(10)
        }
    }

    /**
     * The client sees `101 Switching Protocols` slightly before the server handler
     * runs `ChatHub.register`; tests that POST immediately must wait for the
     * subscription, otherwise the broadcast can race the registration.
     */
    private suspend fun awaitSessions(routeId: Long, expected: Int = 1) {
        withTimeout(5.seconds) {
            while (chatHub.sessionCount(routeId) < expected) delay(10)
        }
    }

    // -----------------------------------------------------------------------
    // Broadcasts
    // -----------------------------------------------------------------------

    @Test
    fun `header-authenticated socket receives a message created over rest`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)

        val session = webSocketClient().openChatSocket(routeId, bobToken)
        awaitSessions(routeId)
        try {
            val created = client.sendMessage(routeId, "Привет из REST", aliceToken)
            assertEquals(HttpStatusCode.Created, created.status, created.bodyAsText())

            val json = jsonOf(withTimeout(5.seconds) { session.incoming.receive() }.textPayload())
            assertEquals("message", json.text("type"))
            val message = json.obj("message")
            assertEquals(routeId, message.number("routeId"))
            assertEquals(1L, message.number("senderId"))
            assertEquals("alice", message.text("senderName"))
            assertEquals("Привет из REST", message.text("message"))
            assertTrue(message.number("id") > 0)
        } finally {
            session.close()
        }
        awaitNoSessions(routeId)
    }

    @Test
    fun `query token opens the socket and receives broadcasts`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)

        val session = webSocketClient().openChatSocketWithQueryToken(routeId, bobToken)
        awaitSessions(routeId)
        try {
            client.sendMessage(routeId, "query auth", aliceToken)
            val json = jsonOf(withTimeout(5.seconds) { session.incoming.receive() }.textPayload())
            assertEquals("message", json.text("type"))
            assertEquals("query auth", json.obj("message").text("message"))
        } finally {
            session.close()
        }
        awaitNoSessions(routeId)
    }

    @Test
    fun `replayed clientId is not broadcast twice`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)
        val clientId = "44444444-4444-4444-4444-444444444444"

        val session = webSocketClient().openChatSocket(routeId, aliceToken)
        awaitSessions(routeId)
        try {
            val first = client.sendMessage(routeId, "one event", bobToken, clientId)
            assertEquals(HttpStatusCode.Created, first.status, first.bodyAsText())
            assertEquals(
                "one event",
                jsonOf(withTimeout(5.seconds) { session.incoming.receive() }.textPayload())
                    .obj("message")
                    .text("message"),
            )

            val replay = client.sendMessage(routeId, "one event", bobToken, clientId)
            assertEquals(HttpStatusCode.OK, replay.status, replay.bodyAsText())
            assertNull(withTimeoutOrNull(500) { session.incoming.receive() })
        } finally {
            session.close()
        }
        awaitNoSessions(routeId)
    }

    @Test
    fun `deleted message is broadcast to sockets`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)

        val session = webSocketClient().openChatSocket(routeId, aliceToken)
        awaitSessions(routeId)
        try {
            val created = client.sendMessage(routeId, "delete me", bobToken)
            val messageId = jsonOf(created.bodyAsText()).number("id")
            assertEquals(
                "message",
                jsonOf(withTimeout(5.seconds) { session.incoming.receive() }.textPayload()).text("type"),
            )

            assertEquals(HttpStatusCode.NoContent, client.deleteMessage(routeId, messageId, bobToken).status)

            val deleted = jsonOf(withTimeout(5.seconds) { session.incoming.receive() }.textPayload())
            assertEquals("deleted", deleted.text("type"))
            assertEquals(routeId, deleted.number("routeId"))
            assertEquals(messageId, deleted.number("messageId"))
        } finally {
            session.close()
        }
        awaitNoSessions(routeId)
    }

    @Test
    fun `only sockets of the same route receive the message`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        val otherRouteId = client.createRoute()
        client.join(routeId, bobToken)
        client.join(otherRouteId, bobToken)

        val otherSession = webSocketClient().openChatSocket(otherRouteId, bobToken)
        awaitSessions(otherRouteId)
        val session = webSocketClient().openChatSocket(routeId, bobToken)
        awaitSessions(routeId)
        try {
            client.sendMessage(routeId, "route one only", aliceToken)

            assertEquals(
                "route one only",
                jsonOf(withTimeout(5.seconds) { session.incoming.receive() }.textPayload())
                    .obj("message")
                    .text("message"),
            )
            assertNull(withTimeoutOrNull(500) { otherSession.incoming.receive() })
        } finally {
            session.close()
            otherSession.close()
        }
        awaitNoSessions(routeId)
        awaitNoSessions(otherRouteId)
    }

    // -----------------------------------------------------------------------
    // Handshake authorization
    // -----------------------------------------------------------------------

    /**
     * The Ktor test client reports any non-101 handshake response as a generic
     * `IllegalStateException` ("WebSocket connection failed"), so the HTTP status
     * itself is not exposed here. The assertions below prove the handshake was
     * rejected *before* a session was registered; the 401/403/404 mapping uses the
     * same [ChatService.ensureAccess] path covered by [ChatServiceAccessTest].
     */
    private suspend fun HttpClient.assertChatSocketRejected(routeId: Long, token: String? = null) {
        assertFailsWith<IllegalStateException> {
            withTimeout(5.seconds) {
                if (token == null) {
                    webSocketSession { url("/api/v1/routes/$routeId/chat/ws") }
                } else {
                    webSocketSession { url("/api/v1/routes/$routeId/chat/ws?token=$token") }
                }
            }
        }
        assertEquals(0, chatHub.totalSessionCount())
    }

    @Test
    fun `socket without a token is rejected`() = testApplication {
        installApp()
        val routeId = client.createRoute()

        webSocketClient().assertChatSocketRejected(routeId)
    }

    @Test
    fun `socket with an invalid token is rejected`() = testApplication {
        installApp()
        val routeId = client.createRoute()

        webSocketClient().assertChatSocketRejected(routeId, token = "not-a-jwt")
    }

    @Test
    fun `non participant cannot open the socket`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)

        webSocketClient().assertChatSocketRejected(routeId, token = carolToken)
    }

    @Test
    fun `unknown route socket is rejected`() = testApplication {
        installApp()

        webSocketClient().assertChatSocketRejected(999_999, token = aliceToken)
    }
}
