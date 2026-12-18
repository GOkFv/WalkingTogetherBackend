package com.walkingtogether.features.chat

import com.walkingtogether.features.bearer
import com.walkingtogether.features.chat.models.SendChatMessageRequest
import com.walkingtogether.features.domainJwtService
import com.walkingtogether.features.installDomainApp
import com.walkingtogether.features.jsonOf
import com.walkingtogether.features.number
import com.walkingtogether.features.participants.InMemoryParticipantRepository
import com.walkingtogether.features.push.FakePushSender
import com.walkingtogether.features.push.InMemoryPushTokenRepository
import com.walkingtogether.features.push.PushSendResult
import com.walkingtogether.features.routes.InMemoryRouteRepository
import com.walkingtogether.features.walks.InMemoryWalkRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * End-to-end chat -> RuStore push hook through the REST API, using an in-memory
 * token store and a recording [FakePushSender] (no real network).
 */
class ChatPushIntegrationTest {

    private val jwtService = domainJwtService()
    private val aliceToken = jwtService.generateToken(1L)
    private val bobToken = jwtService.generateToken(2L)

    private val usernames = mapOf(1L to "alice", 2L to "bob", 3L to "carol")
    private val routeRepository = InMemoryRouteRepository(usernames = usernames)
    private val walkRepository = InMemoryWalkRepository()
    private val participantRepository = InMemoryParticipantRepository(routeRepository, usernames)
    private val chatRepository = InMemoryChatRepository(routeRepository, participantRepository, usernames)
    private val pushTokenRepository = InMemoryPushTokenRepository()
    private val fakeSender = FakePushSender()

    private fun ApplicationTestBuilder.installApp() = installDomainApp(
        jwtService,
        routeRepository,
        walkRepository,
        participantRepository,
        chatRepository = chatRepository,
        pushTokenRepository = pushTokenRepository,
        pushSender = fakeSender,
    )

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

    @Test
    fun `new message pushes other route members but not sender, replay or delete`() = testApplication {
        installApp()
        pushTokenRepository.upsertToken(1L, "alice-device", "RUSTORE")
        pushTokenRepository.upsertToken(2L, "bob-device", "RUSTORE")
        pushTokenRepository.upsertToken(3L, "carol-device", "RUSTORE")

        val routeId = client.createRoute()
        client.join(routeId, bobToken)
        val joinPushes = fakeSender.awaitSent(1)
        assertEquals("alice-device", joinPushes.single().token)
        assertTrue(joinPushes.single().title.contains("Новый участник"))
        val clientId = "44444444-4444-4444-4444-444444444444"

        val created = client.sendMessage(routeId, "Привет", aliceToken, clientId)
        assertEquals(HttpStatusCode.Created, created.status, created.bodyAsText())

        val pushes = fakeSender.awaitSent(2)
        assertEquals(2, pushes.size)
        val bobPush = pushes.last()
        assertEquals("bob-device", bobPush.token)
        assertEquals("alice", bobPush.title)
        assertEquals("Прогулка: Привет", bobPush.body)

        // Idempotent replay (200) must not send a second push.
        val replay = client.sendMessage(routeId, "Привет", aliceToken, clientId)
        assertEquals(HttpStatusCode.OK, replay.status, replay.bodyAsText())
        delay(150)
        assertEquals(2, fakeSender.sent.size)

        // Deleting a message has no push at all.
        val messageId = jsonOf(created.bodyAsText()).number("id")
        val deleted = client.delete("/api/v1/routes/$routeId/messages/$messageId") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NoContent, deleted.status, deleted.bodyAsText())
        delay(150)
        assertEquals(2, fakeSender.sent.size)
    }

    @Test
    fun `invalid token returned while pushing chat is removed from push_tokens`() = testApplication {
        val sender = FakePushSender { PushSendResult.InvalidToken }
        installDomainApp(
            jwtService,
            routeRepository,
            walkRepository,
            participantRepository,
            chatRepository = chatRepository,
            pushTokenRepository = pushTokenRepository,
            pushSender = sender,
        )
        pushTokenRepository.upsertToken(2L, "stale-device", "RUSTORE")

        val routeId = client.createRoute()
        client.join(routeId, bobToken)
        val created = client.sendMessage(routeId, "Привет", aliceToken)
        assertEquals(HttpStatusCode.Created, created.status, created.bodyAsText())

        sender.awaitSent(1)
        withTimeout(5_000) {
            while (pushTokenRepository.ownerOf("stale-device") != null) delay(10)
        }

        val bobTokens = client.get("/api/v1/push/tokens") { bearer(bobToken) }
        assertEquals(HttpStatusCode.OK, bobTokens.status, bobTokens.bodyAsText())
        assertEquals(0, jsonOf(bobTokens.bodyAsText()).number("count"))
    }
}
