package com.walkingtogether.features.game

import com.walkingtogether.core.http.ApiException
import com.walkingtogether.core.http.ValidationException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.floor
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * DB-free game rules: sessions, scoring, catches, batches, finish idempotency,
 * outside-city handling, profile and leaderboard. OSRM is a straight-line fake.
 */
class GameServiceTest {

    private lateinit var clock: MutableClock
    private lateinit var repository: InMemoryGameRepository
    private lateinit var router: FakeGameRouter
    private lateinit var service: GameService

    private val boundary = CityBoundary.spb()

    @BeforeTest
    fun setUp() {
        clock = MutableClock(Instant.parse("2026-12-29T12:00:00Z"))
        repository = InMemoryGameRepository(
            usernames = mapOf(
                1L to "alice",
                2L to "bob",
                3L to "carol",
                4L to "dave",
                5L to "erin",
                6L to "frank",
                7L to "grace",
            ),
        )
        router = FakeGameRouter()
        service = newService(repository, router)
    }

    private fun newService(
        repo: InMemoryGameRepository,
        gameRouter: GameRouteRouter,
        seed: Int = 4242,
    ) = GameService(
        repository = repo,
        router = gameRouter,
        boundary = boundary,
        clock = clock,
        random = kotlin.random.Random(seed),
        ioDispatcher = Dispatchers.Unconfined,
    )

    private suspend fun startWalk(
        user: Long = 1L,
        mode: String = "WALK",
        point: GeoPoint = GameTestPoints.SPB_CENTER,
    ): StartGameOutcome = service.start(user, StartGameRequest(mode, point.lat, point.lon))

    private suspend fun move(sessionId: Long, point: GeoPoint, user: Long = 1L): GameStateDto =
        service.location(user, sessionId, GameLocationRequest(point.lat, point.lon))

    private suspend fun finish(
        sessionId: Long,
        point: GeoPoint? = null,
        user: Long = 1L,
    ): GameResultDto = service.finish(user, sessionId, FinishGameRequest(point?.lat, point?.lon))

    private fun botPoint(bot: GameBotDto) = GeoPoint(bot.latitude, bot.longitude)

    // -----------------------------------------------------------------------
    // Start / spawn
    // -----------------------------------------------------------------------

    @Test
    fun `start spawns five bots with fixed roster, walking speeds and 150-450 m spawn distance`() =
        runBlocking {
            val outcome = startWalk()
            assertTrue(outcome.created)
            val state = outcome.state
            assertEquals("ACTIVE", state.status)
            assertEquals("WALK", state.mode)
            assertEquals(1, state.batch)
            assertEquals(0.0, state.distanceMeters, 0.0)
            assertEquals(0, state.botsCaught)
            assertEquals(0, state.score)
            assertEquals(30.0, state.catchRadiusMeters, 0.0)
            assertFalse(state.outsideCity)
            assertTrue(state.events.isEmpty())
            assertTrue(state.startedAt.isNotBlank())
            assertNull(state.finishedAt)

            assertEquals(5, state.bots.size)
            assertEquals(GameRules.BOT_NAMES, state.bots.map { it.name })
            assertEquals(GameRules.BOT_COLORS, state.bots.map { it.color })
            state.bots.forEach { bot ->
                assertTrue(bot.id > 0)
                assertTrue(bot.speedKmh in 4.0..5.0, "walk speed ${bot.speedKmh}")
                val distance = GeoMath.haversineMeters(GameTestPoints.SPB_CENTER, botPoint(bot))
                assertTrue(distance in 150.0..450.0, "spawn distance $distance for ${bot.name}")
                assertTrue(boundary.contains(bot.latitude, bot.longitude), "${bot.name} must spawn inside SPb")
            }
            // Spawn points are spread out, not stacked on the user or each other.
            val positions = state.bots.map { botPoint(it) }
            for (i in positions.indices) {
                for (j in i + 1 until positions.size) {
                    assertTrue(
                        GeoMath.haversineMeters(positions[i], positions[j]) >= 40.0,
                        "bots $i and $j spawned too close",
                    )
                }
            }
        }

