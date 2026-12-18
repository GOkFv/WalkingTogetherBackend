package com.walkingtogether.features.chat.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

// ---------------------------------------------------------------------------
// Requests
// ---------------------------------------------------------------------------

/**
 * `POST /api/v1/routes/{id}/messages`. `clientId` is an optional idempotency key:
 * a repeated send with the same key returns the stored message instead of creating
 * a duplicate.
 */
@Serializable
data class SendChatMessageRequest(
    val clientId: String? = null,
    val message: String? = null,
    val replyToId: Long? = null,
    val imageUrl: String? = null,
)

/**
 * `POST /api/v1/routes/{id}/read`. [lastMessageId] is the highest message id the
 * client has seen in that route; it is required and must be `>= 0`.
 */
@Serializable
data class MarkRouteReadRequest(
    val lastMessageId: Long? = null,
)

// ---------------------------------------------------------------------------
// Responses
// ---------------------------------------------------------------------------

@Serializable
data class ChatMessageDto(
    val id: Long,
    val routeId: Long,
    val senderId: Long? = null,
    val senderName: String? = null,
    val message: String,
    val clientId: String? = null,
    val createdAt: String,
    val replyToId: Long? = null,
    val replyToSender: String? = null,
    val replyToText: String? = null,
    val imageUrl: String? = null,
)

/** Ascending-id page of route messages; `hasMore` tells the poller to fetch again. */
@Serializable
data class ChatMessageListResponse(
    val items: List<ChatMessageDto>,
    val hasMore: Boolean,
)

/** One route's unread counter for the current user. */
@Serializable
data class ChatUnreadItemDto(
    val routeId: Long,
    val unreadCount: Long,
)

/** `GET /api/v1/chat/unread`: only routes with `unreadCount > 0`, plus the sum. */
@Serializable
data class ChatUnreadResponse(
    val items: List<ChatUnreadItemDto>,
    val total: Long,
)

/** `POST /api/v1/routes/{id}/read`: the cursor actually persisted (never lowered). */
@Serializable
data class ChatReadStateDto(
    val routeId: Long,
    val lastReadId: Long,
)

// ---------------------------------------------------------------------------
// WebSocket events (server -> client)
// ---------------------------------------------------------------------------

/**
 * Server-pushed chat event. `kotlinx.serialization` emits the `"type"`
 * discriminator first, so the wire format is exactly:
 *
 * `{"type":"message","message":{...}}`
 * `{"type":"deleted","routeId":1,"messageId":2}`
 */
@Serializable
sealed interface ChatSocketEvent {

    /** A new message was stored; `message` is the same DTO `POST /messages` returns. */
    @Serializable
    @SerialName("message")
    data class NewMessage(val message: ChatMessageDto) : ChatSocketEvent

    /** A message was soft-deleted by its sender or the route owner. */
    @Serializable
    @SerialName("deleted")
    data class MessageDeleted(
        val routeId: Long,
        val messageId: Long,
    ) : ChatSocketEvent
}
