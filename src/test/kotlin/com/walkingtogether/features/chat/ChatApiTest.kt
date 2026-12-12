package com.walkingtogether.features.chat

import com.walkingtogether.features.array
import com.walkingtogether.features.bearer
import com.walkingtogether.features.bool
import com.walkingtogether.features.chat.models.SendChatMessageRequest
import com.walkingtogether.features.domainJwtService
import com.walkingtogether.features.installDomainApp
import com.walkingtogether.features.jsonOf
import com.walkingtogether.features.number
import com.walkingtogether.features.participants.InMemoryParticipantRepository
import com.walkingtogether.features.routes.InMemoryRouteRepository
import com.walkingtogether.features.text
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChatApiTest {

    private val jwtService = domainJwtService()
    private val aliceToken = jwtService.generateToken(1L)
    private val bobToken = jwtService.generateToken(2L)
    private val carolToken = jwtService.generateToken(3L)

    private val usernames = mapOf(1L to "alice", 2L to "bob", 3L to "carol")
    private val routeRepository = InMemoryRouteRepository(usernames = usernames)
    private val walkRepository = InMemoryWalkRepository()
    private val participantRepository = InMemoryParticipantRepository(routeRepository, usernames)
    private val chatRepository = InMemoryChatRepository(routeRepository, participantRepository, usernames)

    private fun ApplicationTestBuilder.installApp() = installDomainApp(
        jwtService,
        routeRepository,
        walkRepository,
        participantRepository,
        chatRepository = chatRepository,
    )

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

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

    private suspend fun HttpClient.messages(
        routeId: Long,
        query: String = "",
        token: String = bobToken,
    ): HttpResponse = get("/api/v1/routes/$routeId/messages$query") { bearer(token) }

    private suspend fun HttpClient.deleteMessage(
        routeId: Long,
        messageId: Long,
        token: String,
    ): HttpResponse = delete("/api/v1/routes/$routeId/messages/$messageId") { bearer(token) }

    private suspend fun HttpResponse.messageId(): Long = jsonOf(bodyAsText()).number("id")

    // -----------------------------------------------------------------------
    // Send / list
    // -----------------------------------------------------------------------

    @Test
    fun `owner sends a message and sender name is resolved`() = testApplication {
        installApp()
        val routeId = client.createRoute()

        val response = client.sendMessage(routeId, "Привет, маршрут!", aliceToken)

        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        val json = jsonOf(response.bodyAsText())
        assertTrue(json.number("id") > 0)
        assertEquals(routeId, json.number("routeId"))
        assertEquals(1L, json.number("senderId"))
        assertEquals("alice", json.text("senderName"))
        assertEquals("Привет, маршрут!", json.text("message"))
        assertTrue(json.text("createdAt").isNotEmpty())
    }

    @Test
    fun `participants list messages in ascending id order with sender names`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)

        client.sendMessage(routeId, "first", aliceToken)
        client.sendMessage(routeId, "second", bobToken)
        val third = client.sendMessage(routeId, "third", aliceToken)

        val response = client.messages(routeId)
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        val json = jsonOf(response.bodyAsText())
        val items = json.array("items")
        assertEquals(3, items.size)
        assertEquals(listOf("first", "second", "third"), items.map { it.jsonObject.text("message") })
        assertEquals(listOf("alice", "bob", "alice"), items.map { it.jsonObject.text("senderName") })

        val ids = items.map { it.jsonObject.number("id") }
        assertEquals(ids.sorted(), ids)
        assertEquals(third.messageId(), ids.last())
        assertEquals(false, json.bool("hasMore"))
    }

    @Test
    fun `afterId, limit and hasMore support polling pages`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)

        val first = client.sendMessage(routeId, "one", aliceToken).messageId()
        val second = client.sendMessage(routeId, "two", bobToken).messageId()
        val third = client.sendMessage(routeId, "three", aliceToken).messageId()

        val afterFirst = jsonOf(client.messages(routeId, "?afterId=$first").bodyAsText())
        assertEquals(listOf("two", "three"), afterFirst.array("items").map { it.jsonObject.text("message") })

        val fromStart = jsonOf(client.messages(routeId, "?afterId=0").bodyAsText())
        assertEquals(3, fromStart.array("items").size)

        val afterLast = jsonOf(client.messages(routeId, "?afterId=$third").bodyAsText())
        assertEquals(0, afterLast.array("items").size)
        assertEquals(false, afterLast.bool("hasMore"))

        val firstPage = jsonOf(client.messages(routeId, "?limit=2").bodyAsText())
        assertEquals(2, firstPage.array("items").size)
        assertEquals(true, firstPage.bool("hasMore"))

        val secondPage = jsonOf(client.messages(routeId, "?afterId=$second&limit=2").bodyAsText())
        assertEquals(1, secondPage.array("items").size)
        assertEquals(false, secondPage.bool("hasMore"))
    }

    @Test
    fun `repeated clientId returns 200 with the same message and no duplicate`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)
        val clientId = "11111111-1111-1111-1111-111111111111"

        val first = client.sendMessage(routeId, "offline once", bobToken, clientId)
        val replay = client.sendMessage(routeId, "offline once", bobToken, clientId)

        assertEquals(HttpStatusCode.Created, first.status, first.bodyAsText())
        assertEquals(HttpStatusCode.OK, replay.status, replay.bodyAsText())
        assertEquals(first.messageId(), replay.messageId())
        assertEquals(clientId, jsonOf(replay.bodyAsText()).text("clientId"))
        assertEquals(1, chatRepository.storedCount(routeId))
    }

    @Test
    fun `foreign clientId is a 409 conflict`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)
        val clientId = "22222222-2222-2222-2222-222222222222"

        assertEquals(
            HttpStatusCode.Created,
            client.sendMessage(routeId, "bob message", bobToken, clientId).status,
        )
        val conflict = client.sendMessage(routeId, "alice message", aliceToken, clientId)

        assertEquals(HttpStatusCode.Conflict, conflict.status, conflict.bodyAsText())
        assertEquals("client_id_conflict", jsonOf(conflict.bodyAsText()).text("error"))

        // Same sender on a different route must not silently reuse the key either.
        val otherRouteId = client.createRoute()
        client.join(otherRouteId, bobToken)
        val otherRoute = client.sendMessage(otherRouteId, "bob message", bobToken, clientId)
        assertEquals(HttpStatusCode.Conflict, otherRoute.status, otherRoute.bodyAsText())

        assertEquals(1, chatRepository.storedCount(routeId))
    }

    // -----------------------------------------------------------------------
    // Access control
    // -----------------------------------------------------------------------

    @Test
    fun `non participant cannot read or send messages`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)
        assertEquals(HttpStatusCode.Created, client.sendMessage(routeId, "members only", bobToken).status)

        val read = client.messages(routeId, token = carolToken)
        assertEquals(HttpStatusCode.Forbidden, read.status, read.bodyAsText())
        assertEquals("forbidden", jsonOf(read.bodyAsText()).text("error"))

        val send = client.sendMessage(routeId, "intruder", carolToken)
        assertEquals(HttpStatusCode.Forbidden, send.status, send.bodyAsText())
        assertEquals(1, chatRepository.storedCount(routeId))
    }

    @Test
    fun `route owner has access without joining`() = testApplication {
        installApp()
        val routeId = client.createRoute()

        val empty = client.messages(routeId, token = aliceToken)
        assertEquals(HttpStatusCode.OK, empty.status, empty.bodyAsText())
        assertEquals(0, jsonOf(empty.bodyAsText()).array("items").size)

        val send = client.sendMessage(routeId, "owner here", aliceToken)
        assertEquals(HttpStatusCode.Created, send.status, send.bodyAsText())
        assertEquals(1, jsonOf(client.messages(routeId, token = aliceToken).bodyAsText()).array("items").size)
    }

    // -----------------------------------------------------------------------
    // Delete
    // -----------------------------------------------------------------------

    @Test
    fun `sender soft deletes own message and cannot replay the deleted clientId`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)
        val clientId = "33333333-3333-3333-3333-333333333333"
        val messageId = client.sendMessage(routeId, "to be deleted", bobToken, clientId).messageId()

        val deleted = client.deleteMessage(routeId, messageId, bobToken)
        assertEquals(HttpStatusCode.NoContent, deleted.status, deleted.bodyAsText())
        assertEquals(0, jsonOf(client.messages(routeId).bodyAsText()).array("items").size)

        val replay = client.sendMessage(routeId, "to be deleted", bobToken, clientId)
        assertEquals(HttpStatusCode.Conflict, replay.status, replay.bodyAsText())
        assertEquals("client_id_conflict", jsonOf(replay.bodyAsText()).text("error"))

        assertEquals(HttpStatusCode.NotFound, client.deleteMessage(routeId, messageId, bobToken).status)
    }

    @Test
    fun `route owner can delete a participant message`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)
        val messageId = client.sendMessage(routeId, "delete me", bobToken).messageId()

        val deleted = client.deleteMessage(routeId, messageId, aliceToken)

        assertEquals(HttpStatusCode.NoContent, deleted.status, deleted.bodyAsText())
        assertEquals(0, jsonOf(client.messages(routeId, token = bobToken).bodyAsText()).array("items").size)
    }

    @Test
    fun `sender can delete own message after leaving the route`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)
        val messageId = client.sendMessage(routeId, "left but still mine", bobToken).messageId()

        assertEquals(
            HttpStatusCode.OK,
            client.delete("/api/v1/routes/$routeId/join") { bearer(bobToken) }.status,
        )
        // Reading requires membership, but the sender may still remove their own message.
        assertEquals(HttpStatusCode.Forbidden, client.messages(routeId, token = bobToken).status)
        assertEquals(HttpStatusCode.NoContent, client.deleteMessage(routeId, messageId, bobToken).status)
        assertEquals(0, jsonOf(client.messages(routeId, token = aliceToken).bodyAsText()).array("items").size)
    }

    @Test
    fun `stranger cannot delete someone else's message`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)
        val messageId = client.sendMessage(routeId, "bob message", bobToken).messageId()

        val deleted = client.deleteMessage(routeId, messageId, carolToken)

        assertEquals(HttpStatusCode.Forbidden, deleted.status, deleted.bodyAsText())
        assertEquals(1, jsonOf(client.messages(routeId).bodyAsText()).array("items").size)
    }

    // -----------------------------------------------------------------------
    // Errors / validation
    // -----------------------------------------------------------------------

    @Test
    fun `unknown deleted routes and foreign messages are 404`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        val otherRouteId = client.createRoute()
        client.join(routeId, bobToken)
        client.join(otherRouteId, bobToken)
        val messageId = client.sendMessage(routeId, "route one", bobToken).messageId()

        assertEquals(HttpStatusCode.NotFound, client.messages(999_999).status)
        assertEquals(HttpStatusCode.NotFound, client.sendMessage(999_999, "nope", bobToken).status)
        assertEquals(HttpStatusCode.NotFound, client.deleteMessage(routeId, 999_999, bobToken).status)
        // The message exists, but not in the route from the path.
        assertEquals(HttpStatusCode.NotFound, client.deleteMessage(otherRouteId, messageId, bobToken).status)

        client.delete("/api/v1/routes/$routeId") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NotFound, client.messages(routeId, token = bobToken).status)
    }

    @Test
    fun `message length and clientId are validated`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)

        val blank = client.sendMessage(routeId, "   ", bobToken)
        assertEquals(HttpStatusCode.BadRequest, blank.status, blank.bodyAsText())
        assertEquals("validation_error", jsonOf(blank.bodyAsText()).text("error"))

        val tooLong = client.sendMessage(routeId, "x".repeat(2001), bobToken)
        assertEquals(HttpStatusCode.BadRequest, tooLong.status, tooLong.bodyAsText())

        val malformedClientId = client.sendMessage(routeId, "hi", bobToken, clientId = "not-a-uuid")
        assertEquals(HttpStatusCode.BadRequest, malformedClientId.status, malformedClientId.bodyAsText())

        // Exactly the maximum length is accepted and stored trimmed.
        val atLimit = client.sendMessage(routeId, "  " + "y".repeat(2000) + "  ", bobToken)
        assertEquals(HttpStatusCode.Created, atLimit.status, atLimit.bodyAsText())
        assertEquals(2000, jsonOf(atLimit.bodyAsText()).text("message").length)
    }

    @Test
    fun `malformed pagination query is rejected with 400`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)

        assertEquals(HttpStatusCode.BadRequest, client.messages(routeId, "?afterId=abc").status)
        assertEquals(HttpStatusCode.BadRequest, client.messages(routeId, "?afterId=-1").status)
        assertEquals(HttpStatusCode.BadRequest, client.messages(routeId, "?limit=0").status)
        assertEquals(HttpStatusCode.BadRequest, client.messages(routeId, "?limit=101").status)
    }

    @Test
    fun `chat endpoints require jwt`() = testApplication {
        installApp()
        val routeId = client.createRoute()

        val list = client.get("/api/v1/routes/$routeId/messages")
        assertEquals(HttpStatusCode.Unauthorized, list.status)
        assertEquals("unauthorized", jsonOf(list.bodyAsText()).text("error"))

        val send = client.post("/api/v1/routes/$routeId/messages") {
            contentType(ContentType.Application.Json)
            setBody("""{"message":"anonymous"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, send.status)

        val delete = client.delete("/api/v1/routes/$routeId/messages/1")
        assertEquals(HttpStatusCode.Unauthorized, delete.status)
    }
}
