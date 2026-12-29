package com.walkingtogether.features.notifications

import kotlinx.serialization.Serializable

/** Notification kinds delivered through the server inbox (mirrored by the Android client). */
object NotificationType {
    const val DIRECT_MESSAGE = "DIRECT_MESSAGE"
    const val ROUTE_UPDATED = "ROUTE_UPDATED"
    const val ROUTE_CANCELLED = "ROUTE_CANCELLED"
    const val ROUTE_INVITE = "ROUTE_INVITE"
    const val USER_JOINED = "USER_JOINED"
    const val USER_LEFT = "USER_LEFT"
    const val FRIEND_REQUEST = "FRIEND_REQUEST"
    const val FRIEND_ACCEPTED = "FRIEND_ACCEPTED"

    val ALL: Set<String> = setOf(
        DIRECT_MESSAGE, ROUTE_UPDATED, ROUTE_CANCELLED, ROUTE_INVITE, USER_JOINED, USER_LEFT,
        FRIEND_REQUEST, FRIEND_ACCEPTED,
    )
}

/** Public representation of one inbox row owned by the current user. */
@Serializable
data class ServerNotificationDto(
    val id: Long,
    val type: String,
    val title: String,
    val body: String,
    val actorId: Long? = null,
    val actorName: String? = null,
    val routeId: Long? = null,
    val routeTitle: String? = null,
    val inviteCode: String? = null,
    val createdAt: String,
    val read: Boolean,
)

@Serializable
data class ServerNotificationsResponse(
    val items: List<ServerNotificationDto> = emptyList(),
)

@Serializable
data class MarkNotificationsReadRequest(
    val ids: List<Long> = emptyList(),
)

@Serializable
data class MarkNotificationsReadResponse(
    val marked: Int,
)
