package com.walkingtogether.features.events

import com.walkingtogether.features.array
import com.walkingtogether.features.bearer
import com.walkingtogether.features.bool
import com.walkingtogether.features.domainJwtService
import com.walkingtogether.features.installDomainApp
import com.walkingtogether.features.jsonOf
import com.walkingtogether.features.number
import com.walkingtogether.features.routes.InMemoryRouteRepository
import com.walkingtogether.features.text
import com.walkingtogether.features.walks.InMemoryWalkRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.jsonObject
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Events API: default/explicit capacity (10000), atomic join capacity and idempotency. */
class EventApiTest {

    private val jwtService = domainJwtService()
    private val aliceToken = jwtService.generateToken(1L)
    private val bobToken = jwtService.generateToken(2L)
    private val carolToken = jwtService.generateToken(3L)

    private val usernames = mapOf(1L to "alice", 2L to "bob", 3L to "carol")
    private val eventRepository = InMemoryEventRepository(usernames)
    private val eventService = EventService(
        repository = eventRepository,
        clock = Clock.fixed(Instant.parse("2027-01-01T10:00:00Z"), ZoneOffset.UTC),
        ioDispatcher = Dispatchers.Unconfined,
    )

    private fun ApplicationTestBuilder.installApp() = installDomainApp(
        jwtService,
        InMemoryRouteRepository(usernames = usernames),
        InMemoryWalkRepository(),
        eventService = eventService,
    )

    private suspend fun HttpClient.createEvent(
        token: String = aliceToken,
        extraFields: String = "",
    ) = post("/api/v1/events") {
        bearer(token)
        contentType(ContentType.Application.Json)
        val fields = buildString {
            append(""""title":"Настольные игры","startsAt":"2027-01-15T19:00:00+03:00"""")
            if (extraFields.isNotEmpty()) append(",").append(extraFields)
        }
        setBody("{$fields}")
    }

    private suspend fun HttpClient.joinEvent(eventId: Long, token: String) =
        post("/api/v1/events/$eventId/join") { bearer(token) }

    @Test
    fun `events default to 10000 participants and expose capacity in dto and list`() = testApplication {
        installApp()

        val created = client.createEvent()
        assertEquals(HttpStatusCode.Created, created.status, created.bodyAsText())
        val createdJson = jsonOf(created.bodyAsText())
        val eventId = createdJson.number("id")
        assertEquals(10_000L, createdJson.number("maxParticipants"))
        assertEquals(1L, createdJson.number("participantsCount"))
        assertTrue(createdJson.bool("joined"))
        assertTrue(createdJson.bool("isCreator"))

        val detail = client.get("/api/v1/events/$eventId") { bearer(bobToken) }
        assertEquals(HttpStatusCode.OK, detail.status, detail.bodyAsText())
        val detailJson = jsonOf(detail.bodyAsText())
        assertEquals(10_000L, detailJson.number("maxParticipants"))
        assertEquals(1L, detailJson.number("participantsCount"))
        assertFalse(detailJson.bool("joined"))

        val list = client.get("/api/v1/events") { bearer(bobToken) }
        assertEquals(HttpStatusCode.OK, list.status, list.bodyAsText())
        val items = jsonOf(list.bodyAsText()).array("items")
        assertEquals(1, items.size)
        assertEquals(10_000L, items.single().jsonObject.number("maxParticipants"))

        val maxed = client.createEvent(extraFields = """"maxParticipants":10000""")
        assertEquals(HttpStatusCode.Created, maxed.status, maxed.bodyAsText())
        assertEquals(10_000L, jsonOf(maxed.bodyAsText()).number("maxParticipants"))
    }

    @Test
    fun `event capacity rejects new participants with event_full and stays idempotent for members`() =
        testApplication {
            installApp()

            val created = client.createEvent(extraFields = """"maxParticipants":2""")
            assertEquals(HttpStatusCode.Created, created.status, created.bodyAsText())
            val eventId = jsonOf(created.bodyAsText()).number("id")
            assertEquals(2L, jsonOf(created.bodyAsText()).number("maxParticipants"))

            // Creator already counts as a participant: one more slot is left.
            val bobJoin = client.joinEvent(eventId, bobToken)
            assertEquals(HttpStatusCode.OK, bobJoin.status, bobJoin.bodyAsText())
            val bobJson = jsonOf(bobJoin.bodyAsText())
            assertEquals(2L, bobJson.number("participantsCount"))
            assertTrue(bobJson.bool("joined"))
            assertEquals(setOf(1L, 2L), eventRepository.participantIds(eventId))

            // A new participant is rejected once the event is full.
            val carolJoin = client.joinEvent(eventId, carolToken)
            assertEquals(HttpStatusCode.Conflict, carolJoin.status, carolJoin.bodyAsText())
            assertEquals("event_full", jsonOf(carolJoin.bodyAsText()).text("error"))
            assertEquals(setOf(1L, 2L), eventRepository.participantIds(eventId))

            // Re-joining as an existing participant is idempotent, not an error.
            val bobAgain = client.joinEvent(eventId, bobToken)
            assertEquals(HttpStatusCode.OK, bobAgain.status, bobAgain.bodyAsText())
            assertEquals(2L, jsonOf(bobAgain.bodyAsText()).number("participantsCount"))
            assertTrue(jsonOf(bobAgain.bodyAsText()).bool("joined"))

            // The creator is already a participant and stays idempotent as well.
            val aliceAgain = client.joinEvent(eventId, aliceToken)
            assertEquals(HttpStatusCode.OK, aliceAgain.status, aliceAgain.bodyAsText())
            assertEquals(2L, jsonOf(aliceAgain.bodyAsText()).number("participantsCount"))

            val carolDetail = client.get("/api/v1/events/$eventId") { bearer(carolToken) }
            assertEquals(HttpStatusCode.OK, carolDetail.status, carolDetail.bodyAsText())
            assertFalse(jsonOf(carolDetail.bodyAsText()).bool("joined"))
            assertEquals(2L, jsonOf(carolDetail.bodyAsText()).number("participantsCount"))
        }

    @Test
    fun `event max participants outside 1 to 10000 is rejected with validation_error`() = testApplication {
        installApp()

        listOf("0", "-1", "10001").forEach { invalid ->
            val response = client.createEvent(extraFields = """"maxParticipants":$invalid""")
            assertEquals(HttpStatusCode.BadRequest, response.status, "maxParticipants=$invalid: ${response.bodyAsText()}")
            assertEquals("validation_error", jsonOf(response.bodyAsText()).text("error"))
        }
        assertEquals(0, eventRepository.participantIds(1L).size)
    }
}
