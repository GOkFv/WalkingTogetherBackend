package com.walkingtogether.features.game

import java.time.OffsetDateTime
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GameGeometryAndRulesTest {

    @Test
    fun `bot roster is fixed and Yuan-3 is purple`() {
        assertEquals(
            listOf("Канашнабл", "Чиболото", "Кракозабрь", "Грандль", "Юань-3"),
            GameRules.BOT_NAMES,
        )
        assertEquals(
            listOf("#E4574C", "#3FA66B", "#3C7DD9", "#F2A33A", "#8B5CF6"),
            GameRules.BOT_COLORS,
        )
        val yuan = GameRules.BOT_NAMES.indexOf("Юань-3")
        assertTrue(yuan >= 0)
        assertEquals("#8B5CF6", GameRules.BOT_COLORS[yuan])
        assertEquals(5, GameRules.BOTS_PER_BATCH)
        assertEquals(30.0, GameRules.CATCH_RADIUS_METERS, 0.0)
        assertEquals(100, GameRules.BOT_POINTS)
    }

    @Test
    fun `speed ranges are walking 4 to 5 and bike 12 to 15 kmh`() {
        assertEquals(4.0..5.0, GameRules.speedRangeKmh(GameMode.WALK))
        assertEquals(12.0..15.0, GameRules.speedRangeKmh(GameMode.BIKE))
        val walk = GameRules.speedRangeKmh(GameMode.WALK)
        val bike = GameRules.speedRangeKmh(GameMode.BIKE)
        assertTrue(walk.start == 4.0 && walk.endInclusive == 5.0)
        assertTrue(bike.start == 12.0 && bike.endInclusive == 15.0)
    }

    @Test
    fun `haversine destination and interpolation are geodesically consistent`() {
        val oneDegree = GeoMath.haversineMeters(59.9, 30.3, 60.9, 30.3)
        assertTrue(oneDegree in 110_000.0..112_000.0, "one degree latitude: $oneDegree")

        val start = GameTestPoints.SPB_CENTER
        val destination = GeoMath.destination(start, 90.0, 1_000.0)
        assertEquals(1_000.0, GeoMath.haversineMeters(start, destination), 1.0)
        assertEquals(90.0, GeoMath.bearingDegrees(start, destination), 1.0)
        assertEquals(20.0, GeoMath.angularDifference(10.0, 350.0), 1e-9)
        assertTrue(GeoMath.angularDifference(10.0, 90.0) > 79.0)

        val path = listOf(start, GeoMath.destination(start, 0.0, 100.0), GeoMath.destination(start, 0.0, 200.0))
        assertEquals(200.0, GeoMath.polylineLengthMeters(path), 1.0)
        val middle = GeoMath.interpolateAlong(path, 100.0)
        assertEquals(100.0, GeoMath.haversineMeters(start, middle), 1.0)
        assertEquals(path.last(), GeoMath.interpolateAlong(path, 10_000.0))
    }

    @Test
    fun `SPb boundary contains the city center and rejects Moscow and far south`() {
        val boundary = CityBoundary.spb()
        assertTrue(boundary.contains(GameTestPoints.SPB_CENTER))
        assertTrue(boundary.contains(59.95, 30.40))
        // Kronstadt is the second polygon of the MultiPolygon.
        assertTrue(boundary.contains(59.674, 30.075))
        assertFalse(boundary.contains(55.7558, 37.6173), "Moscow is not in SPb")
        assertFalse(boundary.contains(GameTestPoints.OUTSIDE), "far south is not in SPb")
        assertFalse(boundary.contains(Double.NaN, 30.0))
    }

    @Test
    fun `scoring floors distance points and gives 100 per caught bot`() {
        assertEquals(111, GameScoring.distancePoints(111.99))
        assertEquals(0, GameScoring.distancePoints(0.99))
        assertEquals(0, GameScoring.distancePoints(-5.0))
        assertEquals(0, GameScoring.distancePoints(Double.NaN))
        assertEquals(200, GameScoring.botPoints(2))
        assertEquals(311, GameScoring.score(111.99, 2))
        assertEquals(0, GameScoring.score(0.0, 0))
    }

    @Test
    fun `ranking orders by score, caught bots, updatedAt and userId`() {
        val t0 = OffsetDateTime.parse("2026-12-29T10:00:00Z")
        val t1 = OffsetDateTime.parse("2026-12-29T11:00:00Z")
        val players = listOf(
            stats(1, "alice", 500, 2, t1),
            stats(2, "bob", 500, 2, t0),
            stats(3, "carol", 500, 3, t0),
            stats(4, "dave", 600, 0, t0),
            stats(5, "erin", 500, 2, t0),
            stats(6, "frank", 9_999, 50, t0, gamesPlayed = 0),
        )
        val ranked = GameScoring.rankPlayers(players)
        assertEquals(listOf(4L, 3L, 2L, 5L, 1L), ranked.map { it.userId })
        assertTrue(ranked.none { it.userId == 6L }, "logins without games are not ranked")
    }

    private fun stats(
        userId: Long,
        username: String,
        totalScore: Long,
        botsCaught: Int,
        updatedAt: OffsetDateTime,
        gamesPlayed: Int = 1,
    ) = GamePlayerStats(
        userId = userId,
        username = username,
        totalScore = totalScore,
        totalDistanceMeters = 0.0,
        botsCaught = botsCaught,
        gamesPlayed = gamesPlayed,
        updatedAt = updatedAt,
    )
}