    @Test
    fun `bike mode uses 12-15 kmh and keeps the same fixed roster`() = runBlocking {
        val outcome = startWalk(user = 2L, mode = "BIKE")
        assertTrue(outcome.created)
        assertEquals("BIKE", outcome.state.mode)
        assertEquals(GameRules.BOT_NAMES, outcome.state.bots.map { it.name })
        assertEquals(GameRules.BOT_COLORS, outcome.state.bots.map { it.color })
        outcome.state.bots.forEach { bot ->
            assertTrue(bot.speedKmh in 12.0..15.0, "bike speed ${bot.speedKmh}")
        }
    }

    @Test
    fun `spawn distance is road-route distance from the user`() = runBlocking {
        // Fake router reports road distance 1.5x the straight line, so an accepted
        // spawn must have straight distance in [100, 300] m.
        val roadRepo = InMemoryGameRepository()
        val roadService = newService(roadRepo, FakeGameRouter(distanceMultiplier = 1.5), seed = 77)
        val outcome = roadService.start(
            1L,
            StartGameRequest("WALK", GameTestPoints.SPB_CENTER.lat, GameTestPoints.SPB_CENTER.lon),
        )
        outcome.state.bots.forEach { bot ->
            val straight = GeoMath.haversineMeters(GameTestPoints.SPB_CENTER, botPoint(bot))
            val road = straight * 1.5
            assertTrue(road in 150.0..450.0, "road spawn distance $road")
            assertTrue(straight in 100.0..300.0, "straight spawn distance $straight")
        }
    }

    @Test
    fun `game still starts when OSRM is unavailable and falls back to straight legs`() = runBlocking {
        val failingRouter = FakeGameRouter(fail = true)
        val fallbackService = newService(InMemoryGameRepository(), failingRouter, seed = 5)
        val outcome = fallbackService.start(
            1L,
            StartGameRequest("WALK", GameTestPoints.SPB_CENTER.lat, GameTestPoints.SPB_CENTER.lon),
        )
        assertTrue(outcome.created)
        assertEquals(5, outcome.state.bots.size)
        assertTrue(failingRouter.calls > 0)
        outcome.state.bots.forEach { bot ->
            val distance = GeoMath.haversineMeters(GameTestPoints.SPB_CENTER, botPoint(bot))
            assertTrue(distance in 150.0..450.0, "fallback spawn distance $distance")
        }
    }

    // -----------------------------------------------------------------------
    // Resume / active / stale
    // -----------------------------------------------------------------------

    @Test
    fun `start resumes the active session instead of creating a second one`() = runBlocking {
        val first = startWalk()
        assertTrue(first.created)
        clock.advanceSeconds(5)

        val resumed = startWalk()
        assertFalse(resumed.created)
        assertEquals(first.state.sessionId, resumed.state.sessionId)
        assertEquals(1, repository.sessions().size)

        val active = service.active(1L)
        assertNotNull(active)
        assertEquals(first.state.sessionId, active.sessionId)

        // Another user gets an independent session.
        val bob = startWalk(user = 2L)
        assertTrue(bob.created)
        assertNotEquals(first.state.sessionId, bob.state.sessionId)
        assertEquals(2, repository.sessions().size)

        // An existing active session may be resumed even when the caller reports
        // outside-city coordinates (the client needs the state to show the warning).
        val resumedFromOutside = service.start(
            1L,
            StartGameRequest("WALK", GameTestPoints.OUTSIDE.lat, GameTestPoints.OUTSIDE.lon),
        )
        assertFalse(resumedFromOutside.created)
        assertEquals(first.state.sessionId, resumedFromOutside.state.sessionId)

        // After finishing, active is empty and the next start is a fresh session.
        finish(first.state.sessionId)
        assertNull(service.active(1L))
        val next = startWalk()
        assertTrue(next.created)
        assertNotEquals(first.state.sessionId, next.state.sessionId)
        assertEquals(3, repository.sessions().size)
    }

