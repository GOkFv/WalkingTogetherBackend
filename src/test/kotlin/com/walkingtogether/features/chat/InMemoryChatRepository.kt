package com.walkingtogether.features.chat

import com.walkingtogether.features.participants.ParticipantRepository
import com.walkingtogether.features.routes.RouteFilter
import com.walkingtogether.features.routes.RouteRepository
import java.time.OffsetDateTime
import java.util.UUID

/**
 * In-memory [ChatRepository] for Ktor tests (no database required).
 *
 * Route existence and membership come from the shared route/participant
 * repositories, so chat visibility matches the rest of the domain API.
 * `client_id` is globally unique here too, mirroring the database constraint.
 */
class InMemoryChatRepository(
    private val routeRepository: RouteRepository,
    private val participantRepository: ParticipantRepository,
    usernames: Map<Long, String> = emptyMap(),
) : ChatRepository {

    private data class StoredMessage(
        val id: Long,
        val routeId: Long,
        val senderId: Long,
        val message: String,
        val clientId: UUID?,
        val createdAt: OffsetDateTime,
        val deletedAt: OffsetDateTime? = null,
        val version: Int = 1,
        val replyToId: Long? = null,
        val replyToSender: String? = null,
        val replyToText: String? = null,
        val imageUrl: String? = null,
    )

    private val usernames = usernames.toMutableMap()
    private val messages = mutableListOf<StoredMessage>()
    /** (routeId, userId) -> highest message id the user has read. */
    private val reads = mutableMapOf<Pair<Long, Long>, Long>()
    private var nextMessageId = 1L

    override suspend fun access(routeId: Long, userId: Long): ChatRouteAccess {
        val route = routeRepository.findActiveById(routeId) ?: return ChatRouteAccess.RouteNotFound
        if (route.creatorId == userId) return ChatRouteAccess.Allowed(owner = true)

        val isParticipant = participantRepository
            .listParticipants(routeId)
            .any { it.userId == userId }
        return if (isParticipant) ChatRouteAccess.Allowed(owner = false) else ChatRouteAccess.Forbidden
    }

    override suspend fun routeAudience(routeId: Long): Set<Long> {
        val route = routeRepository.findActiveById(routeId) ?: return emptySet()
        val audience = mutableSetOf(route.creatorId)
        participantRepository.listParticipants(routeId).forEach { audience += it.userId }
        return audience
    }

    override suspend fun routeTitle(routeId: Long): String? =
        routeRepository.findActiveById(routeId)?.title

    override suspend fun list(routeId: Long, afterId: Long?, limit: Int): List<ChatMessageRecord> =
        messages
            .asSequence()
            .filter { it.routeId == routeId && it.deletedAt == null }
            .filter { afterId == null || it.id > afterId }
            .sortedBy { it.id }
            .take(limit)
            .map { it.toRecord() }
            .toList()

    override suspend fun findById(routeId: Long, messageId: Long): ChatMessageRecord? =
        messages
            .firstOrNull { it.id == messageId && it.routeId == routeId && it.deletedAt == null }
            ?.toRecord()

    override suspend fun create(
        routeId: Long,
        senderId: Long,
        clientId: UUID?,
        message: String,
        now: OffsetDateTime,
        replyToId: Long?,
        replyToSender: String?,
        replyToText: String?,
        imageUrl: String?,
    ): ChatInsertResult {
        if (clientId != null) {
            messages.firstOrNull { it.clientId == clientId }?.let { existing ->
                return if (
                    existing.routeId == routeId &&
                    existing.senderId == senderId &&
                    existing.deletedAt == null
                ) {
                    ChatInsertResult.Replayed(existing.toRecord())
                } else {
                    ChatInsertResult.ClientIdConflict
                }
            }
        }

        val stored = StoredMessage(
            id = nextMessageId++,
            routeId = routeId,
            senderId = senderId,
            message = message,
            clientId = clientId,
            createdAt = now,
            replyToId = replyToId,
            replyToSender = replyToSender,
            replyToText = replyToText,
            imageUrl = imageUrl,
        )
        messages += stored
        return ChatInsertResult.Created(stored.toRecord())
    }

    override suspend fun softDelete(routeId: Long, messageId: Long, now: OffsetDateTime): Boolean {
        val index = messages.indexOfFirst {
            it.id == messageId && it.routeId == routeId && it.deletedAt == null
        }
        if (index < 0) return false

        val current = messages[index]
        messages[index] = current.copy(deletedAt = now, version = current.version + 1)
        return true
    }

    override suspend fun unreadCounts(userId: Long): List<UnreadCountRecord> {
        // Mirrors the SQL: active routes where the user is owner or participant,
        // possibly all of them at once, so the test helper ignores the feed limit.
        val accessible = routeRepository.list(RouteFilter(limit = Int.MAX_VALUE, offset = 0))
            .filter { route ->
                route.creatorId == userId ||
                    participantRepository.listParticipants(route.id).any { it.userId == userId }
            }

        return accessible
            .mapNotNull { route ->
                val lastRead = reads[route.id to userId] ?: 0L
                val unread = messages.count { message ->
                    message.routeId == route.id &&
                        message.deletedAt == null &&
                        message.senderId != userId &&
                        message.id > lastRead
                }
                if (unread > 0) UnreadCountRecord(routeId = route.id, unreadCount = unread.toLong()) else null
            }
            .sortedBy { it.routeId }
    }

    override suspend fun markRead(
        userId: Long,
        routeId: Long,
        lastMessageId: Long,
        now: OffsetDateTime,
    ): Long {
        val key = routeId to userId
        val persisted = maxOf(reads[key] ?: 0L, lastMessageId)
        reads[key] = persisted
        return persisted
    }

    /** Test helper: rows stored for a route, including soft-deleted ones. */
    fun storedCount(routeId: Long): Int = messages.count { it.routeId == routeId }

    private fun StoredMessage.toRecord(): ChatMessageRecord = ChatMessageRecord(
        id = id,
        routeId = routeId,
        senderId = senderId,
        senderName = usernames[senderId] ?: "user$senderId",
        message = message,
        clientId = clientId,
        createdAt = createdAt,
        deletedAt = deletedAt,
        replyToId = replyToId,
        replyToSender = replyToSender,
        replyToText = replyToText,
        imageUrl = imageUrl,
    )
}
