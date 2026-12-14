package com.walkingtogether.features.chat

import com.walkingtogether.features.array
import com.walkingtogether.features.bearer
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Chat read/unread API: `GET /api/v1/chat/unread` and `POST /api/v1/routes/{id}/read`.
 * The in-memory chat repository mirrors the SQL: read cursors never decrease and
 * unread counts ignore own and soft-deleted messages.
 */
class ChatReadApiTest {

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
        text: String,
        token: String,
    ): Long {
        val response = post("/api/v1/routes/$routeId/messages") {
            bearer(token)
            contentType(ContentType.Application.Json)
            setBody("""{"message":"$text"}""")
        }
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        return jsonOf(response.bodyAsText()).number("id")
    }

    private suspend fun HttpClient.deleteMessage(routeId: Long, messageId: Long, token: String) {
        val response = delete("/api/v1/routes/$routeId/messages/$messageId") { bearer(token) }
        assertEquals(HttpStatusCode.NoContent, response.status, response.bodyAsText())
    }

    private suspend fun HttpClient.markRead(
        routeId: Long,
        lastMessageId: Long?,
        token: String,
    ): HttpResponse = post("/api/v1/routes/$routeId/read") {
        bearer(token)
        contentType(ContentType.Application.Json)
        setBody(if (lastMessageId == null) "{}" else """{"lastMessageId":$lastMessageId}""")
    }

    private suspend fun HttpClient.unread(token: String): JsonObject {
        val response = get("/api/v1/chat/unread") { bearer(token) }
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        return jsonOf(response.bodyAsText())
    }

    private fun JsonObject.unreadCountOf(routeId: Long): Long {
        val item = array("items").map { it.jsonObject }.firstOrNull { it.number("routeId") == routeId }
        return item?.number("unreadCount") ?: 0L
    }

    // -----------------------------------------------------------------------
    // Unread counters
    // -----------------------------------------------------------------------

    @Test
    fun `unread counts exclude own deleted and foreign messages`() = testApplication {
        installApp()
        val sharedRoute = client.createRoute(aliceToken)
        client.join(sharedRoute, bobToken)

        client.sendMessage(sharedRoute, "alice one", aliceToken)
        client.sendMessage(sharedRoute, "bob one", bobToken)
        client.sendMessage(sharedRoute, "alice two", aliceToken)
        val deletedId = client.sendMessage(sharedRoute, "bob two", bobToken)
        client.deleteMessage(sharedRoute, deletedId, bobToken)

        // A route owned by Bob where only Bob writes: nothing unread for him.
        val bobOwnRoute = client.createRoute(bobToken)
        client.sendMessage(bobOwnRoute, "bob alone", bobToken)

        // A route where Bob is not a member: must never appear in his unread list.
        val aliceOnlyRoute = client.createRoute(aliceToken)
        client.sendMessage(aliceOnlyRoute, "alice alone", aliceToken)

        // A route where Carol only writes her own messages: the item is omitted.
        val carolRoute = client.createRoute(carolToken)
        client.sendMessage(carolRoute, "carol alone", carolToken)

        val bobUnread = client.unread(bobToken)
        assertEquals(1, bobUnread.array("items").size)
        assertEquals(sharedRoute, bobUnread.array("items")[0].jsonObject.number("routeId"))
        // Alice's two messages count; Bob's own (live or deleted) do not.
        assertEquals(2L, bobUnread.unreadCountOf(sharedRoute))
        assertEquals(2L, bobUnread.number("total"))

        val aliceUnread = client.unread(aliceToken)
        // Only Bob's live message is unread for Alice; her own and the deleted one are not.
        assertEquals(1, aliceUnread.array("items").size)
        assertEquals(sharedRoute, aliceUnread.array("items")[0].jsonObject.number("routeId"))
        assertEquals(1L, aliceUnread.unreadCountOf(sharedRoute))
        assertEquals(1L, aliceUnread.number("total"))

        val carolUnread = client.unread(carolToken)
        assertEquals(0, carolUnread.array("items").size)
        assertEquals(0L, carolUnread.number("total"))
    }

    @Test
    fun `unread totals sum across routes and ignore left or deleted routes`() = testApplication {
        installApp()
        val firstRoute = client.createRoute(aliceToken)
        client.join(firstRoute, bobToken)
        client.sendMessage(firstRoute, "first route", aliceToken)

        val secondRoute = client.createRoute(aliceToken)
        client.join(secondRoute, bobToken)
        client.sendMessage(secondRoute, "second route", aliceToken)
        client.sendMessage(secondRoute, "second route again", aliceToken)

        val before = client.unread(bobToken)
        assertEquals(2, before.array("items").size)
        assertEquals(firstRoute, before.array("items")[0].jsonObject.number("routeId"))
        assertEquals(secondRoute, before.array("items")[1].jsonObject.number("routeId"))
        assertEquals(3L, before.number("total"))

        // Leaving a route removes its unread counter from the list.
        val left = client.delete("/api/v1/routes/$firstRoute/join") { bearer(bobToken) }
        assertEquals(HttpStatusCode.OK, left.status, left.bodyAsText())
        val afterLeave = client.unread(bobToken)
        assertEquals(1, afterLeave.array("items").size)
        assertEquals(secondRoute, afterLeave.array("items")[0].jsonObject.number("routeId"))
        assertEquals(2L, afterLeave.number("total"))

        // Re-joining restores the counter, deleting the route removes it for good.
        client.join(firstRoute, bobToken)
        assertEquals(3L, client.unread(bobToken).number("total"))
        val deletedRoute = client.delete("/api/v1/routes/$firstRoute") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NoContent, deletedRoute.status, deletedRoute.bodyAsText())
        val afterDelete = client.unread(bobToken)
        assertEquals(2L, afterDelete.number("total"))
        assertEquals(1, afterDelete.array("items").size)
    }

    // -----------------------------------------------------------------------
    // Mark read
    // -----------------------------------------------------------------------

    @Test
    fun `mark read is idempotent and never decreases the cursor`() = testApplication {
        installApp()
        val routeId = client.createRoute(aliceToken)
        client.join(routeId, bobToken)

        val first = client.sendMessage(routeId, "one", aliceToken)
        client.sendMessage(routeId, "two", bobToken)
        val third = client.sendMessage(routeId, "three", aliceToken)
        assertEquals(2L, client.unread(bobToken).unreadCountOf(routeId))

        val marked = client.markRead(routeId, third, bobToken)
        assertEquals(HttpStatusCode.OK, marked.status, marked.bodyAsText())
        val markedJson = jsonOf(marked.bodyAsText())
        assertEquals(routeId, markedJson.number("routeId"))
        assertEquals(third, markedJson.number("lastReadId"))
        assertEquals(0L, client.unread(bobToken).number("total"))

        // Same request again: same cursor, still no unread.
        val repeated = client.markRead(routeId, third, bobToken)
        assertEquals(HttpStatusCode.OK, repeated.status, repeated.bodyAsText())
        assertEquals(third, jsonOf(repeated.bodyAsText()).number("lastReadId"))
        assertEquals(0L, client.unread(bobToken).number("total"))

        // A new message from Alice is unread again; a lower marker must not lower the cursor.
        val fourth = client.sendMessage(routeId, "four", aliceToken)
        assertEquals(1L, client.unread(bobToken).unreadCountOf(routeId))

        val lower = client.markRead(routeId, first, bobToken)
        assertEquals(HttpStatusCode.OK, lower.status, lower.bodyAsText())
        assertEquals(third, jsonOf(lower.bodyAsText()).number("lastReadId"))
        assertEquals(1L, client.unread(bobToken).unreadCountOf(routeId))

        val zero = client.markRead(routeId, 0, bobToken)
        assertEquals(HttpStatusCode.OK, zero.status, zero.bodyAsText())
        assertEquals(third, jsonOf(zero.bodyAsText()).number("lastReadId"))
        assertEquals(1L, client.unread(bobToken).unreadCountOf(routeId))

        // Marking the newest message clears the counter.
        val upToDate = client.markRead(routeId, fourth, bobToken)
        assertEquals(HttpStatusCode.OK, upToDate.status, upToDate.bodyAsText())
        assertEquals(fourth, jsonOf(upToDate.bodyAsText()).number("lastReadId"))
        assertEquals(0L, client.unread(bobToken).number("total"))
    }

    @Test
    fun `mark read with zero creates a marker that new messages advance`() = testApplication {
        installApp()
        val routeId = client.createRoute(aliceToken)
        client.join(routeId, bobToken)

        val zero = client.markRead(routeId, 0, bobToken)
        assertEquals(HttpStatusCode.OK, zero.status, zero.bodyAsText())
        assertEquals(0L, jsonOf(zero.bodyAsText()).number("lastReadId"))

        client.sendMessage(routeId, "after zero", aliceToken)
        assertEquals(1L, client.unread(bobToken).unreadCountOf(routeId))
    }

    // -----------------------------------------------------------------------
    // Access control / validation
    // -----------------------------------------------------------------------

    @Test
    fun `mark read allows owner and participant but rejects outsiders and bad input`() = testApplication {
        installApp()
        val routeId = client.createRoute(aliceToken)
        client.join(routeId, bobToken)
        val messageId = client.sendMessage(routeId, "hello", aliceToken)

        // Owner and participant are allowed.
        assertEquals(HttpStatusCode.OK, client.markRead(routeId, messageId, aliceToken).status)
        assertEquals(HttpStatusCode.OK, client.markRead(routeId, messageId, bobToken).status)

        val outsider = client.markRead(routeId, messageId, carolToken)
        assertEquals(HttpStatusCode.Forbidden, outsider.status, outsider.bodyAsText())
        assertEquals("forbidden", jsonOf(outsider.bodyAsText()).text("error"))

        val unknown = client.markRead(999_999, messageId, aliceToken)
        assertEquals(HttpStatusCode.NotFound, unknown.status, unknown.bodyAsText())

        val missing = client.markRead(routeId, null, bobToken)
        assertEquals(HttpStatusCode.BadRequest, missing.status, missing.bodyAsText())
        assertEquals("validation_error", jsonOf(missing.bodyAsText()).text("error"))

        val negative = client.markRead(routeId, -1, bobToken)
        assertEquals(HttpStatusCode.BadRequest, negative.status, negative.bodyAsText())

        val malformed = client.post("/api/v1/routes/$routeId/read") {
            bearer(bobToken)
            contentType(ContentType.Application.Json)
            setBody("""{"lastMessageId":"abc"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, malformed.status, malformed.bodyAsText())

        // The stored cursor was never affected by the rejected calls.
        val unread = client.unread(bobToken)
        assertEquals(0L, unread.number("total"))
    }

    @Test
    fun `read endpoints require jwt and deleted routes are not found`() = testApplication {
        installApp()
        val routeId = client.createRoute(aliceToken)
        client.join(routeId, bobToken)
        client.sendMessage(routeId, "unread", aliceToken)

        assertEquals(
            HttpStatusCode.Unauthorized,
            client.get("/api/v1/chat/unread").status,
        )
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.post("/api/v1/routes/$routeId/read") {
                contentType(ContentType.Application.Json)
                setBody("""{"lastMessageId":1}""")
            }.status,
        )

        val deletedRoute = client.delete("/api/v1/routes/$routeId") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NoContent, deletedRoute.status, deletedRoute.bodyAsText())
        assertEquals(HttpStatusCode.NotFound, client.markRead(routeId, 1, bobToken).status)
        val unread = client.unread(bobToken)
        assertEquals(0L, unread.number("total"))
        assertTrue(unread.array("items").isEmpty())
    }
}