    @Test
    fun `start outside SPb is rejected with outside_game_zone and creates nothing`() = runBlocking {
        val error = assertFailsWith<ApiException> {
            service.start(
                1L,
                StartGameRequest("WALK", GameTestPoints.OUTSIDE.lat, GameTestPoints.OUTSIDE.lon),
            )
        }
        assertEquals(HttpStatusCode.BadRequest, error.status)
        assertEquals("outside_game_zone", error.errorCode)
        assertTrue(repository.sessions().isEmpty())

        assertFailsWith<ValidationException> {
            service.start(1L, StartGameRequest("SWIM", GameTestPoints.SPB_CENTER.lat, GameTestPoints.SPB_CENTER.lon))
        }
        assertFailsWith<ValidationException> { service.start(1L, StartGameRequest("WALK", null, null)) }
        assertFailsWith<ValidationException> {
            service.start(1L, StartGameRequest("WALK", 91.0, 30.0))
        }
        assertTrue(repository.sessions().isEmpty())
    }

    @Test
    fun `active session older than 6 hours is auto-finished before active or start`() = runBlocking {
        val first = startWalk()
        clock.advanceSeconds(6 * 3600 + 1)

        // `active` finalizes the stale session (USER_FINISHED, the only non-outside reason).
        assertNull(service.active(1L))
        assertEquals(1, repository.statsOf(1L)!!.gamesPlayed)
        assertEquals("USER_FINISHED", repository.sessions().single().finishReason)

        // A new start opens a fresh session.
        val second = startWalk()
        assertTrue(second.created)
        assertNotEquals(first.state.sessionId, second.state.sessionId)

        // Stale auto-finish also happens directly from start.
        clock.advanceSeconds(6 * 3600 + 1)
        val third = startWalk()
        assertTrue(third.created)
        assertNotEquals(second.state.sessionId, third.state.sessionId)
        assertEquals(2, repository.statsOf(1L)!!.gamesPlayed)
        assertEquals(3, repository.sessions().size)
    }

    // -----------------------------------------------------------------------
    // Location distance / catches / batches
    // -----------------------------------------------------------------------

    @Test
    fun `location adds haversine distance, floors points and never rejects fast movement`() = runBlocking {
        val started = startWalk()
        val id = started.state.sessionId

        val p1 = GameTestPoints.northOf(GameTestPoints.SPB_CENTER, 100.0)
        val s1 = move(id, p1)
        assertFalse(s1.outsideCity)
        assertTrue(s1.events.isEmpty())
        assertEquals(0, s1.botsCaught)
        assertEquals(5, s1.bots.size)
        assertEquals(100.0, s1.distanceMeters, 1.0)
        assertEquals(floor(s1.distanceMeters).toInt(), s1.score)

        // A 5 km jump between two in-city points is accepted without any speed check.
        val p2 = GameTestPoints.northOf(GameTestPoints.SPB_CENTER, 5_000.0)
        assertTrue(boundary.contains(p2), "test point must be inside SPb")
        val s2 = move(id, p2)
        val expected = s1.distanceMeters + GeoMath.haversineMeters(p1, p2)
        assertEquals(expected, s2.distanceMeters, 0.5)
        assertTrue(s2.distanceMeters > 4_000.0)
        assertEquals(0, s2.botsCaught)
        assertEquals(floor(s2.distanceMeters).toInt(), s2.score)
        assertTrue(s2.events.isEmpty())

        // GET state never adds distance or catches.
        val polled = service.state(1L, id)
        assertEquals(s2.distanceMeters, polled.distanceMeters, 0.0)
        assertEquals(s2.score, polled.score)
        assertTrue(polled.events.isEmpty())
    }

    @Test
    fun `polling advances bots from elapsed time and survives a long gap without user points`() =
        runBlocking {
            val started = startWalk()
            val id = started.state.sessionId
            val before = started.state.bots.associate { it.id to botPoint(it) }

            clock.advanceSeconds(60)
            val moved = service.state(1L, id)
            assertEquals(0.0, moved.distanceMeters, 0.0)
            assertTrue(moved.events.isEmpty())
            assertEquals(5, moved.bots.size)
            assertTrue(
                moved.bots.any { bot ->
                    GeoMath.haversineMeters(before.getValue(bot.id), botPoint(bot)) > 1.0
                },
                "bots must move along their legs as time passes",
            )
            moved.bots.forEach { bot ->
                assertTrue(boundary.contains(bot.latitude, bot.longitude))
            }

            // A long gap is fast-forwarded (no unbounded leg replay) and stays playable.
            clock.advanceSeconds(3600)
            val afterGap = service.state(1L, id)
            assertEquals("ACTIVE", afterGap.status)
            assertEquals(0.0, afterGap.distanceMeters, 0.0)
            assertEquals(5, afterGap.bots.size)
            assertTrue(afterGap.events.isEmpty())
            afterGap.bots.forEach { bot ->
                assertTrue(boundary.contains(bot.latitude, bot.longitude))
            }

            // And a catch still works after the gap.
            val target = afterGap.bots.first()
            val caught = move(id, botPoint(target))
            assertEquals(1, caught.botsCaught)
            assertEquals(4, caught.bots.size)
            assertEquals(GameEventType.BOT_CAUGHT, caught.events.single().type)
        }

