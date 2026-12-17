package com.walkingtogether.features.walks

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToLong

/** OSRM is not configured/available or returned an unusable response. */
class MapMatchingException(message: String) : RuntimeException(message)

/**
 * Calls the `match` service of a self-hosted OSRM with the foot profile.
 *
 * The server is an internal Docker service (`http://osrm:5000`), never exposed
 * publicly: the backend is the only caller and enforces walk ownership.
 *
 * One request accepts at most [WalkMapMatchingPlanner.MAX_POINTS_PER_REQUEST]
 * points. The caller has already split the track at GPS breaks and downsampled
 * each continuous run. OSRM returns road-following geometry including the
 * vertices between matched points; timestamps for those vertices are
 * interpolated by distance along the matched line from the tracepoints.
 */
class OsrmFootMapMatcher(
    baseUrl: String,
    private val httpClient: HttpClient = defaultHttpClient(),
    private val timeout: Duration = Duration.ofSeconds(15),
) : WalkMapMatcher {

    private val base: String = baseUrl.trim().trimEnd('/')
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    init {
        require(base.startsWith("http://") || base.startsWith("https://")) {
            "OSRM_URL must start with http:// or https://"
        }
    }

    override suspend fun match(points: List<MapMatchInputPoint>): List<MapMatchRun> =
        withContext(Dispatchers.IO) {
            if (points.size < 2) return@withContext emptyList()
            if (points.size > WalkMapMatchingPlanner.MAX_POINTS_PER_REQUEST) {
                throw MapMatchingException("Too many points for one OSRM match request")
            }
            val request = try {
                HttpRequest.newBuilder(URI.create(buildUrl(points)))
                    .timeout(timeout)
                    .header("Accept", "application/json")
                    .GET()
                    .build()
            } catch (_: IllegalArgumentException) {
                throw MapMatchingException("Invalid OSRM_URL")
            }
            val response = try {
                httpClient.send(request, HttpResponse.BodyHandlers.ofString())
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw MapMatchingException("OSRM request interrupted")
            } catch (e: Exception) {
                throw MapMatchingException("OSRM request failed: ${e.javaClass.simpleName}")
            }
            if (response.statusCode() !in 200..299) {
                // OSRM answers 400 with a JSON code when a run is far from any
                // routable way: that is "no match for this run", not an outage.
                val code = runCatching {
                    json.decodeFromString<OsrmResponse>(response.body()).code
                }.getOrNull()
                if (isNoMatchCode(code)) return@withContext emptyList()
                throw MapMatchingException("OSRM returned HTTP ${response.statusCode()}")
            }
            parseResponse(response.body(), points)
        }

    /** `lon,lat;lon,lat…` (OSRM order), per-point radius heuristic in metres. */
    internal fun buildUrl(points: List<MapMatchInputPoint>): String {
        val coords = points.joinToString(";") { point ->
            "${format(point.longitude, 6)},${format(point.latitude, 6)}"
        }
        val radiuses = points.joinToString(";") { point ->
            format(radiusMeters(point.accuracyMeters), 1)
        }
        return "$base/match/v1/foot/$coords" +
            "?geometries=geojson&overview=full&gaps=ignore&tidy=false&radiuses=$radiuses"
    }

    /**
     * Search radius for the matcher: 10–20 m. Wider radii (30 m) made OSRM's
     * matching on dense footpath areas pathologically slow on the 1-vCPU server.
     * Rows without accuracy get a middle value of 15 m.
     */
    internal fun radiusMeters(accuracyMeters: Double?): Double =
        (accuracyMeters?.takeIf { it.isFinite() && it > 0.0 } ?: DEFAULT_ACCURACY_METERS)
            .coerceIn(MIN_RADIUS_METERS, MAX_RADIUS_METERS)

    internal fun parseResponse(body: String, input: List<MapMatchInputPoint>): List<MapMatchRun> {
        val response = try {
            json.decodeFromString<OsrmResponse>(body)
        } catch (_: Exception) {
            throw MapMatchingException("OSRM returned invalid JSON")
        }
        if (isNoMatchCode(response.code)) return emptyList()
        if (response.code != "Ok") throw MapMatchingException("OSRM code=${response.code.take(40)}")

        val result = ArrayList<MapMatchRun>()
        for ((matchingIndex, matching) in response.matchings.withIndex()) {
            val coords = matching.geometry?.coordinates.orEmpty()
            val geometry = coords.mapNotNull { pair ->
                if (pair.size < 2) return@mapNotNull null
                val lon = pair[0]
                val lat = pair[1]
                if (!lon.isFinite() || !lat.isFinite()) return@mapNotNull null
                GeoPoint(latitude = lat, longitude = lon)
            }
            if (geometry.size < 2) continue

            val anchors = ArrayList<Pair<Int, Long>>()
            for (inputIndex in input.indices) {
                val tracepoint = response.tracepoints.getOrNull(inputIndex) ?: continue
                if (tracepoint.matchingIndex != matchingIndex) continue
                val location = tracepoint.location
                if (location.size < 2) continue
                val vertex = nearestVertex(geometry, location[1], location[0]) ?: continue
                anchors.add(vertex to input[inputIndex].timeMillis)
            }
            if (anchors.isEmpty()) continue
            anchors.sortBy { it.first }

            // Several tracepoints can snap to the same vertex: keep the latest time.
            val merged = ArrayList<Pair<Int, Long>>()
            for (anchor in anchors) {
                val previous = merged.lastOrNull()
                if (previous != null && previous.first == anchor.first) {
                    merged[merged.size - 1] = anchor.first to maxOf(previous.second, anchor.second)
                } else {
                    merged.add(anchor)
                }
            }

            val times = interpolateTimes(geometry, merged)
            val samples = geometry.mapIndexed { index, point ->
                MapMatchSample(point.latitude, point.longitude, times[index])
            }
            result.add(MapMatchRun(samples, matching.confidence.coerceIn(0.0, 1.0)))
        }
        return result
    }

    private fun interpolateTimes(
        geometry: List<GeoPoint>,
        anchors: List<Pair<Int, Long>>,
    ): LongArray {
        val times = LongArray(geometry.size)
        val first = anchors.first()
        val last = anchors.last()
        for (i in 0..first.first) times[i] = first.second
        for (i in last.first until times.size) times[i] = last.second

        val cumulative = DoubleArray(geometry.size)
        for (i in 1 until geometry.size) {
            cumulative[i] = cumulative[i - 1] + TrackQualityCalculator.greatCircleMeters(
                geometry[i - 1].latitude,
                geometry[i - 1].longitude,
                geometry[i].latitude,
                geometry[i].longitude,
            )
        }
        for (index in 0 until anchors.size - 1) {
            val (fromVertex, fromTime) = anchors[index]
            val (toVertex, toTime) = anchors[index + 1]
            times[fromVertex] = fromTime
            times[toVertex] = toTime
            val totalMeters = cumulative[toVertex] - cumulative[fromVertex]
            for (vertex in fromVertex + 1 until toVertex) {
                val fraction = if (totalMeters > 1e-6) {
                    (cumulative[vertex] - cumulative[fromVertex]) / totalMeters
                } else {
                    (vertex - fromVertex).toDouble() / (toVertex - fromVertex)
                }
                times[vertex] = fromTime +
                    ((toTime - fromTime) * fraction.coerceIn(0.0, 1.0)).roundToLong()
            }
        }
        // Never let rounding produce a timestamp earlier than the previous vertex.
        for (i in 1 until times.size) {
            if (times[i] < times[i - 1]) times[i] = times[i - 1]
        }
        return times
    }

    private fun nearestVertex(geometry: List<GeoPoint>, latitude: Double, longitude: Double): Int? {
        if (geometry.isEmpty()) return null
        val cosLat = cos(Math.toRadians(latitude))
        var bestIndex = -1
        var bestDistance = Double.POSITIVE_INFINITY
        for (index in geometry.indices) {
            val point = geometry[index]
            val dLat = point.latitude - latitude
            val dLon = (point.longitude - longitude) * cosLat
            val distance = dLat * dLat + dLon * dLon
            if (distance < bestDistance) {
                bestDistance = distance
                bestIndex = index
            }
        }
        return bestIndex.takeIf { it >= 0 }
    }

    private data class GeoPoint(val latitude: Double, val longitude: Double)

    @Serializable
    private data class OsrmResponse(
        val code: String = "",
        val matchings: List<OsrmMatching> = emptyList(),
        val tracepoints: List<OsrmTracepoint?> = emptyList(),
    )

    @Serializable
    private data class OsrmMatching(
        val confidence: Double = 0.0,
        val geometry: OsrmGeometry? = null,
    )

    @Serializable
    private data class OsrmGeometry(
        val coordinates: List<List<Double>> = emptyList(),
    )

    @Serializable
    private data class OsrmTracepoint(
        val location: List<Double> = emptyList(),
        @SerialName("matchings_index") val matchingIndex: Int? = null,
        @SerialName("waypoint_index") val waypointIndex: Int? = null,
    )

    companion object {
        private const val DEFAULT_ACCURACY_METERS = 15.0
        private const val MIN_RADIUS_METERS = 10.0
        private const val MAX_RADIUS_METERS = 20.0

        private fun format(value: Double, digits: Int): String =
            String.format(Locale.US, "%.${digits}f", value)

        private fun isNoMatchCode(code: String?): Boolean =
            code == "NoMatch" || code == "NoSegment"

        private fun defaultHttpClient(): HttpClient =
            HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build()
    }
}
