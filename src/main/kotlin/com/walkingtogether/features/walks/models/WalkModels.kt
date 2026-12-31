package com.walkingtogether.features.walks.models

import kotlinx.serialization.Serializable

// ---------------------------------------------------------------------------
// Requests
// ---------------------------------------------------------------------------

@Serializable
data class CreateWalkRequest(
    val clientId: String? = null,
    val routeId: Long? = null,
    val mode: String? = null,
    val title: String? = null,
)

@Serializable
data class FinishWalkRequest(
    val distanceKm: Double? = null,
    val avgSpeedKmh: Double? = null,
)

/**
 * `PATCH /walks/{id}`. The only mutable field is the optional title:
 * omitted or `null` leaves it unchanged, a blank string clears it (`null`),
 * any other value is trimmed and must be at most 120 characters.
 */
@Serializable
data class UpdateWalkRequest(
    val title: String? = null,
)

@Serializable
data class TrackPointInput(
    val seq: Int,
    val latitude: Double,
    val longitude: Double,
    val recordedAt: String? = null,
    val accuracy: Double? = null,
    /** Optional explicit segment boundary; omitted or `null` means `false` (legacy clients). */
    val startsNewSegment: Boolean? = null,
)

@Serializable
data class TrackPointsBatchRequest(
    val points: List<TrackPointInput> = emptyList(),
)

// ---------------------------------------------------------------------------
// Responses
// ---------------------------------------------------------------------------

@Serializable
data class WalkDto(
    val id: Long,
    val clientId: String? = null,
    val userId: Long,
    val routeId: Long? = null,
    val mode: String,
    val status: String,
    val title: String? = null,
    val startedAt: String,
    val finishedAt: String? = null,
    val distanceKm: Double,
    val avgSpeedKmh: Double? = null,
    val createdAt: String,
    val updatedAt: String,
    val version: Int,
)

@Serializable
data class WalkListResponse(
    val items: List<WalkDto>,
    val total: Long,
    val limit: Int,
    val offset: Int,
)

@Serializable
data class TrackPointsBatchResponse(
    val inserted: Int,
    val duplicates: Int,
)

/** One stored GPS point of a walk, ordered by `seq` (then `recordedAt`/id). */
@Serializable
data class WalkTrackPointDto(
    val seq: Int,
    val latitude: Double,
    val longitude: Double,
    val recordedAt: String? = null,
    val accuracy: Double? = null,
    /** `true` on the first point of a segment explicitly started by the client; legacy rows are `false`. */
    val startsNewSegment: Boolean = false,
)

@Serializable
data class WalkTrackPointsResponse(
    val items: List<WalkTrackPointDto>,
)

/**
 * GPS accuracy stats for one walk. Only points with a non-null accuracy are counted.
 * `p95Meters` is the nearest-rank 95th percentile of those accuracies.
 */
@Serializable
data class WalkAccuracyStatsDto(
    val count: Int,
    val avgMeters: Double,
    val p95Meters: Double,
    val maxMeters: Double,
)

/**
 * Diagnostic report for one walk track (`GET /api/v1/walks/{id}/quality`).
 *
 * Distances use the haversine formula. `maxSpeedKmh` is the fastest segment,
 * `avgSpeedKmh` is the total distance divided by the track duration. A gap is
 * a segment longer than 60 seconds; a jump is a segment faster than 200 km/h.
 * `zigzagRatio` is `distanceMeters / straightLineMeters` and is omitted when
 * the endpoints are closer than one metre (a ratio would be meaningless).
 * Nullable fields are omitted from JSON by the server serializer.
 */
@Serializable
data class WalkQualityDto(
    val walkId: Long,
    val pointCount: Int,
    val durationSeconds: Double,
    val distanceMeters: Double,
    val straightLineMeters: Double,
    val zigzagRatio: Double? = null,
    val maxGapSeconds: Double,
    val gapsOver60s: Int,
    val jumpCount: Int,
    val maxSpeedKmh: Double? = null,
    val avgSpeedKmh: Double? = null,
    val accuracy: WalkAccuracyStatsDto? = null,
    val pointsOver20m: Int,
    val pointsOver30m: Int,
    val pointsWithoutAccuracy: Int,
)

/** One vertex of a road-snapped track. `timeMillis` is interpolated from the raw GPS timestamps. */
@Serializable
data class MatchedTrackPointDto(
    val latitude: Double,
    val longitude: Double,
    val timeMillis: Long,
)

/** One continuous matched path; `confidence` is OSRM's 0..1 match confidence. */
@Serializable
data class MatchedTrackRunDto(
    val samples: List<MatchedTrackPointDto>,
    val confidence: Double,
)

/**
 * Response of `GET /api/v1/walks/{id}/matched-track`.
 * Empty `runs` means there is nothing to snap (a very short track or no match).
 */
@Serializable
data class MatchedTrackResponse(
    val walkId: Long,
    val runs: List<MatchedTrackRunDto>,
    val sourcePointCount: Int,
)