    @Test
    fun `location catches a bot inside 30 m, removes it and reports BOT_CAUGHT`() = runBlocking {
        val started = startWalk()
        val id = started.state.sessionId
        val bot = started.state.bots.first()
        val botLocation = botPoint(bot)

        val state = move(id, botLocation)
        assertEquals(1, state.botsCaught)
        assertEquals(4, state.bots.size)
        assertTrue(state.bots.none { it.id == bot.id })
        assertEquals(4, state.bots.map { it.id }.distinct().size)

        val event = state.events.single()
        assertEquals(GameEventType.BOT_CAUGHT, event.type)
        assertEquals(bot.id, event.botId)
        assertEquals(bot.name, event.botName)
        assertEquals(100, event.points)
        assertEquals(1, event.batch)

        val expectedDistance = GeoMath.haversineMeters(GameTestPoints.SPB_CENTER, botLocation)
        assertEquals(expectedDistance, state.distanceMeters, 0.5)
        assertEquals(floor(state.distanceMeters).toInt() + 100, state.score)

        // Polling afterwards returns the caught bot removed and no repeated events.
        val polled = service.state(1L, id)
        assertTrue(polled.events.isEmpty())
        assertEquals(1, polled.botsCaught)
        assertEquals(4, polled.bots.size)
        assertTrue(polled.bots.none { it.id == bot.id })
    }

    @Test
    fun `catching all five in a batch immediately spawns batch two with the same roster`() = runBlocking {
        val started = startWalk()
        val id = started.state.sessionId
        val firstBatchIds = started.state.bots.map { it.id }.toSet()
        var state = started.state

        for (caught in 1..4) {
            val bot = state.bots.first()
            state = move(id, botPoint(bot))
            assertEquals(caught, state.botsCaught)
            assertEquals(5 - caught, state.bots.size)
            assertEquals(1, state.batch)
            val event = state.events.single()
            assertEquals(GameEventType.BOT_CAUGHT, event.type)
            assertEquals(bot.id, event.botId)
            assertEquals(100, event.points)
            assertEquals(1, event.batch)
        }

        val lastBot = state.bots.single()
        val lastPosition = botPoint(lastBot)
        state = move(id, lastPosition)

        assertEquals(5, state.botsCaught)
        assertEquals(2, state.batch)
        assertEquals(5, state.bots.size)
        assertEquals(2, state.events.size)
        assertEquals(GameEventType.BOT_CAUGHT, state.events[0].type)
        assertEquals(lastBot.id, state.events[0].botId)
        assertEquals(lastBot.name, state.events[0].botName)
        assertEquals(100, state.events[0].points)
        val batchEvent = state.events[1]
        assertEquals(GameEventType.NEW_BATCH, batchEvent.type)
        assertEquals(2, batchEvent.batch)
        assertEquals(0, batchEvent.points)

        // Names/colors are reused in the same order; ids are fresh and unique.
        assertEquals(GameRules.BOT_NAMES, state.bots.map { it.name })
        assertEquals(GameRules.BOT_COLORS, state.bots.map { it.color })
        assertTrue(state.bots.none { it.id in firstBatchIds })
        assertEquals(5, state.bots.map { it.id }.distinct().size)
        assertTrue(state.bots.all { it.speedKmh in 4.0..5.0 })
        // The next batch spawns around the user's current position.
        state.bots.forEach { bot ->
            val distance = GeoMath.haversineMeters(lastPosition, botPoint(bot))
            assertTrue(distance in 150.0..450.0, "new batch spawn distance $distance")
            assertTrue(boundary.contains(bot.latitude, bot.longitude))
        }
        // Bot points are cumulative across batches: 5 * 100.
        assertTrue(state.score >= 500)
        assertEquals(floor(state.distanceMeters).toInt() + 500, state.score)

        // GET state keeps batch 2 and does not re-emit events.
        val polled = service.state(1L, id)
        assertTrue(polled.events.isEmpty())
        assertEquals(2, polled.batch)
        assertEquals(5, polled.botsCaught)
        assertEquals(5, polled.bots.size)
    }

