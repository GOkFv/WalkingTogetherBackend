package com.walkingtogether.features.routes

import com.walkingtogether.features.array
import com.walkingtogether.features.bearer
import com.walkingtogether.features.decimal
import com.walkingtogether.features.domainJwtService
import com.walkingtogether.features.installDomainApp
import com.walkingtogether.features.jsonOf
import com.walkingtogether.features.number
import com.walkingtogether.features.obj
import com.walkingtogether.features.text
import com.walkingtogether.features.walks.InMemoryWalkRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.jsonObject
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RouteApiTest {

    private val jwtService = domainJwtService()
    private val aliceToken = jwtService.generateToken(1L)
    private val bobToken = jwtService.generateToken(2L)

    private val routeRepository = InMemoryRouteRepository(usernames = mapOf(1L to "alice", 2L to "bob"))
    private val walkRepository = InMemoryWalkRepository()

    private fun ApplicationTestBuilder.installApp() =
        installDomainApp(jwtService, routeRepository, walkRepository)

    private suspend fun HttpClient.createSampleRoute(
        token: String = aliceToken,
        body: String = MOSCOW_ROUTE,
    ): Long {
        val response = post("/api/v1/routes") {
            bearer(token)
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        return jsonOf(response.bodyAsText()).number("id")
    }

    @Test
    fun `domain endpoints require jwt`() = testApplication {
        installApp()

        val response = client.get("/api/v1/routes")

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertEquals("unauthorized", jsonOf(response.bodyAsText()).text("error"))
    }

    @Test
    fun `create route returns 201 with normalized fields, creator and points`() = testApplication {
        installApp()

        val response = client.post("/api/v1/routes") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody(MOSCOW_ROUTE)
        }

        assertEquals(HttpStatusCode.Created, response.status)
        val json = jsonOf(response.bodyAsText())
        assertEquals(1L, json.number("id"))
        assertEquals("alice", json.text("creatorName"))
        assertEquals(1L, json.number("creatorId"))
        assertEquals("walking", json.text("type"))
        assertEquals("easy", json.text("difficulty"))
        assertEquals("ACTIVE", json.text("status"))
        assertEquals("Москва", json.text("city"))
        assertEquals(5L, json.number("maxParticipants"))
        assertEquals(0L, json.number("currentParticipants"))
        assertEquals(
            OffsetDateTime.parse("2026-05-01T09:00:00Z"),
            OffsetDateTime.parse(json.text("startsAt")),
        )
        assertEquals("3f0d1c2a-1111-4a2b-9c3d-000000000001", json.text("clientId"))
        assertEquals(1L, json.number("version"))
        assertTrue(json.text("createdAt").isNotEmpty())

        val points = json.array("points")
        assertEquals(2, points.size)
        assertEquals(0L, points[0].jsonObject.number("seq"))
        assertEquals("start", points[0].jsonObject.text("kind"))
        assertEquals(55.75, points[0].jsonObject.decimal("latitude"))
        assertEquals(1L, points[1].jsonObject.number("seq"))
        assertEquals("finish", points[1].jsonObject.text("kind"))
    }

    @Test
    fun `list returns summaries with filters and pagination`() = testApplication {
        installApp()
        client.createSampleRoute()
        client.createSampleRoute(body = KAZAN_ROUTE)

        val all = client.get("/api/v1/routes") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, all.status)
        val allJson = jsonOf(all.bodyAsText())
        assertEquals(2L, allJson.number("total"))
        assertEquals(20L, allJson.number("limit"))
        assertEquals(0L, allJson.number("offset"))
        val items = allJson.array("items")
        assertEquals(2, items.size)
        // starts_at ASC NULLS LAST
        assertEquals(1L, items[0].jsonObject.number("id"))
        assertEquals(2L, items[1].jsonObject.number("id"))
        assertFalse(items[0].jsonObject.containsKey("points"), "summaries must not embed points")

        val byCity = client.get("/api/v1/routes") {
            bearer(aliceToken)
            parameter("city", "Москва")
        }
        assertEquals(1L, jsonOf(byCity.bodyAsText()).number("total"))

        val byType = client.get("/api/v1/routes") {
            bearer(aliceToken)
            parameter("type", "HIKING")
        }
        assertEquals(1L, jsonOf(byType.bodyAsText()).number("total"))

        val byDifficulty = client.get("/api/v1/routes") {
            bearer(aliceToken)
            parameter("difficulty", "hard")
        }
        assertEquals(0L, jsonOf(byDifficulty.bodyAsText()).number("total"))

        val page = client.get("/api/v1/routes") {
            bearer(aliceToken)
            parameter("limit", 1)
            parameter("offset", 1)
        }
        val pageJson = jsonOf(page.bodyAsText())
        assertEquals(2L, pageJson.number("total"))
        assertEquals(1L, pageJson.number("limit"))
        assertEquals(1L, pageJson.number("offset"))
        assertEquals(1, pageJson.array("items").size)
        assertEquals(2L, pageJson.array("items")[0].jsonObject.number("id"))

        val badLimit = client.get("/api/v1/routes") {
            bearer(aliceToken)
            parameter("limit", 0)
        }
        assertEquals(HttpStatusCode.BadRequest, badLimit.status)

        val nonNumericLimit = client.get("/api/v1/routes") {
            bearer(aliceToken)
            parameter("limit", "abc")
        }
        assertEquals(HttpStatusCode.BadRequest, nonNumericLimit.status)
    }

    @Test
    fun `detail returns route with points and 404 for unknown or deleted route`() = testApplication {
        installApp()
        val id = client.createSampleRoute()

        val detail = client.get("/api/v1/routes/$id") { bearer(bobToken) }
        assertEquals(HttpStatusCode.OK, detail.status)
        assertEquals(2, jsonOf(detail.bodyAsText()).array("points").size)

        val missing = client.get("/api/v1/routes/999") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NotFound, missing.status)
        assertEquals("not_found", jsonOf(missing.bodyAsText()).text("error"))

        val malformed = client.get("/api/v1/routes/abc") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.BadRequest, malformed.status)
    }

    @Test
    fun `replace points reindexes seq from zero`() = testApplication {
        installApp()
        val id = client.createSampleRoute()

        val response = client.put("/api/v1/routes/$id/points") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody(
                """
                {"points":[
                  {"seq":2,"latitude":55.70,"longitude":37.60,"kind":"start"},
                  {"seq":5,"latitude":55.71,"longitude":37.61},
                  {"seq":8,"latitude":55.72,"longitude":37.62,"kind":"finish"}
                ]}
                """.trimIndent(),
            )
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val json = jsonOf(response.bodyAsText())
        val points = json.array("points")
        assertEquals(3, points.size)
        assertEquals(0L, points[0].jsonObject.number("seq"))
        assertEquals(55.70, points[0].jsonObject.decimal("latitude"))
        assertEquals("start", points[0].jsonObject.text("kind"))
        assertEquals(1L, points[1].jsonObject.number("seq"))
        assertEquals("mid", points[1].jsonObject.text("kind"))
        assertEquals(2L, points[2].jsonObject.number("seq"))
        assertEquals("finish", points[2].jsonObject.text("kind"))
        // parent route version is bumped by the replacement
        assertEquals(2L, json.number("version"))
    }

    @Test
    fun `owner can update fields, absent fields are preserved`() = testApplication {
        installApp()
        val id = client.createSampleRoute()

        val response = client.put("/api/v1/routes/$id") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody(
                """{"title":"Вечерняя прогулка","city":"Казань","maxParticipants":7,"status":"completed","difficulty":"HARD"}""",
            )
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val json = jsonOf(response.bodyAsText())
        assertEquals("Вечерняя прогулка", json.text("title"))
        assertEquals("Казань", json.text("city"))
        assertEquals(7L, json.number("maxParticipants"))
        assertEquals("COMPLETED", json.text("status"))
        assertEquals("hard", json.text("difficulty"))
        assertEquals(2L, json.number("version"))
        assertEquals("Парк Горького", json.text("description"))
        assertEquals(
            OffsetDateTime.parse("2026-05-01T09:00:00Z"),
            OffsetDateTime.parse(json.text("startsAt")),
        )
        assertEquals(2, json.array("points").size)
    }

    @Test
    fun `non-owner cannot update, replace points or delete`() = testApplication {
        installApp()
        val id = client.createSampleRoute()

        val update = client.put("/api/v1/routes/$id") {
            bearer(bobToken)
            contentType(ContentType.Application.Json)
            setBody("""{"title":"Hijacked"}""")
        }
        assertEquals(HttpStatusCode.Forbidden, update.status)
        assertEquals("forbidden", jsonOf(update.bodyAsText()).text("error"))

        val points = client.put("/api/v1/routes/$id/points") {
            bearer(bobToken)
            contentType(ContentType.Application.Json)
            setBody("""{"points":[]}""")
        }
        assertEquals(HttpStatusCode.Forbidden, points.status)

        val delete = client.delete("/api/v1/routes/$id") { bearer(bobToken) }
        assertEquals(HttpStatusCode.Forbidden, delete.status)
        assertFalse(routeRepository.isDeleted(id))

        val unknown = client.put("/api/v1/routes/999") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{"title":"Nothing"}""")
        }
        assertEquals(HttpStatusCode.NotFound, unknown.status)
    }

    @Test
    fun `owner soft deletes route and it disappears from the feed`() = testApplication {
        installApp()
        val id = client.createSampleRoute()

        val delete = client.delete("/api/v1/routes/$id") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NoContent, delete.status)
        assertTrue(routeRepository.isDeleted(id))

        val detail = client.get("/api/v1/routes/$id") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NotFound, detail.status)

        val list = client.get("/api/v1/routes") { bearer(aliceToken) }
        assertEquals(0L, jsonOf(list.bodyAsText()).number("total"))

        val again = client.delete("/api/v1/routes/$id") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NotFound, again.status)
    }

    @Test
    fun `duplicate client id returns 409`() = testApplication {
        installApp()
        client.createSampleRoute()

        val response = client.post("/api/v1/routes") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody(MOSCOW_ROUTE)
        }

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertEquals("client_id_conflict", jsonOf(response.bodyAsText()).text("error"))
    }

    @Test
    fun `routes default to 10000 participants and accept the 10000 maximum`() = testApplication {
        installApp()

        val defaulted = client.post("/api/v1/routes") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{"title":"Большая прогулка"}""")
        }
        assertEquals(HttpStatusCode.Created, defaulted.status, defaulted.bodyAsText())
        assertEquals(10_000L, jsonOf(defaulted.bodyAsText()).number("maxParticipants"))

        val maxId = client.createSampleRoute(body = """{"title":"Максимум","maxParticipants":10000}""")
        val fetched = client.get("/api/v1/routes/$maxId") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, fetched.status, fetched.bodyAsText())
        assertEquals(10_000L, jsonOf(fetched.bodyAsText()).number("maxParticipants"))

        val tooMany = client.post("/api/v1/routes") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{"title":"Слишком много","maxParticipants":10001}""")
        }
        assertEquals(HttpStatusCode.BadRequest, tooMany.status, tooMany.bodyAsText())
        assertEquals("validation_error", jsonOf(tooMany.bodyAsText()).text("error"))
    }

    @Test
    fun `invalid payloads return json 400`() = testApplication {
        installApp()
        val invalidBodies = listOf(
            """{"title":""}""",
            """{"title":"${"x".repeat(121)}"}""",
            """{"title":"ok","maxParticipants":0}""",
            """{"title":"ok","maxParticipants":10001}""",
            """{"title":"ok","points":[{"latitude":91,"longitude":37.6}]}""",
            """{"title":"ok","points":[{"latitude":55.7,"longitude":-181}]}""",
            """{"title":"ok","points":[{"seq":-1,"latitude":55.7,"longitude":37.6}]}""",
            """{"title":"ok","points":[{"latitude":55.7,"longitude":37.6,"kind":"startt"}]}""",
            """{"title":"ok","startsAt":"not-a-date"}""",
            """{"title":"ok","clientId":"not-a-uuid"}""",
            """{"title":"ok","points":"nope"}""",
        )

        invalidBodies.forEach { body ->
            val response = client.post("/api/v1/routes") {
                bearer(aliceToken)
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status, "body: $body")
            assertEquals("validation_error", jsonOf(response.bodyAsText()).text("error"), "body: $body")
        }
    }

    private companion object {
        const val MOSCOW_ROUTE = """
            {
              "clientId": "3f0d1c2a-1111-4a2b-9c3d-000000000001",
              "title": "Утренняя прогулка",
              "description": "Парк Горького",
              "city": "Москва",
              "type": "walking",
              "difficulty": "easy",
              "startsAt": "2026-05-01T09:00:00Z",
              "maxParticipants": 5,
              "interests": "парк|кофе",
              "points": [
                {"latitude": 55.75, "longitude": 37.61, "kind": "start"},
                {"latitude": 55.76, "longitude": 37.62, "kind": "finish"}
              ]
            }
        """

        const val KAZAN_ROUTE = """
            {
              "title": "Хайкинг в Казани",
              "city": "Казань",
              "type": "hiking",
              "difficulty": "medium",
              "startsAt": "2026-06-01T09:00:00Z",
              "maxParticipants": 10,
              "points": []
            }
        """
    }
}
