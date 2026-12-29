package com.walkingtogether.features.game

import com.walkingtogether.features.routes.OsrmFootRouteService
import com.walkingtogether.features.routes.models.RoutePointInput
import com.walkingtogether.features.routes.models.RoutePreviewRequest
import kotlinx.coroutines.CancellationException

/**
 * Road router used for bot spawns/legs. The real implementation reuses the
 * existing OSRM foot service (`OSRM_URL`); tests inject a deterministic fake.
 */
interface GameRouteRouter {
    /** Returns a road-following path from [from] to [to], or `null` when unavailable. */
    suspend fun route(from: GeoPoint, to: GeoPoint): GameRoute?
}

/**
 * OSRM-foot adapter. Uses the same configured OSRM base as route previews
 * (foot profile, SPb coverage). Any routing failure returns `null`; GameService
 * then falls back to a straight-line leg so an OSRM outage never bricks the game.
 */
class OsrmFootGameRouter(
    private val osrm: OsrmFootRouteService? = null,
) : GameRouteRouter {
    override suspend fun route(from: GeoPoint, to: GeoPoint): GameRoute? {
        val service = osrm ?: return null
        if (!service.isEnabled()) return null
        val preview = try {
            service.preview(
                RoutePreviewRequest(
                    points = listOf(
                        RoutePointInput(latitude = from.lat, longitude = from.lon),
                        RoutePointInput(latitude = to.lat, longitude = to.lon),
                    ),
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        val points = preview.points.map { GeoPoint(lat = it.latitude, lon = it.longitude) }
        if (points.size < 2) return null
        return GameRoute(
            points = points,
            distanceMeters = preview.distanceMeters,
            durationSeconds = preview.durationSeconds,
        )
    }
}

/** DB-free / OSRM-disabled fallback: a straight geodesic leg. */
class StraightLineGameRouter : GameRouteRouter {
    override suspend fun route(from: GeoPoint, to: GeoPoint): GameRoute? {
        val distance = GeoMath.haversineMeters(from, to)
        if (distance <= 0.05) return null
        return GameRoute(points = listOf(from, to), distanceMeters = distance)
    }
}