    // -----------------------------------------------------------------------
    // Finish / idempotency
    // -----------------------------------------------------------------------

    @Test
    fun `finish is idempotent, never double-adds stats and returns the stored result`() = runBlocking {
        val started = startWalk()
        val id = started.state.sessionId
        clock.advanceSeconds(20)
        val p = GameTestPoints.northOf(GameTestPoints.SPB_CENTER, 100.0)
        move(id, p)
        clock.advanceSeconds(10)

        val result = finish(id)
        assertEquals(id, result.sessionId)
        assertEquals("FINISHED", result.status)
        assertEquals("WALK", result.mode)
        assertEquals("USER_FINISHED", result.finishReason)
        assertEquals(started.state.startedAt, result.startedAt)
        assertTrue(result.finishedAt.isNotBlank())
        assertEquals(100.0, result.distanceMeters, 1.0)
        assertEquals(0, result.botsCaught)
        assertEquals(floor(result.distanceMeters).toInt(), result.distancePoints)
        assertEquals(0, result.botPoints)
        assertEquals(result.distancePoints, result.score)
        assertEquals(result.score.toLong(), result.totalScore)
        assertEquals(1, result.gamesPlayed)
        assertEquals(0, result.botsCaughtTotal)
        assertEquals(1, result.rank)
        assertEquals(1, result.totalPlayers)

        // Repeat finish (with or without coordinates) returns the identical snapshot.
        assertEquals(result, finish(id))
        clock.advanceSeconds(5)
        assertEquals(result, finish(id, GameTestPoints.northOf(GameTestPoints.SPB_CENTER, 2_000.0)))

        val stats = repository.statsOf(1L)!!
        assertEquals(1, stats.gamesPlayed)
        assertEquals(result.totalScore, stats.totalScore)
        assertEquals(result.distanceMeters, stats.totalDistanceMeters, 0.0)
        assertEquals(0, stats.botsCaught)

        val profile = service.profile(1L)
        assertEquals(result.totalScore, profile.totalScore)
        assertEquals(result.distanceMeters, profile.totalDistanceMeters, 0.0)
        assertEquals(0, profile.botsCaught)
        assertEquals(1, profile.gamesPlayed)
        assertEquals(1, profile.rank)
        assertEquals(1, profile.totalPlayers)

        assertNull(service.active(1L))
        val finalState = service.state(1L, id)
        assertEquals("FINISHED", finalState.status)
        assertTrue(finalState.events.isEmpty())
        assertEquals(result.distanceMeters, finalState.distanceMeters, 0.0)
        assertEquals(result.finishedAt, finalState.finishedAt)
    }

    @Test
    fun `finish with final coordinates processes the last location, distance and catch first`() =
        runBlocking {
            val started = startWalk()
            val id = started.state.sessionId
            val bot = started.state.bots.first()
            val botLocation = botPoint(bot)

            val result = finish(id, botLocation)
            assertEquals("FINISHED", result.status)
            assertEquals("USER_FINISHED", result.finishReason)
            assertEquals(1, result.botsCaught)
            assertEquals(100, result.botPoints)
            val expectedDistance = GeoMath.haversineMeters(GameTestPoints.SPB_CENTER, botLocation)
            assertEquals(expectedDistance, result.distanceMeters, 0.5)
            assertEquals(floor(result.distanceMeters).toInt(), result.distancePoints)
            assertEquals(result.distancePoints + 100, result.score)
            assertEquals(1, repository.statsOf(1L)!!.botsCaught)
            assertEquals(1, repository.statsOf(1L)!!.gamesPlayed)
        }

