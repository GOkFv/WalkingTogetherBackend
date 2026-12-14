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
)

@Serializable
data class WalkTrackPointsResponse(
    val items: List<WalkTrackPointDto>,
)
