package com.walkingtogether.features.game

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** Controllable UTC clock for deterministic game/bot/outside tests. */
class MutableClock(var current: Instant) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
    override fun instant(): Instant = current

    fun advanceSeconds(seconds: Long) {
        current = current.plusSeconds(seconds)
    }

    fun advanceMillis(millis: Long) {
        current = current.plusMillis(millis)
    }
}

/**
 * Deterministic [GameRouteRouter] for tests: a straight path [from, to] whose
 * reported road distance is `haversine * distanceMultiplier` (use 1.5 to emulate
 * road distance longer than the straight line). [fail] emulates an OSRM outage.
 */
class FakeGameRouter(
    private val distanceMultiplier: Double = 1.0,
    private val fail: Boolean = false,
) : GameRouteRouter {
    var calls: Int = 0
        private set

    override suspend fun route(from: GeoPoint, to: GeoPoint): GameRoute? {
        calls++
        if (fail) return null
        val straight = GeoMath.haversineMeters(from, to)
        return GameRoute(
            points = listOf(from, to),
            distanceMeters = straight * distanceMultiplier,
        )
    }
}

object GameTestPoints {
    /** Nevsky Prospekt area, inside the bundled SPb boundary. */
    val SPB_CENTER = GeoPoint(59.9343, 30.3351)

    /** Far outside SPb (south of the city). */
    val OUTSIDE = GeoPoint(59.0, 30.0)

    fun northOf(point: GeoPoint, meters: Double): GeoPoint =
        GeoMath.destination(point, 0.0, meters)

    fun eastOf(point: GeoPoint, meters: Double): GeoPoint =
        GeoMath.destination(point, 90.0, meters)
}
