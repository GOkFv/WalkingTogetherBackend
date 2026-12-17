package com.walkingtogether.features.walks

import com.walkingtogether.features.walks.models.WalkAccuracyStatsDto
import com.walkingtogether.features.walks.models.WalkQualityDto
import java.time.Duration
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure GPS-quality metrics for a stored walk track (no I/O, easy to unit test).
 *
 * The thresholds mirror the Android recorder so the server report shows what
 * the recorder would have rejected: 60 s gaps, 200 km/h jumps, 20/30 m accuracy.
 * Points are expected in track order (`seq ASC`). A walk with no accuracy data
 * (all old rows) still gets distance/timing metrics and a missing-accuracy count.
 */
object TrackQualityCalculator {

    const val GAP_THRESHOLD_SECONDS = 60.0
    const val JUMP_THRESHOLD_KMH = 200.0
    const val ACCURACY_WARN_METERS = 20.0
    const val ACCURACY_REJECT_METERS = 30.0

    private const val EARTH_RADIUS_METERS = 6_371_000.0
    private const val MIN_STRAIGHT_LINE_FOR_RATIO_METERS = 1.0
    private const val P95 = 0.95

    fun calculate(walkId: Long, points: List<WalkTrackPointRecord>): WalkQualityDto {
        if (points.isEmpty()) {
            return WalkQualityDto(
                walkId = walkId,
                pointCount = 0,
                durationSeconds = 0.0,
                distanceMeters = 0.0,
                straightLineMeters = 0.0,
                maxGapSeconds = 0.0,
                gapsOver60s = 0,
                jumpCount = 0,
                pointsOver20m = 0,
                pointsOver30m = 0,
                pointsWithoutAccuracy = 0,
            )
        }

        val durationSeconds = secondsBetween(points.first().recordedAt, points.last().recordedAt)
            .coerceAtLeast(0.0)
        var distanceMeters = 0.0
        var maxGapSeconds = 0.0
        var gapsOver60s = 0
        var jumpCount = 0
        var maxSpeedKmh: Double? = null

        for (index in 1 until points.size) {
            val previous = points[index - 1]
            val current = points[index]
            val segmentMeters = greatCircleMeters(
                previous.latitude,
                previous.longitude,
                current.latitude,
                current.longitude,
            )
            distanceMeters += segmentMeters

            val dtSeconds = secondsBetween(previous.recordedAt, current.recordedAt)
            if (dtSeconds > 0.0) {
                maxGapSeconds = max(maxGapSeconds, dtSeconds)
                if (dtSeconds > GAP_THRESHOLD_SECONDS) gapsOver60s++

                val speedKmh = segmentMeters / dtSeconds * 3.6
                if (speedKmh > JUMP_THRESHOLD_KMH) jumpCount++
                maxSpeedKmh = maxSpeedKmh?.let { max(it, speedKmh) } ?: speedKmh
            }
        }

        val straightLineMeters = greatCircleMeters(
            points.first().latitude,
            points.first().longitude,
            points.last().latitude,
            points.last().longitude,
        )
        val zigzagRatio = straightLineMeters
            .takeIf { it >= MIN_STRAIGHT_LINE_FOR_RATIO_METERS }
            ?.let { distanceMeters / it }
        val avgSpeedKmh = if (durationSeconds > 0.0) {
            (distanceMeters / 1000.0) / (durationSeconds / 3600.0)
        } else {
            null
        }

        val accuracies = points.mapNotNull { it.accuracy }.sorted()
        val accuracyStats = if (accuracies.isEmpty()) {
            null
        } else {
            // Nearest-rank percentile: for N samples the rank is ceil(0.95 * N).
            val rank = ceil(P95 * accuracies.size).toInt()
                .coerceIn(1, accuracies.size)
            WalkAccuracyStatsDto(
                count = accuracies.size,
                avgMeters = accuracies.average(),
                p95Meters = accuracies[rank - 1],
                maxMeters = accuracies.last(),
            )
        }

        return WalkQualityDto(
            walkId = walkId,
            pointCount = points.size,
            durationSeconds = durationSeconds,
            distanceMeters = distanceMeters,
            straightLineMeters = straightLineMeters,
            zigzagRatio = zigzagRatio,
            maxGapSeconds = maxGapSeconds,
            gapsOver60s = gapsOver60s,
            jumpCount = jumpCount,
            maxSpeedKmh = maxSpeedKmh,
            avgSpeedKmh = avgSpeedKmh,
            accuracy = accuracyStats,
            pointsOver20m = accuracies.count { it > ACCURACY_WARN_METERS },
            pointsOver30m = accuracies.count { it > ACCURACY_REJECT_METERS },
            pointsWithoutAccuracy = points.size - accuracies.size,
        )
    }

    /** Great-circle distance between two WGS-84 coordinates in metres. */
    internal fun greatCircleMeters(
        latitude1: Double,
        longitude1: Double,
        latitude2: Double,
        longitude2: Double,
    ): Double {
        val lat1 = Math.toRadians(latitude1)
        val lat2 = Math.toRadians(latitude2)
        val dLat = Math.toRadians(latitude2 - latitude1)
        val dLon = Math.toRadians(longitude2 - longitude1)
        val a = sin(dLat / 2.0) * sin(dLat / 2.0) +
            cos(lat1) * cos(lat2) * sin(dLon / 2.0) * sin(dLon / 2.0)
        val c = 2.0 * asin(sqrt(min(1.0, a)))
        return EARTH_RADIUS_METERS * c
    }

    private fun secondsBetween(from: java.time.OffsetDateTime, to: java.time.OffsetDateTime): Double =
        Duration.between(from, to).toMillis() / 1000.0
}
