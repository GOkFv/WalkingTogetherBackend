package com.walkingtogether.features.push

import com.walkingtogether.features.array
import com.walkingtogether.features.bearer
import com.walkingtogether.features.bool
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
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PushTokenApiTest {

    private val jwtService = domainJwtService()
    private val aliceToken = jwtService.generateToken(1L)
    private val bobToken = jwtService.generateToken(2L)

    private val usernames = mapOf(1L to "alice", 2L to "bob")
    private val routeRepository = InMemoryRouteRepository(usernames = usernames)
    private val walkRepository = InMemoryWalkRepository()
    private val participantRepository = InMemoryParticipantRepository(routeRepository, usernames)
    private val chatRepository = com.walkingtogether.features.chat.InMemoryChatRepository(
        routeRepository,
        participantRepository,
        usernames,
    )
    private val pushTokenRepository = InMemoryPushTokenRepository()

    private fun ApplicationTestBuilder.installApp() = installDomainApp(
        jwtService,
        routeRepository,
        walkRepository,
        participantRepository,
        chatRepository = chatRepository,
        pushTokenRepository = pushTokenRepository,
    )

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private suspend fun HttpClient.register(
        token: String,
        jwt: String,
        platform: String? = null,
    ): HttpResponse = post("/api/v1/push/tokens") {
        bearer(jwt)
        contentType(ContentType.Application.Json)
        val platformField = platform?.let { ""","platform":"$it"""" }.orEmpty()
        setBody("""{"token":"$token"$platformField}""")
    }

    private suspend fun HttpClient.remove(token: String, jwt: String): HttpResponse =
        delete("/api/v1/push/tokens") {
            bearer(jwt)
            contentType(ContentType.Application.Json)
            setBody("""{"token":"$token"}""")
        }

    private suspend fun HttpClient.tokens(jwt: String): HttpResponse =
        get("/api/v1/push/tokens") { bearer(jwt) }

    // -----------------------------------------------------------------------
    // Register / list
    // -----------------------------------------------------------------------

    @Test
    fun `register returns 201 then 200 and lists only own tokens`() = testApplication {
        installApp()

        val first = client.register("device-alice", aliceToken)
        assertEquals(HttpStatusCode.Created, first.status, first.bodyAsText())
        assertEquals(true, jsonOf(first.bodyAsText()).bool("ok"))

        // Same token again (platform omitted -> default RUSTORE): updated, not duplicated.
        val again = client.register("device-alice", aliceToken)
        assertEquals(HttpStatusCode.OK, again.status, again.bodyAsText())
        assertEquals(1, pushTokenRepository.tokenCount())

        assertEquals(HttpStatusCode.Created, client.register("device-bob", bobToken).status)

        val alice = client.tokens(aliceToken)
        assertEquals(HttpStatusCode.OK, alice.status, alice.bodyAsText())
        val aliceJson = jsonOf(alice.bodyAsText())
        assertEquals(1, aliceJson.number("count"))
        val aliceItems = aliceJson.array("items")
        assertEquals(1, aliceItems.size)
        assertEquals("device-alice", aliceItems.single().jsonObject.text("token"))
        assertEquals("RUSTORE", aliceItems.single().jsonObject.text("platform"))
        assertTrue(aliceItems.single().jsonObject.text("createdAt").isNotEmpty())

        val bob = jsonOf(client.tokens(bobToken).bodyAsText())
        assertEquals(1, bob.number("count"))
        assertEquals("device-bob", bob.array("items").single().jsonObject.text("token"))
    }

    @Test
    fun `token registered by another user is reassigned, not duplicated`() = testApplication {
        installApp()

        assertEquals(
            HttpStatusCode.Created,
            client.register("shared-device", aliceToken, platform = "HUAWEI").status,
        )
        // Another account signs in on the same device.
        val reassigned = client.register("shared-device", bobToken)
        assertEquals(HttpStatusCode.OK, reassigned.status, reassigned.bodyAsText())
        assertEquals(true, jsonOf(reassigned.bodyAsText()).bool("ok"))

        assertEquals(1, pushTokenRepository.tokenCount())
        assertEquals(2L, pushTokenRepository.ownerOf("shared-device"))
        assertEquals(0, jsonOf(client.tokens(aliceToken).bodyAsText()).number("count"))

        val bob = jsonOf(client.tokens(bobToken).bodyAsText())
        assertEquals(1, bob.number("count"))
        assertEquals("RUSTORE", bob.array("items").single().jsonObject.text("platform"))
    }

    // -----------------------------------------------------------------------
    // Delete
    // -----------------------------------------------------------------------

    @Test
    fun `delete removes only the caller's token and is idempotent`() = testApplication {
        installApp()
        assertEquals(HttpStatusCode.Created, client.register("device-alice", aliceToken).status)

        // Bob cannot delete Alice's token, and the response does not reveal it exists.
        val foreign = client.remove("device-alice", bobToken)
        assertEquals(HttpStatusCode.NoContent, foreign.status, foreign.bodyAsText())
        assertEquals(1L, pushTokenRepository.ownerOf("device-alice"))

        val own = client.remove("device-alice", aliceToken)
        assertEquals(HttpStatusCode.NoContent, own.status, own.bodyAsText())
        assertEquals(0, pushTokenRepository.tokenCount())
        assertEquals(0, jsonOf(client.tokens(aliceToken).bodyAsText()).number("count"))

        // Deleting an absent token is still a successful no-op.
        assertEquals(HttpStatusCode.NoContent, client.remove("device-alice", aliceToken).status)
    }

    // -----------------------------------------------------------------------
    // Validation / auth
    // -----------------------------------------------------------------------

    @Test
    fun `token and platform are validated`() = testApplication {
        installApp()

        val blank = client.register("   ", aliceToken)
        assertEquals(HttpStatusCode.BadRequest, blank.status, blank.bodyAsText())
        assertEquals("validation_error", jsonOf(blank.bodyAsText()).text("error"))

        val tooLong = client.register("x".repeat(4097), aliceToken)
        assertEquals(HttpStatusCode.BadRequest, tooLong.status, tooLong.bodyAsText())

        val badPlatform = client.register("device-1", aliceToken, platform = "bad platform!")
        assertEquals(HttpStatusCode.BadRequest, badPlatform.status, badPlatform.bodyAsText())

        val missing = client.post("/api/v1/push/tokens") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{}""")
        }
        assertEquals(HttpStatusCode.BadRequest, missing.status, missing.bodyAsText())

        val missingOnDelete = client.delete("/api/v1/push/tokens") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{}""")
        }
        assertEquals(HttpStatusCode.BadRequest, missingOnDelete.status, missingOnDelete.bodyAsText())
        assertEquals(0, pushTokenRepository.tokenCount())

        // Exactly 4096 characters is accepted.
        val atLimit = client.register("y".repeat(4096), aliceToken)
        assertEquals(HttpStatusCode.Created, atLimit.status, atLimit.bodyAsText())
    }

    @Test
    fun `push token endpoints require jwt`() = testApplication {
        installApp()

        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/push/tokens").status)

        val post = client.post("/api/v1/push/tokens") {
            contentType(ContentType.Application.Json)
            setBody("""{"token":"device"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, post.status)

        val delete = client.delete("/api/v1/push/tokens") {
            contentType(ContentType.Application.Json)
            setBody("""{"token":"device"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, delete.status)
        assertEquals(0, pushTokenRepository.tokenCount())
    }
}