    @Test
    fun `finish with only one coordinate is rejected and the session stays active`() = runBlocking {
        val started = startWalk()
        val id = started.state.sessionId
        assertFailsWith<ValidationException> {
            service.finish(1L, id, FinishGameRequest(latitude = 59.9343, longitude = null))
        }
        assertNotNull(service.active(1L))
        assertEquals("USER_FINISHED", finish(id).finishReason)
    }

    @Test
    fun `finish result rank is computed after adding this game to the leaderboard`() = runBlocking {
        repository.seedStats(
            userId = 2L,
            username = "bob",
            totalScore = 10_000,
            totalDistanceMeters = 9_000.0,
            botsCaught = 3,
            gamesPlayed = 1,
            updatedAt = OffsetDateTime.parse("2026-12-29T11:00:00Z"),
        )
        val started = startWalk()
        val result = finish(started.state.sessionId)
        assertEquals(2, result.rank)
        assertEquals(2, result.totalPlayers)
        assertEquals(result.score.toLong(), result.totalScore)
        assertEquals(1, result.gamesPlayed)

        val profile = service.profile(1L)
        assertEquals(2, profile.rank)
        assertEquals(2, profile.totalPlayers)
        assertEquals(result.totalScore, profile.totalScore)
    }

    // -----------------------------------------------------------------------
    // Outside city / auto-finish
    // -----------------------------------------------------------------------

    @Test
    fun `outside-city points add no distance and no catches`() = runBlocking {
        val started = startWalk()
        val id = started.state.sessionId

        val outside = move(id, GameTestPoints.OUTSIDE)
        assertTrue(outside.outsideCity)
        assertEquals("ACTIVE", outside.status)
        assertEquals(0.0, outside.distanceMeters, 0.0)
        assertEquals(0, outside.botsCaught)
        assertEquals(0, outside.score)
        assertEquals(5, outside.bots.size)
        assertTrue(outside.events.isEmpty())

        clock.advanceSeconds(30)
        val stillOutside = move(id, GeoPoint(GameTestPoints.OUTSIDE.lat + 0.001, GameTestPoints.OUTSIDE.lon))
        assertTrue(stillOutside.outsideCity)
        assertEquals("ACTIVE", stillOutside.status)
        assertEquals(0.0, stillOutside.distanceMeters, 0.0)
        assertEquals(0, stillOutside.botsCaught)
        assertEquals(0, stillOutside.score)
    }

    @Test
    fun `re-entering the city clears the outside timer and only a full 60 s outside ends the game`() =
        runBlocking {
            val started = startWalk()
            val id = started.state.sessionId

            move(id, GameTestPoints.OUTSIDE)
            clock.advanceSeconds(30)
            val backInside = move(id, GameTestPoints.SPB_CENTER)
            assertFalse(backInside.outsideCity)
            assertEquals("ACTIVE", backInside.status)
            assertEquals(0.0, backInside.distanceMeters, 0.0)

            move(id, GameTestPoints.OUTSIDE)
            clock.advanceSeconds(30)
            val thirtySecondsOutside = move(id, GameTestPoints.OUTSIDE)
            assertEquals("ACTIVE", thirtySecondsOutside.status)
            assertTrue(thirtySecondsOutside.outsideCity)

            clock.advanceSeconds(31)
            val finished = move(id, GameTestPoints.OUTSIDE)
            assertEquals("FINISHED", finished.status)
            assertTrue(finished.outsideCity)
            assertNotNull(finished.finishedAt)
            assertTrue(finished.events.isEmpty())

            val result = finish(id)
            assertEquals("OUTSIDE_CITY", result.finishReason)
            assertEquals(0, result.botsCaught)
            assertEquals(0.0, result.distanceMeters, 0.0)
            assertEquals(0, result.score)
            assertEquals(1, result.gamesPlayed)
            assertEquals(1, repository.statsOf(1L)!!.gamesPlayed)
            assertEquals(result, finish(id))
        }

