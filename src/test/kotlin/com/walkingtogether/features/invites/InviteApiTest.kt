package com.walkingtogether.features.invites

import com.walkingtogether.features.array
import com.walkingtogether.features.bearer
import com.walkingtogether.features.bool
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
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class InviteApiTest {

    private val jwtService = domainJwtService()
    private val aliceToken = jwtService.generateToken(1L)
    private val bobToken = jwtService.generateToken(2L)
    private val carolToken = jwtService.generateToken(3L)

    private val usernames = mapOf(1L to "alice", 2L to "bob", 3L to "carol")
    private val routeRepository = InMemoryRouteRepository(usernames = usernames)
    private val walkRepository = InMemoryWalkRepository()
    private val participantRepository = InMemoryParticipantRepository(routeRepository, usernames)
    private val inviteRepository = InMemoryInviteRepository(routeRepository, participantRepository)

    private fun ApplicationTestBuilder.installApp() =
        installDomainApp(
            jwtService,
            routeRepository,
            walkRepository,
            participantRepository,
            inviteRepository,
        )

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

    private suspend fun HttpClient.createInvite(
        routeId: Long,
        body: String = "{}",
        token: String = aliceToken,
    ): HttpResponse = post("/api/v1/routes/$routeId/invites") {
        bearer(token)
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    private suspend fun HttpClient.accept(code: String, token: String): HttpResponse =
        post("/api/v1/invites/$code/accept") { bearer(token) }

    private suspend fun HttpResponse.code(): String = jsonOf(bodyAsText()).text("code")

    @Test
    fun `owner creates a short unambiguous invite`() = testApplication {
        installApp()
        val routeId = client.createRoute()

        val response = client.createInvite(
            routeId,
            """{"expiresInHours":12,"maxUses":3}""",
        )

        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        val json = jsonOf(response.bodyAsText())
        val code = json.text("code")
        assertEquals(8, code.length)
        assertTrue(code.matches(Regex("^[A-HJ-NP-Z2-9]{8}$")), "Unexpected code: $code")
        assertEquals(routeId, json.number("routeId"))
        assertEquals(3L, json.number("maxUses"))
        assertEquals(0L, json.number("uses"))
        assertTrue(json.text("expiresAt").isNotEmpty())
    }

    @Test
    fun `only the owner can create invites and deleted routes are invisible`() = testApplication {
        installApp()
        val routeId = client.createRoute()

        val forbidden = client.createInvite(routeId, token = bobToken)
        assertEquals(HttpStatusCode.Forbidden, forbidden.status, forbidden.bodyAsText())
        assertEquals("forbidden", jsonOf(forbidden.bodyAsText()).text("error"))

        client.delete("/api/v1/routes/$routeId") { bearer(aliceToken) }
        assertEquals(
            HttpStatusCode.NotFound,
            client.createInvite(routeId).status,
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.createInvite(999_999).status,
        )
    }

    @Test
    fun `repeated create returns the same active code`() = testApplication {
        installApp()
        val routeId = client.createRoute()

        val first = client.createInvite(routeId, """{"maxUses":5}""")
        val code = first.code()
        val second = client.createInvite(
            routeId,
            """{"expiresInHours":1,"maxUses":100}""",
        )

        assertEquals(HttpStatusCode.Created, first.status)
        assertEquals(HttpStatusCode.OK, second.status, second.bodyAsText())
        assertEquals(code, second.code())
        assertEquals(1, inviteRepository.storedInvites().size)
    }

    @Test
    fun `preview exposes route, creator and usage counters`() = testApplication {
        installApp()
        val routeId = client.createRoute(maxParticipants = 4)
        val code = client.createInvite(routeId).code()

        val response = client.get("/api/v1/invites/$code") { bearer(bobToken) }

        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        val json = jsonOf(response.bodyAsText())
        assertEquals(code, json.text("code"))
        assertEquals(routeId, json.number("routeId"))
        assertEquals("Прогулка", json.text("routeTitle"))
        assertEquals("alice", json.text("creatorName"))
        assertEquals(10L, json.number("maxUses"))
        assertEquals(0L, json.number("uses"))
        assertTrue(json.text("expiresAt").isNotEmpty())

        val route = json.obj("route")
        assertEquals(routeId, route.number("id"))
        assertEquals("alice", route.text("creatorName"))
        assertEquals(4L, route.number("maxParticipants"))
        assertEquals(0, route.array("points").size)
    }

    @Test
    fun `unknown, malformed and expired codes preview as 404`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        val expiredCode = client.createInvite(routeId).code()
        inviteRepository.forceExpire(expiredCode)

        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/api/v1/invites/ZZZZZZZZ") { bearer(bobToken) }.status,
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/api/v1/invites/abc") { bearer(bobToken) }.status,
        )
        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/api/v1/invites/$expiredCode") { bearer(bobToken) }.status,
        )
    }

    @Test
    fun `accept adds the participant, bumps uses and is idempotent`() = testApplication {
        installApp()
        val routeId = client.createRoute(maxParticipants = 3)
        val code = client.createInvite(routeId).code()

        val first = client.accept(code, bobToken)
        assertEquals(HttpStatusCode.Created, first.status, first.bodyAsText())
        val firstJson = jsonOf(first.bodyAsText())
        assertEquals(code, firstJson.text("code"))
        assertEquals(routeId, firstJson.number("routeId"))
        assertEquals(2L, firstJson.number("userId"))
        assertEquals("bob", firstJson.text("userName"))
        assertEquals(1L, firstJson.number("uses"))
        assertEquals(10L, firstJson.number("maxUses"))
        assertEquals(1L, firstJson.number("currentParticipants"))
        assertEquals(3L, firstJson.number("maxParticipants"))
        assertEquals(false, firstJson.bool("alreadyParticipant"))
        assertTrue(firstJson.text("joinedAt").isNotEmpty())

        val second = client.accept(code, bobToken)
        assertEquals(HttpStatusCode.OK, second.status, second.bodyAsText())
        val secondJson = jsonOf(second.bodyAsText())
        assertEquals(1L, secondJson.number("uses"))
        assertEquals(1L, secondJson.number("currentParticipants"))
        assertEquals(true, secondJson.bool("alreadyParticipant"))

        val participants = jsonOf(
            client.get("/api/v1/routes/$routeId/participants") { bearer(bobToken) }.bodyAsText(),
        )
        assertEquals(1L, participants.number("total"))
        assertEquals("bob", participants.array("items")[0].jsonObject.text("userName"))

        val preview = jsonOf(client.get("/api/v1/invites/$code") { bearer(bobToken) }.bodyAsText())
        assertEquals(1L, preview.number("uses"))
    }

    @Test
    fun `already participant accept does not consume an extra use`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.post("/api/v1/routes/$routeId/join") { bearer(bobToken) }
        val code = client.createInvite(routeId, """{"maxUses":1}""").code()

        val response = client.accept(code, bobToken)

        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        val json = jsonOf(response.bodyAsText())
        assertEquals(0L, json.number("uses"))
        assertEquals(1L, json.number("currentParticipants"))
        assertEquals(true, json.bool("alreadyParticipant"))
        assertEquals(0, inviteRepository.storedInvites().single().uses)
    }

    @Test
    fun `expired invite is 409 on accept`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        val code = client.createInvite(routeId).code()
        inviteRepository.forceExpire(code)

        val response = client.accept(code, bobToken)

        assertEquals(HttpStatusCode.Conflict, response.status, response.bodyAsText())
        assertEquals("invite_expired", jsonOf(response.bodyAsText()).text("error"))
        val participants = jsonOf(
            client.get("/api/v1/routes/$routeId/participants") { bearer(aliceToken) }.bodyAsText(),
        )
        assertEquals(0L, participants.number("total"))
    }

    @Test
    fun `exhausted invite is 409 and stops further joins`() = testApplication {
        installApp()
        val routeId = client.createRoute(maxParticipants = 5)
        val code = client.createInvite(routeId, """{"maxUses":1}""").code()

        assertEquals(HttpStatusCode.Created, client.accept(code, bobToken).status)

        val response = client.accept(code, carolToken)
        assertEquals(HttpStatusCode.Conflict, response.status, response.bodyAsText())
        assertEquals("invite_exhausted", jsonOf(response.bodyAsText()).text("error"))

        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/api/v1/invites/$code") { bearer(carolToken) }.status,
        )
        assertEquals(
            1L,
            jsonOf(client.get("/api/v1/routes/$routeId/participants") { bearer(aliceToken) }.bodyAsText())
                .number("total"),
        )
        assertEquals(1, inviteRepository.storedInvites().single().uses)
    }

    @Test
    fun `full route rejects accept with 409 route_full and keeps uses`() = testApplication {
        installApp()
        val routeId = client.createRoute(maxParticipants = 1)
        val code = client.createInvite(routeId).code()

        assertEquals(HttpStatusCode.Created, client.accept(code, bobToken).status)

        val response = client.accept(code, carolToken)
        assertEquals(HttpStatusCode.Conflict, response.status, response.bodyAsText())
        assertEquals("route_full", jsonOf(response.bodyAsText()).text("error"))

        val preview = jsonOf(client.get("/api/v1/invites/$code") { bearer(aliceToken) }.bodyAsText())
        assertEquals(1L, preview.number("uses"))
        assertEquals(1, inviteRepository.storedInvites().single().uses)
    }

    @Test
    fun `invite of a soft-deleted route is 404`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        val code = client.createInvite(routeId).code()
        client.delete("/api/v1/routes/$routeId") { bearer(aliceToken) }

        assertEquals(
            HttpStatusCode.NotFound,
            client.get("/api/v1/invites/$code") { bearer(bobToken) }.status,
        )
        assertEquals(HttpStatusCode.NotFound, client.accept(code, bobToken).status)
    }

    @Test
    fun `create validates the lifetime and use cap`() = testApplication {
        installApp()
        val routeId = client.createRoute()

        listOf(
            """{"expiresInHours":0}""",
            """{"expiresInHours":169}""",
            """{"maxUses":0}""",
            """{"maxUses":101}""",
        ).forEach { body ->
            val response = client.createInvite(routeId, body)
            assertEquals(HttpStatusCode.BadRequest, response.status, body)
            assertEquals("validation_error", jsonOf(response.bodyAsText()).text("error"))
        }
    }

    @Test
    fun `omitted body uses defaults while malformed json is rejected`() = testApplication {
        installApp()
        val routeId = client.createRoute()

        val noBody = client.post("/api/v1/routes/$routeId/invites") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.Created, noBody.status, noBody.bodyAsText())
        val json = jsonOf(noBody.bodyAsText())
        assertEquals(10L, json.number("maxUses"))
        assertEquals(0L, json.number("uses"))

        val malformed = client.createInvite(routeId, "{not-json")
        assertEquals(HttpStatusCode.BadRequest, malformed.status, malformed.bodyAsText())
        assertEquals("validation_error", jsonOf(malformed.bodyAsText()).text("error"))
    }

    @Test
    fun `invite endpoints require jwt`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        val code = client.createInvite(routeId).code()

        val create = client.post("/api/v1/routes/$routeId/invites") {
            contentType(ContentType.Application.Json)
            setBody("{}")
        }
        assertEquals(HttpStatusCode.Unauthorized, create.status)
        assertEquals("unauthorized", jsonOf(create.bodyAsText()).text("error"))

        assertEquals(
            HttpStatusCode.Unauthorized,
            client.get("/api/v1/invites/$code").status,
        )
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.post("/api/v1/invites/$code/accept").status,
        )
    }
}
