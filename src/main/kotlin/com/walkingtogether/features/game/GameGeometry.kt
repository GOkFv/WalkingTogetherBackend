package com.walkingtogether.features.game

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Latitude/longitude pair used by the game engine (lat first, unlike GeoJSON). */
@Serializable
data class GeoPoint(val lat: Double, val lon: Double)

/** Persisted leg polyline of one bot (lat/lon points). */
@Serializable
data class BotLegPath(val points: List<GeoPoint> = emptyList())

/** A road-following path between two points as returned by the router. */
data class GameRoute(
    val points: List<GeoPoint>,
    val distanceMeters: Double,
    val durationSeconds: Double = 0.0,
)

/** Great-circle helpers; distances are metres and bearings clockwise from north. */
object GeoMath {
    const val EARTH_RADIUS_METERS = 6_371_008.8
    private const val DEG_TO_RAD = Math.PI / 180.0
    private const val RAD_TO_DEG = 180.0 / Math.PI

    fun haversineMeters(a: GeoPoint, b: GeoPoint): Double =
        haversineMeters(a.lat, a.lon, b.lat, b.lon)

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = (lat2 - lat1) * DEG_TO_RAD
        val dLon = (lon2 - lon1) * DEG_TO_RAD
        val sLat = sin(dLat / 2.0)
        val sLon = sin(dLon / 2.0)
        val h = sLat * sLat + cos(lat1 * DEG_TO_RAD) * cos(lat2 * DEG_TO_RAD) * sLon * sLon
        return 2.0 * EARTH_RADIUS_METERS * asin(sqrt(min(1.0, max(0.0, h))))
    }

    /** Point reached by travelling [distanceMeters] from [from] on [bearingDegrees]. */
    fun destination(from: GeoPoint, bearingDegrees: Double, distanceMeters: Double): GeoPoint {
        val angularDistance = distanceMeters / EARTH_RADIUS_METERS
        val bearing = normalizeBearing(bearingDegrees) * DEG_TO_RAD
        val lat1 = from.lat * DEG_TO_RAD
        val lon1 = from.lon * DEG_TO_RAD
        val lat2 = asin(
            sin(lat1) * cos(angularDistance) +
                cos(lat1) * sin(angularDistance) * cos(bearing),
        )
        val lon2 = lon1 + atan2(
            sin(bearing) * sin(angularDistance) * cos(lat1),
            cos(angularDistance) - sin(lat1) * sin(lat2),
        )
        var lonDegrees = lon2 * RAD_TO_DEG
        while (lonDegrees > 180.0) lonDegrees -= 360.0
        while (lonDegrees < -180.0) lonDegrees += 360.0
        return GeoPoint(lat2 * RAD_TO_DEG, lonDegrees)
    }

    /** Initial bearing from [from] to [to], 0..360. */
    fun bearingDegrees(from: GeoPoint, to: GeoPoint): Double {
        val lat1 = from.lat * DEG_TO_RAD
        val lat2 = to.lat * DEG_TO_RAD
        val dLon = (to.lon - from.lon) * DEG_TO_RAD
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return normalizeBearing(atan2(y, x) * RAD_TO_DEG)
    }

    fun normalizeBearing(degrees: Double): Double {
        var value = degrees % 360.0
        if (value < 0.0) value += 360.0
        return value
    }

    /** Smallest absolute difference between two bearings, 0..180. */
    fun angularDifference(a: Double, b: Double): Double {
        val diff = abs(normalizeBearing(a) - normalizeBearing(b))
        return if (diff > 180.0) 360.0 - diff else diff
    }

    fun polylineLengthMeters(points: List<GeoPoint>): Double {
        if (points.size < 2) return 0.0
        var total = 0.0
        for (index in 1 until points.size) {
            total += haversineMeters(points[index - 1], points[index])
        }
        return total
    }

    /**
     * Position [distanceMeters] along [points], measured from the first point.
     * Distances beyond the polyline are clamped to its last point.
     */
    fun interpolateAlong(points: List<GeoPoint>, distanceMeters: Double): GeoPoint {
        if (points.isEmpty()) return GeoPoint(0.0, 0.0)
        if (points.size == 1 || distanceMeters <= 0.0) return points.first()
        var remaining = distanceMeters
        for (index in 1 until points.size) {
            val from = points[index - 1]
            val to = points[index]
            val segment = haversineMeters(from, to)
            if (segment <= 0.0) continue
            if (remaining <= segment) {
                val ratio = (remaining / segment).coerceIn(0.0, 1.0)
                return GeoPoint(
                    lat = from.lat + (to.lat - from.lat) * ratio,
                    lon = from.lon + (to.lon - from.lon) * ratio,
                )
            }
            remaining -= segment
        }
        return points.last()
    }
}

/**
 * SPb city boundary loaded from `src/main/resources/game/spb_city_boundary.json`
 * (GeoJSON MultiPolygon, positions are `[lon, lat]`). A point is inside when it
 * lies in an outer ring and not in any hole (ray casting).
 */
class CityBoundary internal constructor(
    private val polygons: List<List<List<GeoPoint>>>,
) {

    fun contains(latitude: Double, longitude: Double): Boolean {
        if (!latitude.isFinite() || !longitude.isFinite()) return false
        val point = GeoPoint(latitude, longitude)
        return polygons.any { rings ->
            if (rings.isEmpty() || !inRing(rings[0], point)) return@any false
            rings.drop(1).none { hole -> inRing(hole, point) }
        }
    }

    fun contains(point: GeoPoint): Boolean = contains(point.lat, point.lon)

    private fun inRing(ring: List<GeoPoint>, point: GeoPoint): Boolean {
        if (ring.size < 3) return false
        var inside = false
        var previous = ring.last()
        for (current in ring) {
            val intersects = (current.lat > point.lat) != (previous.lat > point.lat)
            if (intersects) {
                val crossingLon = (previous.lon - current.lon) *
                    (point.lat - current.lat) / (previous.lat - current.lat) + current.lon
                if (point.lon < crossingLon) inside = !inside
            }
            previous = current
        }
        return inside
    }

    companion object {
        private val spb: CityBoundary by lazy { loadSpb() }

        /** Shared SPb boundary loaded from the bundled GeoJSON resource. */
        fun spb(): CityBoundary = spb

        fun fromGeoJson(raw: String): CityBoundary {
            val parsed = GameJson.decodeFromString(MultiPolygonGeoJson.serializer(), raw)
            val polygons = parsed.coordinates.mapNotNull { polygon ->
                val rings = polygon.mapNotNull { ring ->
                    val points = ring.mapNotNull { position ->
                        if (position.size < 2) return@mapNotNull null
                        val lon = position[0]
                        val lat = position[1]
                        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
                            null
                        } else {
                            GeoPoint(lat = lat, lon = lon)
                        }
                    }
                    points.takeIf { it.size >= 3 }
                }
                rings.takeIf { it.isNotEmpty() }
            }
            return CityBoundary(polygons)
        }

        private fun loadSpb(): CityBoundary {
            val stream = CityBoundary::class.java.getResourceAsStream("/game/spb_city_boundary.json")
                ?: error("Missing /game/spb_city_boundary.json resource")
            val raw = stream.use { it.readBytes().toString(Charsets.UTF_8) }
            return fromGeoJson(raw)
        }
    }
}

@Serializable
private data class MultiPolygonGeoJson(
    val type: String = "",
    val coordinates: List<List<List<List<Double>>>> = emptyList(),
)
