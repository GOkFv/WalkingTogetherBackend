package com.walkingtogether.features.routes.models

import kotlinx.serialization.Serializable

// ---------------------------------------------------------------------------
// Requests
// ---------------------------------------------------------------------------

@Serializable
data class RoutePointInput(
    val seq: Int? = null,
    val latitude: Double,
    val longitude: Double,
    val kind: String? = null,
)

@Serializable
data class CreateRouteRequest(
    val clientId: String? = null,
    val title: String,
    val description: String? = null,
    val city: String? = null,
    val regionId: String? = null,
    val type: String? = null,
    val difficulty: String? = null,
    val startsAt: String? = null,
    val maxParticipants: Int? = null,
    val interests: String? = null,
    val visibility: String? = null,
    val points: List<RoutePointInput> = emptyList(),
)

/**
 * `PUT /routes/{id}`. MVP semantics: omitted or `null` fields are left unchanged;
 * a blank string clears an optional text field (`description`, `city`, `interests`).
 */
@Serializable
data class UpdateRouteRequest(
    val title: String? = null,
    val description: String? = null,
    val city: String? = null,
    val type: String? = null,
    val difficulty: String? = null,
    val startsAt: String? = null,
    val maxParticipants: Int? = null,
    val interests: String? = null,
    val status: String? = null,
    val visibility: String? = null,
)

@Serializable
data class ReplaceRoutePointsRequest(
    val points: List<RoutePointInput> = emptyList(),
)

/** `POST /routes/preview`: control points for a walking line preview. */
@Serializable
data class RoutePreviewRequest(
    val points: List<RoutePointInput> = emptyList(),
)

// ---------------------------------------------------------------------------
// Responses
// ---------------------------------------------------------------------------

@Serializable
data class RoutePointDto(
    val id: Long,
    val seq: Int,
    val latitude: Double,
    val longitude: Double,
    val kind: String,
)

@Serializable
data class RoutePreviewPoint(
    val latitude: Double,
    val longitude: Double,
)

@Serializable
data class RoutePreviewResponse(
    val points: List<RoutePreviewPoint>,
    val distanceMeters: Double = 0.0,
    val durationSeconds: Double = 0.0,
)

/** Full route representation, used by create/update/detail responses. */
@Serializable
data class RouteDto(
    val id: Long,
    val clientId: String? = null,
    val creatorId: Long,
    val creatorName: String,
    val title: String,
    val description: String? = null,
    val city: String? = null,
    val regionId: String? = null,
    val type: String,
    val difficulty: String,
    val startsAt: String? = null,
    val maxParticipants: Int,
    val currentParticipants: Int,
    val status: String,
    val interests: String? = null,
    val visibility: String = "PUBLIC",
    val createdAt: String,
    val updatedAt: String,
    val version: Int,
    val distanceKm: Double? = null,
    val points: List<RoutePointDto> = emptyList(),
)

/** List item without the (potentially large) point collection. */
@Serializable
data class RouteSummaryDto(
    val id: Long,
    val clientId: String? = null,
    val creatorId: Long,
    val creatorName: String,
    val title: String,
    val description: String? = null,
    val city: String? = null,
    val regionId: String? = null,
    val type: String,
    val difficulty: String,
    val startsAt: String? = null,
    val maxParticipants: Int,
    val currentParticipants: Int,
    val status: String,
    val interests: String? = null,
    val visibility: String = "PUBLIC",
    val createdAt: String,
    val updatedAt: String,
    val version: Int,
    val likeCount: Int = 0,
    val commentCount: Int = 0,
    val completionCount: Int = 0,
    val distanceKm: Double? = null,
)

@Serializable
data class RouteListResponse(
    val items: List<RouteSummaryDto>,
    val total: Long,
    val limit: Int,
    val offset: Int,
)
