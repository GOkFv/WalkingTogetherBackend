package com.walkingtogether.features.participants

import com.walkingtogether.features.array
import com.walkingtogether.features.bearer
import com.walkingtogether.features.domainJwtService
import com.walkingtogether.features.installDomainApp
import com.walkingtogether.features.jsonOf
import com.walkingtogether.features.number
import com.walkingtogether.features.text
import com.walkingtogether.features.routes.InMemoryRouteRepository
import com.walkingtogether.features.walks.InMemoryWalkRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ParticipantApiTest {

    private val jwtService = domainJwtService()
    private val aliceToken = jwtService.generateToken(1L)
    private val bobToken = jwtService.generateToken(2L)

    private val usernames = mapOf(1L to "alice", 2L to "bob")
    private val routeRepository = InMemoryRouteRepository(usernames = usernames)
    private val walkRepository = InMemoryWalkRepository()
    private val participantRepository = InMemoryParticipantRepository(routeRepository, usernames)

    private fun ApplicationTestBuilder.installApp() =
        installDomainApp(jwtService, routeRepository, walkRepository, participantRepository)

    private suspend fun HttpClient.createRoute(
        maxParticipants: Int = 5,
        token: String = aliceToken,
    ): Long {
        val response = post("/api/v1/routes") {
            bearer(token)
            contentType(ContentType.Application.Json)
            setBody("""{"title":"Прогулка","maxParticipants":$maxParticipants}""")
        }
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        return jsonOf(response.bodyAsText()).number("id")
    }

    @Test
    fun `join returns 201 with participant, username and fresh counters`() = testApplication {
        installApp()
        val id = client.createRoute(maxParticipants = 5)

        val response = client.post("/api/v1/routes/$id/join") { bearer(bobToken) }

        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        val json = jsonOf(response.bodyAsText())
        assertEquals(id, json.number("routeId"))
        assertEquals(2L, json.number("userId"))
        assertEquals("bob", json.text("userName"))
        assertTrue(json.text("joinedAt").isNotEmpty())
        assertEquals(1L, json.number("currentParticipants"))
        assertEquals(5L, json.number("maxParticipants"))
    }

    @Test
    fun `repeated join is idempotent and returns 200`() = testApplication {
        installApp()
        val id = client.createRoute()

        val first = client.post("/api/v1/routes/$id/join") { bearer(bobToken) }
        val second = client.post("/api/v1/routes/$id/join") { bearer(bobToken) }

        assertEquals(HttpStatusCode.Created, first.status)
        assertEquals(HttpStatusCode.OK, second.status)
        val json = jsonOf(second.bodyAsText())
        assertEquals(1L, json.number("currentParticipants"))
        assertEquals(2L, json.number("userId"))

        val list = client.get("/api/v1/routes/$id/participants") { bearer(bobToken) }
        assertEquals(1L, jsonOf(list.bodyAsText()).number("total"))
    }

    @Test
    fun `second participant joins and both leave idempotently`() = testApplication {
        installApp()
        val id = client.createRoute()

        client.post("/api/v1/routes/$id/join") { bearer(aliceToken) }
        val bobJoin = client.post("/api/v1/routes/$id/join") { bearer(bobToken) }
        assertEquals(2L, jsonOf(bobJoin.bodyAsText()).number("currentParticipants"))
        assertTrue(participantRepository.isParticipant(id, 1L))
        assertTrue(participantRepository.isParticipant(id, 2L))

        val aliceLeave = client.delete("/api/v1/routes/$id/join") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, aliceLeave.status)
        assertEquals(1L, jsonOf(aliceLeave.bodyAsText()).number("currentParticipants"))

        val aliceLeaveAgain = client.delete("/api/v1/routes/$id/join") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, aliceLeaveAgain.status)
        assertEquals(1L, jsonOf(aliceLeaveAgain.bodyAsText()).number("currentParticipants"))

        val list = jsonOf(client.get("/api/v1/routes/$id/participants") { bearer(aliceToken) }.bodyAsText())
        assertEquals(1L, list.number("total"))
        assertEquals("bob", list.array("items")[0].jsonObject.text("userName"))
    }

    @Test
    fun `leave without a prior join is an idempotent 200`() = testApplication {
        installApp()
        val id = client.createRoute()
        client.post("/api/v1/routes/$id/join") { bearer(aliceToken) }

        val response = client.delete("/api/v1/routes/$id/join") { bearer(bobToken) }

        assertEquals(HttpStatusCode.OK, response.status)
        val json = jsonOf(response.bodyAsText())
        assertEquals(id, json.number("routeId"))
        assertEquals(2L, json.number("userId"))
        assertEquals(1L, json.number("currentParticipants"))
        assertTrue(participantRepository.isParticipant(id, 1L))
    }

    @Test
    fun `joining a re-freed slot keeps a single participant row`() = testApplication {
        installApp()
        val id = client.createRoute()

        client.post("/api/v1/routes/$id/join") { bearer(bobToken) }
        client.delete("/api/v1/routes/$id/join") { bearer(bobToken) }
        val rejoin = client.post("/api/v1/routes/$id/join") { bearer(bobToken) }

        assertEquals(HttpStatusCode.Created, rejoin.status)
        assertEquals(1L, jsonOf(rejoin.bodyAsText()).number("currentParticipants"))
        assertEquals(1L, jsonOf(client.get("/api/v1/routes/$id/participants") { bearer(bobToken) }.bodyAsText()).number("total"))
    }

    @Test
    fun `full route rejects join with 409 route_full`() = testApplication {
        installApp()
        val id = client.createRoute(maxParticipants = 1)

        val aliceJoin = client.post("/api/v1/routes/$id/join") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.Created, aliceJoin.status)

        val response = client.post("/api/v1/routes/$id/join") { bearer(bobToken) }

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertEquals("route_full", jsonOf(response.bodyAsText()).text("error"))
        assertEquals(1L, jsonOf(client.get("/api/v1/routes/$id/participants") { bearer(aliceToken) }.bodyAsText()).number("total"))
        assertEquals(false, participantRepository.isParticipant(id, 2L))
    }

    @Test
    fun `deleted, unknown or malformed route ids are rejected`() = testApplication {
        installApp()
        val id = client.createRoute()
        client.delete("/api/v1/routes/$id") { bearer(aliceToken) }

        assertEquals(HttpStatusCode.NotFound, client.post("/api/v1/routes/$id/join") { bearer(bobToken) }.status)
        assertEquals(HttpStatusCode.NotFound, client.delete("/api/v1/routes/$id/join") { bearer(bobToken) }.status)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/routes/$id/participants") { bearer(bobToken) }.status)

        val unknown = client.post("/api/v1/routes/999/join") { bearer(bobToken) }
        assertEquals(HttpStatusCode.NotFound, unknown.status)
        assertEquals("not_found", jsonOf(unknown.bodyAsText()).text("error"))

        val malformed = client.post("/api/v1/routes/abc/join") { bearer(bobToken) }
        assertEquals(HttpStatusCode.BadRequest, malformed.status)
        assertEquals("validation_error", jsonOf(malformed.bodyAsText()).text("error"))
    }

    @Test
    fun `participant endpoints require jwt`() = testApplication {
        installApp()
        val id = client.createRoute()

        val join = client.post("/api/v1/routes/$id/join")
        assertEquals(HttpStatusCode.Unauthorized, join.status)
        assertEquals("unauthorized", jsonOf(join.bodyAsText()).text("error"))

        val leave = client.delete("/api/v1/routes/$id/join")
        assertEquals(HttpStatusCode.Unauthorized, leave.status)

        val list = client.get("/api/v1/routes/$id/participants")
        assertEquals(HttpStatusCode.Unauthorized, list.status)
    }

    @Test
    fun `participants list returns usernames, ordering and counters`() = testApplication {
        installApp()
        val id = client.createRoute(maxParticipants = 3)

        val empty = jsonOf(client.get("/api/v1/routes/$id/participants") { bearer(aliceToken) }.bodyAsText())
        assertEquals(0L, empty.number("total"))
        assertEquals(0, empty.array("items").size)
        assertEquals(0L, empty.number("currentParticipants"))
        assertEquals(3L, empty.number("maxParticipants"))

        client.post("/api/v1/routes/$id/join") { bearer(aliceToken) }
        client.post("/api/v1/routes/$id/join") { bearer(bobToken) }

        val response = client.get("/api/v1/routes/$id/participants") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, response.status)
        val json = jsonOf(response.bodyAsText())
        assertEquals(2L, json.number("total"))
        assertEquals(2L, json.number("currentParticipants"))
        assertEquals(3L, json.number("maxParticipants"))

        val items = json.array("items")
        assertEquals(2, items.size)
        // ordered by joined_at ASC: alice joined first
        assertEquals(1L, items[0].jsonObject.number("userId"))
        assertEquals("alice", items[0].jsonObject.text("userName"))
        assertEquals(2L, items[1].jsonObject.number("userId"))
        assertEquals("bob", items[1].jsonObject.text("userName"))
        assertTrue(items[0].jsonObject.text("joinedAt").isNotEmpty())
    }

    @Test
    fun `route detail reflects participants joined and left`() = testApplication {
        installApp()
        val id = client.createRoute(maxParticipants = 4)

        client.post("/api/v1/routes/$id/join") { bearer(aliceToken) }
        client.post("/api/v1/routes/$id/join") { bearer(bobToken) }

        val afterJoin = jsonOf(client.get("/api/v1/routes/$id") { bearer(aliceToken) }.bodyAsText())
        assertEquals(2L, afterJoin.number("currentParticipants"))

        client.delete("/api/v1/routes/$id/join") { bearer(bobToken) }

        val afterLeave = jsonOf(client.get("/api/v1/routes/$id") { bearer(aliceToken) }.bodyAsText())
        assertEquals(1L, afterLeave.number("currentParticipants"))
    }
}
