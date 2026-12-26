package com.walkingtogether.features.invites.models

import com.walkingtogether.features.routes.models.RouteDto
import kotlinx.serialization.Serializable

// ---------------------------------------------------------------------------
// Requests
// ---------------------------------------------------------------------------

/** Both fields are optional: omitted -> `expiresInHours = 24`, `maxUses = 10`. */
@Serializable
data class CreateInviteRequest(
    val expiresInHours: Int? = null,
    val maxUses: Int? = null,
)

@Serializable
data class InviteFriendsRequest(
    val userIds: List<Long> = emptyList(),
)

// ---------------------------------------------------------------------------
// Responses
// ---------------------------------------------------------------------------

/** Result of `POST /api/v1/routes/{id}/invites` (fresh or already-active code). */
@Serializable
data class InviteDto(
    val code: String,
    val routeId: Long,
    val expiresAt: String? = null,
    val maxUses: Int,
    val uses: Int,
)

/** Public preview of an invite, used by the join screen before accepting. */
@Serializable
data class InvitePreviewResponse(
    val code: String,
    val routeId: Long,
    val routeTitle: String,
    val creatorName: String,
    val expiresAt: String? = null,
    val maxUses: Int,
    val uses: Int,
    val route: RouteDto,
)

/** Result of `POST /api/v1/invites/{code}/accept`. */
@Serializable
data class AcceptInviteResponse(
    val code: String,
    val routeId: Long,
    val userId: Long,
    val userName: String,
    val joinedAt: String,
    val uses: Int,
    val maxUses: Int,
    val currentParticipants: Int,
    val maxParticipants: Int,
    val alreadyParticipant: Boolean,
)