    @Test
    fun `60 s outside auto-finishes on polling with OUTSIDE_CITY and finalizes stats once`() =
        runBlocking {
            val started = startWalk()
            val id = started.state.sessionId
            move(id, GameTestPoints.OUTSIDE)
            clock.advanceSeconds(60)

            // No further location was submitted: polling detects the elapsed timer.
            val state = service.state(1L, id)
            assertEquals("FINISHED", state.status)
            assertTrue(state.outsideCity)
            assertTrue(state.events.isEmpty())
            assertNull(service.active(1L))

            val result = finish(id)
            assertEquals("OUTSIDE_CITY", result.finishReason)
            assertEquals(1, result.gamesPlayed)
            assertEquals(1, repository.statsOf(1L)!!.gamesPlayed)
            assertEquals(result, finish(id))
        }

    // -----------------------------------------------------------------------
    // Profile / leaderboard
    // -----------------------------------------------------------------------

    @Test
    fun `profile and leaderboard order by score, caught bots, updatedAt and userId`() = runBlocking {
        val t0 = OffsetDateTime.parse("2026-12-29T08:00:00Z")
        val t1 = OffsetDateTime.parse("2026-12-29T10:00:00Z")
        val t2 = OffsetDateTime.parse("2026-12-29T11:00:00Z")
        val t3 = OffsetDateTime.parse("2026-12-29T09:00:00Z")
        repository.seedStats(1L, "alice", 500, 1_234.5, 2, 2, t2)
        repository.seedStats(2L, "bob", 500, 100.0, 2, 2, t1)
        repository.seedStats(3L, "carol", 500, 200.0, 3, 2, t3)
        repository.seedStats(4L, "dave", 600, 300.0, 0, 1, t0)
        repository.seedStats(5L, "erin", 500, 400.0, 2, 2, t1)
        // A stats row without games (should not be ranked) and a login without stats.
        repository.seedStats(7L, "grace", 9_999, 0.0, 50, 0, t0)

        val board = service.leaderboard(1L, 100)
        assertEquals(listOf("dave", "carol", "bob", "erin", "alice"), board.items.map { it.username })
        assertEquals(listOf(1, 2, 3, 4, 5), board.items.map { it.rank })
        assertEquals(listOf(4L, 3L, 2L, 5L, 1L), board.items.map { it.userId })
        assertEquals(5, board.totalPlayers)
        val me = board.me
        assertNotNull(me)
        assertEquals(5, me.rank)
        assertEquals(1L, me.userId)
        assertEquals(500L, me.totalScore)
        assertEquals(2, me.botsCaught)
        assertEquals(2, me.gamesPlayed)

        // limit only trims items; `me` is still returned when outside the cut.
        val top2 = service.leaderboard(1L, 2)
        assertEquals(listOf("dave", "carol"), top2.items.map { it.username })
        assertEquals(5, top2.totalPlayers)
        assertNotNull(top2.me)
        assertEquals(5, top2.me!!.rank)

        // A user without games is not ranked and has no `me` row.
        val frankBoard = service.leaderboard(6L, 100)
        assertNull(frankBoard.me)
        assertEquals(5, frankBoard.totalPlayers)
        val graceBoard = service.leaderboard(7L, 100)
        assertNull(graceBoard.me)

        val aliceProfile = service.profile(1L)
        assertEquals(500L, aliceProfile.totalScore)
        assertEquals(1_234.5, aliceProfile.totalDistanceMeters, 0.0)
        assertEquals(2, aliceProfile.botsCaught)
        assertEquals(2, aliceProfile.gamesPlayed)
        assertEquals(5, aliceProfile.rank)
        assertEquals(5, aliceProfile.totalPlayers)

        val frankProfile = service.profile(6L)
        assertEquals(0L, frankProfile.totalScore)
        assertEquals(0.0, frankProfile.totalDistanceMeters, 0.0)
        assertEquals(0, frankProfile.botsCaught)
        assertEquals(0, frankProfile.gamesPlayed)
        assertNull(frankProfile.rank)
        assertEquals(5, frankProfile.totalPlayers)

        val graceProfile = service.profile(7L)
        assertEquals(0L, graceProfile.totalScore, "gamesPlayed=0 rows are ignored")
        assertEquals(0, graceProfile.gamesPlayed)
        assertNull(graceProfile.rank)
        assertEquals(5, graceProfile.totalPlayers)
    }
}
