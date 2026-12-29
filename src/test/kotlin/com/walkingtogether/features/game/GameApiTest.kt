package com.walkingtogether.features.game

import com.walkingtogether.features.array
import com.walkingtogether.features.bearer
import com.walkingtogether.features.bool
import com.walkingtogether.features.decimal
import com.walkingtogether.features.domainJwtService
import com.walkingtogether.features.installDomainApp
import com.walkingtogether.features.jsonOf
import com.walkingtogether.features.number
import com.walkingtogether.features.obj
import com.walkingtogether.features.routes.InMemoryRouteRepository
import com.walkingtogether.features.text
import com.walkingtogether.features.walks.InMemoryWalkRepository
import io.ktor.client.HttpClient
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
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.floor
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Game REST contract (`/api/v1/game`), JSON field names, statuses and errors. */
class GameApiTest {

    private val jwtService = domainJwtService()
    private val aliceToken = jwtService.generateToken(1L)
    private val bobToken = jwtService.generateToken(2L)
    private val carolToken = jwtService.generateToken(3L)
    private val frankToken = jwtService.generateToken(6L)

    private val usernames = mapOf(
        1L to "alice", 2L to "bob", 3L to "carol", 4L to "dave", 5L to "erin", 6L to "frank",
    )
    private lateinit var clock: MutableClock
    private lateinit var repository: InMemoryGameRepository
    private lateinit var router: FakeGameRouter
    private lateinit var gameService: GameService
    private lateinit var routeRepository: InMemoryRouteRepository
    private lateinit var walkRepository: InMemoryWalkRepository

    @BeforeTest
    fun setUp() {
        clock = MutableClock(Instant.parse("2026-12-29T12:00:00Z"))
        repository = InMemoryGameRepository(usernames)
        router = FakeGameRouter()
        gameService = GameService(
            repository = repository,
            router = router,
            boundary = CityBoundary.spb(),
            clock = clock,
            random = Random(4242),
            ioDispatcher = Dispatchers.Unconfined,
        )
        routeRepository = InMemoryRouteRepository(usernames = usernames)
        walkRepository = InMemoryWalkRepository()
    }

    private fun ApplicationTestBuilder.installApp() = installDomainApp(
        jwtService,
        routeRepository,
        walkRepository,
        gameService = gameService,
    )

    private suspend fun HttpClient.startGame(
        token: String,
        mode: String = "WALK",
        point: GeoPoint = GameTestPoints.SPB_CENTER,
    ): HttpResponse = post("/api/v1/game/sessions") {
        bearer(token)
        contentType(ContentType.Application.Json)
        setBody("""{"mode":"$mode","latitude":${point.lat},"longitude":${point.lon}}""")
    }

    private suspend fun HttpClient.sendLocation(token: String, id: Long, point: GeoPoint): HttpResponse =
        post("/api/v1/game/sessions/$id/location") {
            bearer(token)
            contentType(ContentType.Application.Json)
            setBody("""{"latitude":${point.lat},"longitude":${point.lon}}""")
        }

    private suspend fun HttpClient.finishGame(
        token: String,
        id: Long,
        point: GeoPoint? = null,
        rawBody: String? = null,
    ): HttpResponse = post("/api/v1/game/sessions/$id/finish") {
        bearer(token)
        when {
            rawBody != null -> {
                contentType(ContentType.Application.Json)
                setBody(rawBody)
            }
            point != null -> {
                contentType(ContentType.Application.Json)
                setBody("""{"latitude":${point.lat},"longitude":${point.lon}}""")
            }
            else -> Unit
        }
    }

    private fun JsonObject.stateBots() = array("bots").map { it.jsonObject }

