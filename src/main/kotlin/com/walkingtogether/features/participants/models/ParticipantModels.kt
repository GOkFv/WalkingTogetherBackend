package com.walkingtogether.features.participants.models

import kotlinx.serialization.Serializable

// Join/leave carry no request body: the user always comes from the JWT.

@Serializable
data class JoinRouteResponse(
    val routeId: Long,
    val userId: Long,
    val userName: String,
    val joinedAt: String,
    val currentParticipants: Int,
    val maxParticipants: Int,
)

@Serializable
data class LeaveRouteResponse(
    val routeId: Long,
    val userId: Long,
    val currentParticipants: Int,
    val maxParticipants: Int,
)

@Serializable
data class RouteParticipantDto(
    val userId: Long,
    val userName: String,
    val joinedAt: String,
)

@Serializable
data class RouteParticipantsResponse(
    val items: List<RouteParticipantDto>,
    val total: Long,
    val currentParticipants: Int,
    val maxParticipants: Int,
)
