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
)

/** Ascending-id page of route messages; `hasMore` tells the poller to fetch again. */
@Serializable
data class ChatMessageListResponse(
    val items: List<ChatMessageDto>,
    val hasMore: Boolean,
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
