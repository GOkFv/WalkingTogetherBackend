package com.walkingtogether.features.chat.models

import kotlinx.serialization.Serializable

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