    @Test
    fun `game endpoints require jwt, validate ids and hide foreign sessions`() = testApplication {
        installApp()

        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/game/profile").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/game/leaderboard").status)
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.post("/api/v1/game/sessions") {
                contentType(ContentType.Application.Json)
                setBody("""{"mode":"WALK","latitude":59.93,"longitude":30.33}""")
            }.status,
        )
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.post("/api/v1/game/sessions/1/location") {
                contentType(ContentType.Application.Json)
                setBody("""{"latitude":59.93,"longitude":30.33}""")
            }.status,
        )

        val started = client.startGame(aliceToken)
        assertEquals(HttpStatusCode.Created, started.status, started.bodyAsText())
        val sessionId = jsonOf(started.bodyAsText()).number("sessionId")
        assertTrue(sessionId > 0)

        // Bob cannot read, move or finish Alice's session (404, no data leak).
        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/game/sessions/$sessionId") { bearer(bobToken) }.status)
        assertEquals(
            HttpStatusCode.NotFound,
            client.sendLocation(bobToken, sessionId, GeoPoint(59.935, 30.336)).status,
        )
        assertEquals(HttpStatusCode.NotFound, client.finishGame(bobToken, sessionId).status)

        // Malformed / unknown ids -> 400 / 404 JSON.
        val malformed = client.get("/api/v1/game/sessions/abc") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.BadRequest, malformed.status)
        assertEquals("validation_error", jsonOf(malformed.bodyAsText()).text("error"))
        val unknown = client.get("/api/v1/game/sessions/999999") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NotFound, unknown.status)
        assertEquals("not_found", jsonOf(unknown.bodyAsText()).text("error"))
    }

    @Test
    fun `start returns 201 then 200, active exposes session or explicit null and state adds no distance`() =
        testApplication {
            installApp()

            val created = client.startGame(aliceToken)
            assertEquals(HttpStatusCode.Created, created.status, created.bodyAsText())
            val json = jsonOf(created.bodyAsText())
            val sessionId = json.number("sessionId")
            assertEquals("WALK", json.text("mode"))
            assertEquals("ACTIVE", json.text("status"))
            assertEquals(1L, json.number("batch"))
            assertEquals(0.0, json.decimal("distanceMeters"), 0.0)
            assertEquals(0L, json.number("botsCaught"))
            assertEquals(0L, json.number("score"))
            assertEquals(30.0, json.decimal("catchRadiusMeters"), 0.0)
            assertFalse(json.bool("outsideCity"))
            assertTrue(json.contains("startedAt") && json.text("startedAt").isNotBlank())
            assertFalse(json.containsKey("finishedAt"), "finishedAt is omitted while active")
            assertTrue(json.array("events").isEmpty())

            val bots = json.stateBots()
            assertEquals(5, bots.size)
            assertEquals(
                listOf("Канашнабл", "Чиболото", "Кракозабрь", "Грандль", "Юань-3"),
                bots.map { it.text("name") },
            )
            assertEquals(
                listOf("#E4574C", "#3FA66B", "#3C7DD9", "#F2A33A", "#8B5CF6"),
                bots.map { it.text("color") },
            )
            bots.forEach { bot ->
                assertTrue(bot.number("id") > 0)
                assertTrue(bot.decimal("speedKmh") in 4.0..5.0)
                assertTrue(bot.containsKey("latitude") && bot.containsKey("longitude"))
            }

            // Second start resumes: 200, same session.
            clock.advanceSeconds(3)
            val resumed = client.startGame(aliceToken)
            assertEquals(HttpStatusCode.OK, resumed.status, resumed.bodyAsText())
            assertEquals(sessionId, jsonOf(resumed.bodyAsText()).number("sessionId"))
            assertEquals(1, repository.sessions().size)

            // GET active returns {"session": {...}}.
            val active = client.get("/api/v1/game/sessions/active") { bearer(aliceToken) }
            assertEquals(HttpStatusCode.OK, active.status, active.bodyAsText())
            val activeSession = jsonOf(active.bodyAsText()).obj("session")
            assertEquals(sessionId, activeSession.number("sessionId"))
            assertEquals("ACTIVE", activeSession.text("status"))

            // GET state advances/returns bots but adds no distance and no events.
            val state = client.get("/api/v1/game/sessions/$sessionId") { bearer(aliceToken) }
            assertEquals(HttpStatusCode.OK, state.status, state.bodyAsText())
            val stateJson = jsonOf(state.bodyAsText())
            assertEquals(0.0, stateJson.decimal("distanceMeters"), 0.0)
            assertTrue(stateJson.array("events").isEmpty())
            assertEquals(5, stateJson.stateBots().size)

            // Another user gets an independent session; active is per user.
            val bobStarted = client.startGame(bobToken, mode = "BIKE")
            assertEquals(HttpStatusCode.Created, bobStarted.status, bobStarted.bodyAsText())
            val bobJson = jsonOf(bobStarted.bodyAsText())
            assertEquals("BIKE", bobJson.text("mode"))
            assertTrue(bobJson.number("sessionId") != sessionId)
            assertTrue(bobJson.stateBots().all { it.decimal("speedKmh") in 12.0..15.0 })
        }

    @Test
    fun `active returns explicit session null for a new user and after finish`() = testApplication {
        installApp()

        val empty = client.get("/api/v1/game/sessions/active") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, empty.status, empty.bodyAsText())
        assertEquals("""{"session":null}""", empty.bodyAsText())
        assertTrue(jsonOf(empty.bodyAsText())["session"] is JsonNull)

        val started = client.startGame(aliceToken)
        val sessionId = jsonOf(started.bodyAsText()).number("sessionId")
        client.finishGame(aliceToken, sessionId)
        val afterFinish = client.get("/api/v1/game/sessions/active") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, afterFinish.status)
        assertEquals("""{"session":null}""", afterFinish.bodyAsText())
    }

    @Test
    fun `start outside SPb returns 400 outside_game_zone and invalid mode returns validation_error`() =
        testApplication {
            installApp()

            val outside = client.startGame(carolToken, point = GameTestPoints.OUTSIDE)
            assertEquals(HttpStatusCode.BadRequest, outside.status, outside.bodyAsText())
            assertEquals("outside_game_zone", jsonOf(outside.bodyAsText()).text("error"))
            assertTrue(repository.sessions().isEmpty())

            val invalidMode = client.startGame(carolToken, mode = "SWIM")
            assertEquals(HttpStatusCode.BadRequest, invalidMode.status, invalidMode.bodyAsText())
            assertEquals("validation_error", jsonOf(invalidMode.bodyAsText()).text("error"))

            val invalidCoords = client.post("/api/v1/game/sessions") {
                bearer(carolToken)
                contentType(ContentType.Application.Json)
                setBody("""{"mode":"WALK","latitude":95.0,"longitude":30.0}""")
            }
            assertEquals(HttpStatusCode.BadRequest, invalidCoords.status, invalidCoords.bodyAsText())
            assertEquals("validation_error", jsonOf(invalidCoords.bodyAsText()).text("error"))
            assertTrue(repository.sessions().isEmpty())
        }

    @Test
    fun `location catch, finish result and profile work over HTTP and no walk record is created`() =
        testApplication {
            installApp()

            val started = client.startGame(aliceToken)
            val sessionId = jsonOf(started.bodyAsText()).number("sessionId")
            val bots = jsonOf(started.bodyAsText()).stateBots()
            val caughtBot = bots.first()
            val botPoint = GeoPoint(caughtBot.decimal("latitude"), caughtBot.decimal("longitude"))

            val moved = client.sendLocation(aliceToken, sessionId, botPoint)
            assertEquals(HttpStatusCode.OK, moved.status, moved.bodyAsText())
            val movedJson = jsonOf(moved.bodyAsText())
            assertEquals(1L, movedJson.number("botsCaught"))
            assertEquals(4, movedJson.stateBots().size)
            assertFalse(movedJson.bool("outsideCity"))
            val event = movedJson.array("events").single().jsonObject
            assertEquals("BOT_CAUGHT", event.text("type"))
            assertEquals(caughtBot.number("id"), event.number("botId"))
            assertEquals(caughtBot.text("name"), event.text("botName"))
            assertEquals(100L, event.number("points"))
            assertEquals(1L, event.number("batch"))
            val expectedDistance = GeoMath.haversineMeters(
                GameTestPoints.SPB_CENTER,
                botPoint,
            )
            assertEquals(expectedDistance, movedJson.decimal("distanceMeters"), 0.5)
            assertEquals(
                floor(movedJson.decimal("distanceMeters")).toLong() + 100L,
                movedJson.number("score"),
            )

            // Finish without a body: optional body defaults to "no final location".
            val finished = client.finishGame(aliceToken, sessionId)
            assertEquals(HttpStatusCode.OK, finished.status, finished.bodyAsText())
            val resultJson = jsonOf(finished.bodyAsText())
            assertEquals(sessionId, resultJson.number("sessionId"))
            assertEquals("WALK", resultJson.text("mode"))
            assertEquals("FINISHED", resultJson.text("status"))
            assertTrue(resultJson.text("startedAt").isNotBlank())
            assertTrue(resultJson.text("finishedAt").isNotBlank())
            assertEquals(movedJson.decimal("distanceMeters"), resultJson.decimal("distanceMeters"), 0.0)
            assertEquals(1L, resultJson.number("botsCaught"))
            assertEquals(floor(resultJson.decimal("distanceMeters")).toLong(), resultJson.number("distancePoints"))
            assertEquals(100L, resultJson.number("botPoints"))
            assertEquals(resultJson.number("distancePoints") + 100L, resultJson.number("score"))
            assertEquals(resultJson.number("score"), resultJson.number("totalScore"))
            assertEquals(1L, resultJson.number("gamesPlayed"))
            assertEquals(1L, resultJson.number("botsCaughtTotal"))
            assertEquals(1L, resultJson.number("rank"))
            assertEquals(1L, resultJson.number("totalPlayers"))
            assertEquals("USER_FINISHED", resultJson.text("finishReason"))

            // Idempotent repeat: same JSON result, no extra stats.
            val repeat = client.finishGame(aliceToken, sessionId)
            assertEquals(HttpStatusCode.OK, repeat.status)
            assertEquals(finished.bodyAsText(), repeat.bodyAsText())
            assertEquals(1, repository.statsOf(1L)!!.gamesPlayed)

            val profile = client.get("/api/v1/game/profile") { bearer(aliceToken) }
            assertEquals(HttpStatusCode.OK, profile.status, profile.bodyAsText())
            val profileJson = jsonOf(profile.bodyAsText())
            assertEquals(resultJson.number("totalScore"), profileJson.number("totalScore"))
            assertEquals(resultJson.decimal("distanceMeters"), profileJson.decimal("totalDistanceMeters"), 0.0)
            assertEquals(1L, profileJson.number("botsCaught"))
            assertEquals(1L, profileJson.number("gamesPlayed"))
            assertEquals(1L, profileJson.number("rank"))
            assertEquals(1L, profileJson.number("totalPlayers"))

            // The game session is NOT recorded as a walk.
            val walks = client.get("/api/v1/walks") { bearer(aliceToken) }
            assertEquals(HttpStatusCode.OK, walks.status, walks.bodyAsText())
            assertTrue(jsonOf(walks.bodyAsText()).array("items").isEmpty())
        }

    @Test
    fun `finish accepts final coordinates and outside-city auto-finish returns OUTSIDE_CITY`() =
        testApplication {
            installApp()

            // Final coordinates are processed before the result is built.
            val aliceStarted = client.startGame(aliceToken)
            val aliceSession = jsonOf(aliceStarted.bodyAsText()).number("sessionId")
            val firstBot = jsonOf(aliceStarted.bodyAsText()).stateBots().first()
            val firstBotPoint = GeoPoint(firstBot.decimal("latitude"), firstBot.decimal("longitude"))
            val aliceFinished = client.finishGame(aliceToken, aliceSession, point = firstBotPoint)
            assertEquals(HttpStatusCode.OK, aliceFinished.status, aliceFinished.bodyAsText())
            val aliceResult = jsonOf(aliceFinished.bodyAsText())
            assertEquals(1L, aliceResult.number("botsCaught"))
            assertEquals(100L, aliceResult.number("botPoints"))
            assertEquals("USER_FINISHED", aliceResult.text("finishReason"))
            assertTrue(aliceResult.decimal("distanceMeters") > 100.0)

            // Outside-city: no points, and after 60 s the polling GET auto-finishes.
            val bobStarted = client.startGame(bobToken)
            assertEquals(HttpStatusCode.Created, bobStarted.status, bobStarted.bodyAsText())
            val bobSession = jsonOf(bobStarted.bodyAsText()).number("sessionId")
            val outside = client.sendLocation(bobToken, bobSession, GameTestPoints.OUTSIDE)
            assertEquals(HttpStatusCode.OK, outside.status, outside.bodyAsText())
            assertTrue(jsonOf(outside.bodyAsText()).bool("outsideCity"))
            assertEquals(0L, jsonOf(outside.bodyAsText()).number("botsCaught"))
            assertEquals(0.0, jsonOf(outside.bodyAsText()).decimal("distanceMeters"), 0.0)

            clock.advanceSeconds(60)
            val finalState = client.get("/api/v1/game/sessions/$bobSession") { bearer(bobToken) }
            assertEquals(HttpStatusCode.OK, finalState.status, finalState.bodyAsText())
            assertEquals("FINISHED", jsonOf(finalState.bodyAsText()).text("status"))
            assertTrue(jsonOf(finalState.bodyAsText()).bool("outsideCity"))

            val bobFinished = client.finishGame(bobToken, bobSession, rawBody = "{}")
            assertEquals(HttpStatusCode.OK, bobFinished.status, bobFinished.bodyAsText())
            val bobResult = jsonOf(bobFinished.bodyAsText())
            assertEquals("OUTSIDE_CITY", bobResult.text("finishReason"))
            assertEquals(0L, bobResult.number("distancePoints"))
            assertEquals(0L, bobResult.number("score"))
            assertEquals(1L, bobResult.number("gamesPlayed"))
            assertEquals(0L, bobResult.number("botsCaughtTotal"))
            assertEquals(bobFinished.bodyAsText(), client.finishGame(bobToken, bobSession).bodyAsText())
        }

    @Test
    fun `leaderboard and profile expose ordered entries, me and pagination`() = testApplication {
        installApp()
        val t0 = OffsetDateTime.parse("2026-12-29T08:00:00Z")
        val t1 = OffsetDateTime.parse("2026-12-29T10:00:00Z")
        val t2 = OffsetDateTime.parse("2026-12-29T11:00:00Z")
        val t3 = OffsetDateTime.parse("2026-12-29T09:00:00Z")
        repository.seedStats(1L, "alice", 500, 1_234.5, 2, 2, t2)
        repository.seedStats(2L, "bob", 500, 100.0, 2, 2, t1)
        repository.seedStats(3L, "carol", 500, 200.0, 3, 2, t3)
        repository.seedStats(4L, "dave", 600, 300.0, 0, 1, t0)
        repository.seedStats(5L, "erin", 500, 400.0, 2, 2, t1)

        val board = client.get("/api/v1/game/leaderboard?limit=100") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, board.status, board.bodyAsText())
        val boardJson = jsonOf(board.bodyAsText())
        val items = boardJson.array("items").map { it.jsonObject }
        assertEquals(listOf("dave", "carol", "bob", "erin", "alice"), items.map { it.text("username") })
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), items.map { it.number("rank") })
        assertEquals(listOf(4L, 3L, 2L, 5L, 1L), items.map { it.number("userId") })
        assertEquals(listOf(600L, 500L, 500L, 500L, 500L), items.map { it.number("totalScore") })
        assertEquals(5L, boardJson.number("totalPlayers"))
        val me = boardJson.obj("me")
        assertEquals(5L, me.number("rank"))
        assertEquals(1L, me.number("userId"))
        assertEquals("alice", me.text("username"))
        assertEquals(500L, me.number("totalScore"))
        assertEquals(2L, me.number("botsCaught"))
        assertEquals(2L, me.number("gamesPlayed"))

        // limit trims items only; me stays outside the cut when needed.
        val top2 = jsonOf(client.get("/api/v1/game/leaderboard?limit=2") { bearer(aliceToken) }.bodyAsText())
        assertEquals(listOf("dave", "carol"), top2.array("items").map { it.jsonObject.text("username") })
        assertEquals(5L, top2.obj("me").number("rank"))
        assertEquals(5L, top2.number("totalPlayers"))

        // A login without games is not ranked and has no me row.
        val frankBoard = jsonOf(client.get("/api/v1/game/leaderboard") { bearer(frankToken) }.bodyAsText())
        assertFalse(frankBoard.containsKey("me"))
        assertEquals(5L, frankBoard.number("totalPlayers"))

        val aliceProfile = jsonOf(client.get("/api/v1/game/profile") { bearer(aliceToken) }.bodyAsText())
        assertEquals(500L, aliceProfile.number("totalScore"))
        assertEquals(1_234.5, aliceProfile.decimal("totalDistanceMeters"), 0.0)
        assertEquals(2L, aliceProfile.number("botsCaught"))
        assertEquals(2L, aliceProfile.number("gamesPlayed"))
        assertEquals(5L, aliceProfile.number("rank"))
        assertEquals(5L, aliceProfile.number("totalPlayers"))

        val frankProfile = jsonOf(client.get("/api/v1/game/profile") { bearer(frankToken) }.bodyAsText())
        assertEquals(0L, frankProfile.number("totalScore"))
        assertEquals(0L, frankProfile.number("gamesPlayed"))
        assertFalse(frankProfile.containsKey("rank"))
        assertEquals(5L, frankProfile.number("totalPlayers"))

        // limit validation: 1..100, default 50.
        listOf("?limit=0", "?limit=101", "?limit=abc").forEach { query ->
            val response = client.get("/api/v1/game/leaderboard$query") { bearer(aliceToken) }
            assertEquals(HttpStatusCode.BadRequest, response.status, "query $query: ${response.bodyAsText()}")
            assertEquals("validation_error", jsonOf(response.bodyAsText()).text("error"))
        }
        val defaulted = client.get("/api/v1/game/leaderboard") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, defaulted.status)
        assertEquals(5, jsonOf(defaulted.bodyAsText()).array("items").size)
    }
}
