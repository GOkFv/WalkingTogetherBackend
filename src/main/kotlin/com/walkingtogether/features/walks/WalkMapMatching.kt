package com.walkingtogether.features.walks

import java.time.Duration

/** One GPS sample sent to a map-matching engine. */
data class MapMatchInputPoint(
    val latitude: Double,
    val longitude: Double,
    val timeMillis: Long,
    val accuracyMeters: Double?,
)

/** One vertex of a matched road geometry with the interpolated recording time. */
data class MapMatchSample(
    val latitude: Double,
    val longitude: Double,
    val timeMillis: Long,
)

/** A continuous matched path; a run may split when OSRM drops an outlier. */
data class MapMatchRun(
    val samples: List<MapMatchSample>,
    val confidence: Double,
)

/**
 * Map-matching boundary. Implementations may call an external engine and
 * throw [MapMatchingException] when the engine is unavailable or returns an
 * unusable response; the service maps that to HTTP 503, and the client keeps
 * showing the smoothed raw track.
 */
fun interface WalkMapMatcher {
    suspend fun match(points: List<MapMatchInputPoint>): List<MapMatchRun>
}

/**
 * Pure planning steps before an OSRM match request:
 *  • split the track before every point explicitly marked with
 *    `startsNewSegment = true` (a client-side recording segment boundary);
 *  • split the track where the raw geometry has a real GPS break (dt <= 0,
 *    pause > 60 s with movement > 50 m, or impossible > 200 km/h). A
 *    stationary pause (same place before and after) is bridged: otherwise a
 *    stop for a minute paints a false hole in the road-matched track;
 *  • downsample a run to at most [MAX_POINTS_PER_REQUEST] points (60, below
 *    OSRM's default limit of 100 as a latency guard on our 1-vCPU server).
 *    Endpoints are always kept and the points are spread evenly over the run,
 *    so the router rebuilds road geometry between them.
 */
object WalkMapMatchingPlanner {

    const val MAX_POINTS_PER_REQUEST = 60
    private const val GAP_THRESHOLD_SECONDS = 60.0
    private const val JUMP_THRESHOLD_KMH = 200.0
    /** Same rule as the Android renderer: a pause that ends within 50 m is staying put. */
    private const val STATIONARY_BRIDGE_METERS = 50.0

    fun plan(points: List<WalkTrackPointRecord>): List<List<WalkTrackPointRecord>> {
        if (points.size < 2) return emptyList()
        val result = ArrayList<List<WalkTrackPointRecord>>()
        var start = 0
        for (index in 1 until points.size) {
            if (isBreak(points[index - 1], points[index])) {
                addSampled(result, points.subList(start, index))
                start = index
            }
        }
        addSampled(result, points.subList(start, points.size))
        return result
    }

    private fun addSampled(
        result: MutableList<List<WalkTrackPointRecord>>,
        run: List<WalkTrackPointRecord>,
    ) {
        if (run.size < 2) return
        result.add(sample(run, MAX_POINTS_PER_REQUEST))
    }

    /** Evenly picks at most [maxPoints] points, always including first and last. */
    fun sample(
        run: List<WalkTrackPointRecord>,
        maxPoints: Int = MAX_POINTS_PER_REQUEST,
    ): List<WalkTrackPointRecord> {
        require(maxPoints >= 2) { "maxPoints must be at least 2" }
        if (run.size <= maxPoints) return run
        val result = ArrayList<WalkTrackPointRecord>(maxPoints)
        for (slot in 0 until maxPoints) {
            val index = ((slot.toLong() * (run.size - 1)) / (maxPoints - 1)).toInt()
            result.add(run[index])
        }
        return result.distinct()
    }

    /** Whether a new run must start at [current]; i.e. split *before* it. */
    private fun isBreak(previous: WalkTrackPointRecord, current: WalkTrackPointRecord): Boolean {
        if (current.startsNewSegment) return true
        val dtSeconds = Duration.between(previous.recordedAt, current.recordedAt).toMillis() / 1000.0
        if (dtSeconds <= 0.0) return true
        val meters = TrackQualityCalculator.greatCircleMeters(
            previous.latitude,
            previous.longitude,
            current.latitude,
            current.longitude,
        )
        if (dtSeconds > GAP_THRESHOLD_SECONDS) return meters > STATIONARY_BRIDGE_METERS
        return meters / dtSeconds * 3.6 > JUMP_THRESHOLD_KMH
    }
}
