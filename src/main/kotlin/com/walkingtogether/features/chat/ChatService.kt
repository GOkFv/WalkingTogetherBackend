package com.walkingtogether.features.chat

import com.walkingtogether.core.http.ConflictException
import com.walkingtogether.core.http.ForbiddenException
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.features.chat.models.ChatReadStateDto
import com.walkingtogether.features.chat.models.ChatMessageDto
import com.walkingtogether.features.chat.models.ChatMessageListResponse
import com.walkingtogether.features.chat.models.ChatUnreadItemDto
import com.walkingtogether.features.chat.models.ChatUnreadResponse
import com.walkingtogether.features.chat.models.MarkRouteReadRequest
import com.walkingtogether.features.chat.models.SendChatMessageRequest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** Send result plus the HTTP distinction: a fresh message is `201`, a replay is `200`. */
data class SendChatMessageOutcome(
    val created: Boolean,
    val message: ChatMessageDto,
)

/**
 * Route chat business logic. Validation is pure; all blocking work (JDBC) runs on
 * an IO dispatcher so Ktor handlers never block an event-loop thread.
 *
 * Access rule: the route owner and its participants may read and post; everybody
 * else gets `403`. Messages are soft-deleted and only their sender or the route
 * owner may delete them.
 */
class ChatService(
    private val repository: ChatRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> OffsetDateTime = { OffsetDateTime.now(ZoneOffset.UTC) },
) {

    /**
     * Ascending-id page for polling. One extra row is fetched to compute `hasMore`
     * without a separate count query.
     */
    suspend fun list(
        userId: Long,
        routeId: Long,
        afterId: Long?,
        limit: Int,
    ): ChatMessageListResponse = withContext(ioDispatcher) {
        requireAccess(routeId, userId)

        val page = repository.list(routeId, afterId, limit + 1)
        ChatMessageListResponse(
            items = page.take(limit).map { it.toDto() },
            hasMore = page.size > limit,
        )
    }

    /**
     * Idempotent per `clientId`: a repeated send by the same sender on the same route
     * returns the stored message with `200` (never a duplicate, never a new id).
     * A `clientId` already used by another sender/route, or by a deleted message,
     * is a `409 client_id_conflict`.
     */
    suspend fun send(
        userId: Long,
        routeId: Long,
        request: SendChatMessageRequest,
    ): SendChatMessageOutcome = withContext(ioDispatcher) {
        val payload = ChatValidation.validateSend(request)
        requireAccess(routeId, userId)
        var replyToId: Long? = null
        var replyToSender: String? = null
        var replyToText: String? = null
        request.replyToId?.let { targetId ->
            if (targetId <= 0L) throw ValidationException("replyToId must be positive")
            val target = repository.findById(routeId, targetId)
                ?: throw NotFoundException("Reply message not found")
            replyToId = target.id
            replyToSender = target.senderName ?: "Аноним"
            replyToText = target.message.take(500)
        }

        val imageUrl = payload.imageUrl
        when (
            val result = repository.create(
                routeId, userId, payload.clientId, payload.message, clock(),
                replyToId, replyToSender, replyToText, imageUrl,
            )
        ) {
            is ChatInsertResult.Created -> SendChatMessageOutcome(created = true, message = result.message.toDto())
            is ChatInsertResult.Replayed -> SendChatMessageOutcome(created = false, message = result.message.toDto())
            ChatInsertResult.ClientIdConflict -> throw ConflictException(
                "clientId is already used by another message",
                "client_id_conflict",
            )
        }
    }

    suspend fun delete(userId: Long, routeId: Long, messageId: Long): Unit = withContext(ioDispatcher) {
        // Deletion is allowed to the sender even after leaving the route, so this
        // path checks route existence only (not membership) before the ownership test.
        val access = repository.access(routeId, userId)
        if (access == ChatRouteAccess.RouteNotFound) throw NotFoundException("Route not found")

        val message = repository.findById(routeId, messageId)
            ?: throw NotFoundException("Message not found")

        val isOwner = (access as? ChatRouteAccess.Allowed)?.owner == true
        if (message.senderId != userId && !isOwner) {
            throw ForbiddenException("Only the message sender or the route owner can delete this message")
        }

        if (!repository.softDelete(routeId, messageId, clock())) {
            throw NotFoundException("Message not found")
        }
    }

    /**
     * Unread counters for every active route where the user is owner or participant.
     * Only routes with at least one unread message are returned (a route whose
     * counter dropped to zero simply disappears); [ChatUnreadResponse.total] is the
     * sum of all `unreadCount`s. If the client tracks a route locally and has no
     * entry here, its unread count is zero.
     */
    suspend fun unread(userId: Long): ChatUnreadResponse = withContext(ioDispatcher) {
        val counts = repository.unreadCounts(userId)
        ChatUnreadResponse(
            items = counts.map { ChatUnreadItemDto(routeId = it.routeId, unreadCount = it.unreadCount) },
            total = counts.sumOf { it.unreadCount },
        )
    }

    /**
     * Marks the route chat as read up to [MarkRouteReadRequest.lastMessageId].
     * Idempotent and monotonic: repeating the same id (or sending a lower one)
     * never decreases the stored cursor. Only the owner/participants may call it;
     * a missing or soft-deleted route is `404`, an outsider is `403`.
     */
    suspend fun markRead(
        userId: Long,
        routeId: Long,
        request: MarkRouteReadRequest,
    ): ChatReadStateDto = withContext(ioDispatcher) {
        val lastMessageId = ChatValidation.validateReadMarker(request)
        requireAccess(routeId, userId)
        val persisted = repository.markRead(userId, routeId, lastMessageId, clock())
        ChatReadStateDto(routeId = routeId, lastReadId = persisted)
    }

    /**
     * Access check for non-REST callers (the WebSocket handshake): a missing route
     * is a `404`, an outsider is a `403`, exactly like [list]/[send].
     */
    suspend fun ensureAccess(userId: Long, routeId: Long): ChatRouteAccess.Allowed =
        withContext(ioDispatcher) { requireAccess(routeId, userId) }

    /**
     * Owner + participant ids of [routeId], used by [ChatHub] to route user-level
     * WebSocket events. Resolved per broadcast (not cached), on the IO dispatcher
     * because the repository performs blocking JDBC calls.
     */
    suspend fun routeAudience(routeId: Long): Set<Long> =
        withContext(ioDispatcher) { repository.routeAudience(routeId) }

    /**
     * Title of [routeId] for the push-notification body prefix; `null` when the
     * route is missing/deleted (then the push falls back to the bare message).
     */
    suspend fun routeTitle(routeId: Long): String? =
        withContext(ioDispatcher) { repository.routeTitle(routeId) }

    private suspend fun requireAccess(routeId: Long, userId: Long): ChatRouteAccess.Allowed =
        when (val access = repository.access(routeId, userId)) {
            ChatRouteAccess.RouteNotFound -> throw NotFoundException("Route not found")
            ChatRouteAccess.Forbidden -> throw ForbiddenException(
                "Only route participants can access route messages",
            )
            is ChatRouteAccess.Allowed -> access
        }

    companion object {
        const val DEFAULT_LIMIT = 50
        const val MAX_LIMIT = 100
    }
}

// ---------------------------------------------------------------------------
// Domain record -> API DTO mapping
// ---------------------------------------------------------------------------

internal fun ChatMessageRecord.toDto(): ChatMessageDto = ChatMessageDto(
    id = id,
    routeId = routeId,
    senderId = senderId,
    senderName = senderName,
    message = message,
    clientId = clientId?.toString(),
    createdAt = createdAt.toString(),
    replyToId = replyToId,
    replyToSender = replyToSender,
    replyToText = replyToText,
    imageUrl = imageUrl,
)
