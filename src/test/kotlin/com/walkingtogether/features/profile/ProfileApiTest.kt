package com.walkingtogether.features.profile

import com.walkingtogether.features.array
import com.walkingtogether.features.bearer
import com.walkingtogether.features.bool
import com.walkingtogether.features.domainJwtService
import com.walkingtogether.features.installDomainApp
import com.walkingtogether.features.jsonOf
import com.walkingtogether.features.number
import com.walkingtogether.features.routes.InMemoryRouteRepository
import com.walkingtogether.features.routes.NewRoute
import com.walkingtogether.features.text
import com.walkingtogether.features.walks.InMemoryWalkRepository
import io.ktor.client.request.get
import io.ktor.client.request.delete
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.util.Base64
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProfileApiTest {

    private val clock = Clock.fixed(Instant.parse("2026-12-17T12:00:00Z"), ZoneOffset.UTC)
    private val jwtService = domainJwtService()
    private val token = jwtService.generateToken(1L)
    private val repo = InMemoryProfileRepository()
    private val routeRepository = InMemoryRouteRepository()

    init {
        repo.seed(
            StoredProfile(
                id = 1L,
                email = "walker@example.com",
                emailVerified = false,
                username = "walker",
                gender = null,
                birthDay = null,
                birthMonth = null,
                birthYear = null,
                bio = null,
                interests = emptyList(),
            )
        )
        repo.seed(
            StoredProfile(
                id = 2L,
                email = "not-you@example.com",
                emailVerified = false,
                username = "other",
                gender = null,
                birthDay = null,
                birthMonth = null,
                birthYear = null,
                bio = null,
                interests = emptyList(),
            )
        )
    }

    private fun ApplicationTestBuilder.installProfileApp() = installDomainApp(
        jwtService,
        InMemoryRouteRepository(),
        InMemoryWalkRepository(),
        profileService = ProfileService(repo, clock, Dispatchers.Unconfined, routeRepository),
    )

    @Test
    fun `profile endpoints require a valid token`() = testApplication {
        installProfileApp()

        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/profile").status)
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.put("/api/v1/profile") {
                contentType(ContentType.Application.Json)
                setBody("""{"username":"walker"}""")
            }.status
        )
    }

    @Test
    fun `get profile returns account fields, options and null optional values`() = testApplication {
        installProfileApp()

        val response = client.get("/api/v1/profile") { bearer(token) }
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        val json = jsonOf(response.bodyAsText())

        assertEquals(1L, json.number("id"))
        assertEquals("walker@example.com", json.text("email"))
        assertEquals("walker", json.text("username"))
        assertEquals(false, json.bool("emailVerified"))
        assertTrue(json.isNullOrAbsent("gender"))
        assertTrue(json.isNullOrAbsent("birthDay"))
        assertTrue(json.isNullOrAbsent("birthMonth"))
        assertTrue(json.isNullOrAbsent("birthYear"))
        assertTrue(json.isNullOrAbsent("age"))
        assertTrue(json.isNullOrAbsent("zodiac"))
        assertTrue(json.isNullOrAbsent("bio"))
        assertTrue(json.array("interests").isEmpty())
        assertTrue(json.array("availableInterests").size >= 12)
        assertTrue(json.array("availableInterests").any { it.jsonPrimitive.content == "Архитектура" })
    }

    @Test
    fun `saved routes can be added listed and removed`() = testApplication {
        installProfileApp()
        val route = routeRepository.create(
            1L,
            NewRoute(
                clientId = null,
                title = "Сохранённый маршрут",
                description = null,
                city = null,
                type = "walking",
                difficulty = "easy",
                startsAt = null,
                maxParticipants = 2,
                interests = null,
                points = emptyList(),
            )
        )

        val added = client.put("/api/v1/profile/saved-routes/${route.id}") { bearer(token) }
        assertEquals(HttpStatusCode.OK, added.status, added.bodyAsText())
        assertEquals(
            listOf(route.id),
            jsonOf(added.bodyAsText()).array("routeIds").map { it.jsonPrimitive.content.toLong() }
        )

        val listed = client.get("/api/v1/profile/saved-routes") { bearer(token) }
        assertEquals(HttpStatusCode.OK, listed.status, listed.bodyAsText())
        assertEquals(
            listOf(route.id),
            jsonOf(listed.bodyAsText()).array("routeIds").map { it.jsonPrimitive.content.toLong() }
        )

        val removed = client.delete("/api/v1/profile/saved-routes/${route.id}") { bearer(token) }
        assertEquals(HttpStatusCode.OK, removed.status, removed.bodyAsText())
        assertTrue(jsonOf(removed.bodyAsText()).array("routeIds").isEmpty())
    }

    @Test
    fun `put profile stores optional fields, derives age and zodiac and is persisted`() = testApplication {
        installProfileApp()

        val update = client.put("/api/v1/profile") {
            bearer(token)
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                  "username": "  Иван  ",
                  "gender": "MALE",
                  "birthDay": 12,
                  "birthMonth": 5,
                  "birthYear": 1990,
                  "bio": "  Люблю набережные и кофе.  ",
                  "interests": ["Кофе", "Архитектура", "Кофе"]
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.OK, update.status, update.bodyAsText())
        val json = jsonOf(update.bodyAsText())
        assertEquals("Иван", json.text("username"))
        assertEquals("MALE", json.text("gender"))
        assertEquals(12L, json.number("birthDay"))
        assertEquals(5L, json.number("birthMonth"))
        assertEquals(1990L, json.number("birthYear"))
        assertEquals(36L, json.number("age"))
        assertEquals("Телец", json.text("zodiac"))
        assertEquals("Люблю набережные и кофе.", json.text("bio"))
        assertEquals(listOf("Архитектура", "Кофе"), json.array("interests").map { it.jsonPrimitive.content })
        assertEquals("walker@example.com", json.text("email"))

        val fetched = client.get("/api/v1/profile") { bearer(token) }
        val again = jsonOf(fetched.bodyAsText())
        assertEquals("Иван", again.text("username"))
        assertEquals("Телец", again.text("zodiac"))
        assertEquals(36L, again.number("age"))
        assertEquals("MALE", again.text("gender"))

        // The other user's record was not touched by this user's edit.
        val other = jsonOf(client.get("/api/v1/profile") { bearer(jwtService.generateToken(2L)) }.bodyAsText())
        assertEquals("other", other.text("username"))
        assertTrue(other.isNullOrAbsent("gender"))
    }

    @Test
    fun `birthday without year gives zodiac but no age and full update can clear fields`() = testApplication {
        installProfileApp()

        val update = client.put("/api/v1/profile") {
            bearer(token)
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                  "username": "walker",
                  "gender": null,
                  "birthDay": 29,
                  "birthMonth": 2,
                  "birthYear": null,
                  "bio": null,
                  "interests": []
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.OK, update.status, update.bodyAsText())
        val json = jsonOf(update.bodyAsText())
        assertEquals("Рыбы", json.text("zodiac"))
        assertTrue(json.isNullOrAbsent("age"))
        assertTrue(json.isNullOrAbsent("birthYear"))
        assertTrue(json.isNullOrAbsent("gender"))
        assertTrue(json.isNullOrAbsent("bio"))
        assertTrue(json.array("interests").isEmpty())
    }

    @Test
    fun `put profile rejects invalid optional values with 400`() = testApplication {
        installProfileApp()
        val invalidBodies = listOf(
            """{"username":"ab"}""",
            """{"username":"walker","gender":"ROBOT"}""",
            """{"username":"walker","birthDay":12}""",
            """{"username":"walker","birthYear":1990}""",
            """{"username":"walker","birthDay":31,"birthMonth":4}""",
            """{"username":"walker","birthDay":29,"birthMonth":2,"birthYear":1999}""",
            """{"username":"walker","birthDay":1,"birthMonth":1,"birthYear":2999}""",
            """{"username":"walker","bio":"${"x".repeat(301)}"}""",
            """{"username":"walker","interests":["Космос"]}""",
        )

        for (body in invalidBodies) {
            val response = client.put("/api/v1/profile") {
                bearer(token)
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status, body)
            assertTrue(response.bodyAsText().contains("validation_error"), body)
        }

        // Failed writes leave the stored profile unchanged.
        val unchanged = jsonOf(client.get("/api/v1/profile") { bearer(token) }.bodyAsText())
        assertEquals("walker", unchanged.text("username"))
        assertTrue(unchanged.isNullOrAbsent("gender"))
    }

    @Test
    fun `unknown user id returns 404`() = testApplication {
        installProfileApp()

        val missing = jwtService.generateToken(999L)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/profile") { bearer(missing) }.status)
        assertEquals(
            HttpStatusCode.NotFound,
            client.put("/api/v1/profile") {
                bearer(missing)
                contentType(ContentType.Application.Json)
                setBody("""{"username":"nobody"}""")
            }.status
        )
    }

    @Test
    fun `avatar is stored per user and its version is exposed in the profile`() = testApplication {
        installProfileApp()
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)
        val encoded = Base64.getEncoder().encodeToString(jpeg)

        val put = client.put("/api/v1/profile/avatar") {
            bearer(token)
            contentType(ContentType.Application.Json)
            setBody("""{"imageBase64":"$encoded"}""")
        }
        assertEquals(HttpStatusCode.OK, put.status, put.bodyAsText())
        val updated = jsonOf(put.bodyAsText())
        assertTrue(updated.text("avatarUpdatedAt").isNotBlank())
        assertEquals(updated.text("avatarUpdatedAt"), jsonOf(client.get("/api/v1/profile") { bearer(token) }.bodyAsText()).text("avatarUpdatedAt"))

        val image = client.get("/api/v1/profile/avatar") { bearer(token) }
        assertEquals(HttpStatusCode.OK, image.status)
        assertEquals("image/jpeg", image.headers["Content-Type"]?.substringBefore(';'))
        assertTrue(image.readBytes().contentEquals(jpeg))

        // The other user's avatar is separate: they still have none.
        val other = jwtService.generateToken(2L)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/profile/avatar") { bearer(other) }.status)
        assertTrue(jsonOf(client.get("/api/v1/profile") { bearer(other) }.bodyAsText()).isNullOrAbsent("avatarUpdatedAt"))
    }

    @Test
    fun `avatar upload rejects invalid base64 and non-jpeg payloads`() = testApplication {
        installProfileApp()
        val bad = listOf(
            "not base64!",
            Base64.getEncoder().encodeToString("plain text".toByteArray()),
        )
        for (encoded in bad) {
            val response = client.put("/api/v1/profile/avatar") {
                bearer(token)
                contentType(ContentType.Application.Json)
                setBody("""{"imageBase64":"$encoded"}""")
            }
            assertEquals(HttpStatusCode.BadRequest, response.status, encoded)
        }
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/profile/avatar").status)
    }

    /** The server uses explicitNulls=false, so an unset optional field may be null or omitted. */
    private fun JsonObject.isNullOrAbsent(field: String): Boolean =
        !containsKey(field) || getValue(field) is JsonNull
}
