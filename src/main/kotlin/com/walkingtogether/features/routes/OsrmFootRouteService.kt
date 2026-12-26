package com.walkingtogether.features.routes

import com.walkingtogether.core.http.ApiException
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.features.routes.models.RoutePointInput
import com.walkingtogether.features.routes.models.RoutePreviewPoint
import com.walkingtogether.features.routes.models.RoutePreviewRequest
import com.walkingtogether.features.routes.models.RoutePreviewResponse
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Locale

/**
 * Walking directions for the route-creation screen through the backend's own
 * OSRM foot instance (`http://osrm:5000`). The public demo OSRM used before has
 * a car profile, even when the URL says `/foot/`, which produced car-like lines
 * between pedestrian control points.
 */
class OsrmFootRouteService(
    private val baseUrl: String?,
    private val httpClient: HttpClient = defaultHttpClient(),
    private val timeout: Duration = Duration.ofSeconds(12),
) {
    private val base: String? = baseUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }

    fun isEnabled(): Boolean = base != null

    suspend fun preview(request: RoutePreviewRequest): RoutePreviewResponse =
        withContext(Dispatchers.IO) {
            val points = request.points
            if (points.size !in MIN_POINTS..MAX_POINTS) {
                throw ValidationException("Route preview requires 2–$MAX_POINTS points")
            }
            for (point in points) {
                if (!point.latitude.isFinite() || point.latitude !in -90.0..90.0 ||
                    !point.longitude.isFinite() || point.longitude !in -180.0..180.0
                ) {
                    throw ValidationException("Invalid route preview coordinate")
                }
            }
            val configuredBase = base ?: throw ApiException(
                HttpStatusCode.ServiceUnavailable,
                "route_preview_unavailable",
                "Построение пешего маршрута временно недоступно",
            )
            val coordinates = points.joinToString(";") { point ->
                "${format(point.longitude, 6)},${format(point.latitude, 6)}"
            }
            val requestUrl = runCatching {
                URI.create(
                    "$configuredBase/route/v1/foot/$coordinates" +
                        "?overview=full&geometries=geojson&steps=false"
                )
            }.getOrElse {
                throw ApiException(
                    HttpStatusCode.ServiceUnavailable,
                    "route_preview_unavailable",
                    "Построение пешего маршрута временно недоступно",
                )
            }
            val response = try {
                httpClient.send(
                    HttpRequest.newBuilder(requestUrl)
                        .timeout(timeout)
                        .header("Accept", "application/json")
                        .GET()
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw unavailable()
            } catch (_: Exception) {
                throw unavailable()
            }
            if (response.statusCode() !in 200..299) throw unavailable()
            val parsed = runCatching {
                json.decodeFromString<OsrmRouteResponse>(response.body())
            }.getOrNull() ?: throw unavailable()
            if (parsed.code != "Ok") throw unavailable()
            val route = parsed.routes.firstOrNull() ?: throw unavailable()
            val responsePoints = route.geometry.coordinates.mapNotNull { pair ->
                if (pair.size < 2) return@mapNotNull null
                val longitude = pair[0]
                val latitude = pair[1]
                if (!latitude.isFinite() || !longitude.isFinite() ||
                    latitude !in -90.0..90.0 || longitude !in -180.0..180.0
                ) {
                    null
                } else {
                    RoutePreviewPoint(latitude = latitude, longitude = longitude)
                }
            }
            if (responsePoints.size < 2) throw unavailable()
            RoutePreviewResponse(
                points = responsePoints,
                distanceMeters = route.distance,
                durationSeconds = route.duration,
            )
        }

    private fun unavailable() = ApiException(
        HttpStatusCode.ServiceUnavailable,
        "route_preview_unavailable",
        "Построение пешего маршрута временно недоступно",
    )

    private fun format(value: Double, digits: Int): String =
        String.format(Locale.US, "%.${digits}f", value)

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private companion object {
        const val MIN_POINTS = 2
        const val MAX_POINTS = 25

        fun defaultHttpClient(): HttpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build()
    }
}

@Serializable
private data class OsrmRouteResponse(
    val code: String = "",
    val routes: List<OsrmRoute> = emptyList(),
)

@Serializable
private data class OsrmRoute(
    val distance: Double = 0.0,
    val duration: Double = 0.0,
    val geometry: OsrmGeometry = OsrmGeometry(),
)

@Serializable
private data class OsrmGeometry(
    val coordinates: List<List<Double>> = emptyList(),
)
