package com.walkingtogether.features.chat

import com.walkingtogether.core.database.isForeignKeyViolation
import com.walkingtogether.core.database.isUniqueViolation
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.chat.table.ChatMessagesTable
import com.walkingtogether.features.chat.table.ChatReadsTable
import com.walkingtogether.features.participants.table.WalkParticipantsTable
import com.walkingtogether.features.routes.table.RoutesTable
import com.walkingtogether.features.safety.UserBlocksTable
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.exceptions.ExposedSQLException
import org.jetbrains.exposed.sql.Op
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.count
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.insertIgnore
import org.jetbrains.exposed.sql.leftJoin
import org.jetbrains.exposed.sql.or
import org.jetbrains.exposed.sql.select
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.time.OffsetDateTime
import java.util.UUID

// ---------------------------------------------------------------------------
// Internal domain records (not serializable: API shapes live in models/)
// ---------------------------------------------------------------------------

data class ChatMessageRecord(
    val id: Long,
    val routeId: Long,
    val senderId: Long?,
    val senderName: String?,
    val message: String,
    val clientId: UUID?,
    val createdAt: OffsetDateTime,
    val deletedAt: OffsetDateTime?,
    val replyToId: Long? = null,
    val replyToSender: String? = null,
    val replyToText: String? = null,
    val imageUrl: String? = null,
)

/** Unread counter of one route for the requesting user. */
data class UnreadCountRecord(
    val routeId: Long,
    val unreadCount: Long,
)

/** Whether [userId] may read/post in the route chat. */
sealed interface ChatRouteAccess {

    data object RouteNotFound : ChatRouteAccess

    data object Forbidden : ChatRouteAccess

    /** [owner] is `true` for the route creator; participants get `false`. */
    data class Allowed(val owner: Boolean) : ChatRouteAccess
}

/** Outcome of [ChatRepository.create]. */
sealed interface ChatInsertResult {

    data class Created(val message: ChatMessageRecord) : ChatInsertResult

    /** Same `clientId`, same route, same sender: the message already exists. */
    data class Replayed(val message: ChatMessageRecord) : ChatInsertResult

    /** `clientId` belongs to a different route/sender, or to a deleted message. */
    data object ClientIdConflict : ChatInsertResult
}

/**
 * Persistence boundary for route chat messages. Implementations may perform
 * blocking JDBC calls: callers (see [ChatService]) run them on an IO dispatcher.
 *
 * Only non-deleted messages of non-deleted routes are visible.
 */
interface ChatRepository {

    /** Route existence + membership check in a single transaction. */
    suspend fun access(routeId: Long, userId: Long): ChatRouteAccess

    /**
     * Ids of every user allowed to read [routeId]'s chat: the route creator plus
     * all `walk_participants` rows. Empty when the route is missing/deleted.
     *
     * This is the audience of the user-level WebSocket fan-out and is queried at
     * broadcast time, so joins/leaves are visible immediately.
     */
    suspend fun routeAudience(routeId: Long): Set<Long>

    /** Title of the non-deleted route, or `null` when the route is missing/deleted. */
    suspend fun routeTitle(routeId: Long): String?

    /** Non-deleted messages of [routeId] with `id > afterId`, ordered by `id ASC`. */
    suspend fun list(routeId: Long, afterId: Long?, limit: Int): List<ChatMessageRecord>

    /** Non-deleted message of this route; `null` when missing, deleted or from another route. */
    suspend fun findById(routeId: Long, messageId: Long): ChatMessageRecord?

    /** Inserts a message; the `client_id` unique index resolves idempotent replays. */
    suspend fun create(
        routeId: Long,
        senderId: Long,
        clientId: UUID?,
        message: String,
        now: OffsetDateTime,
        replyToId: Long? = null,
        replyToSender: String? = null,
        replyToText: String? = null,
        imageUrl: String? = null,
    ): ChatInsertResult

    /** Soft delete (`deleted_at = now()`, `version + 1`); `true` when a row was updated. */
    suspend fun softDelete(routeId: Long, messageId: Long, now: OffsetDateTime): Boolean

    /**
     * Unread counters over every active route where [userId] is owner or participant.
     * Counts non-deleted messages with `id > last_read_id` (0 when no read marker
     * exists) whose sender is not [userId] (messages whose author was deleted,
     * `sender_id IS NULL`, still count). Only routes with a positive count are
     * returned, ordered by route id.
     */
    suspend fun unreadCounts(userId: Long): List<UnreadCountRecord>

    /**
     * Upserts the read cursor of ([userId], [routeId]) and returns the persisted
     * value. The cursor never decreases: a lower [lastMessageId] is ignored.
     */
    suspend fun markRead(
        userId: Long,
        routeId: Long,
        lastMessageId: Long,
        now: OffsetDateTime,
    ): Long
}

class ExposedChatRepository : ChatRepository {

    override suspend fun access(routeId: Long, userId: Long): ChatRouteAccess = transaction {
        val route = RoutesTable
            .select(RoutesTable.creatorId)
            .where {
                (RoutesTable.id eq EntityID(routeId, RoutesTable)) and
                    RoutesTable.deletedAt.isNull()
            }
            .limit(1)
            .singleOrNull() ?: return@transaction ChatRouteAccess.RouteNotFound

        if (route[RoutesTable.creatorId].value == userId) {
            return@transaction ChatRouteAccess.Allowed(owner = true)
        }

        val creatorId = route[RoutesTable.creatorId].value
        val blocked = UserBlocksTable.selectAll().where {
            ((UserBlocksTable.blockerId eq userId) and (UserBlocksTable.blockedId eq creatorId)) or
                ((UserBlocksTable.blockerId eq creatorId) and (UserBlocksTable.blockedId eq userId))
        }.any()
        if (blocked) return@transaction ChatRouteAccess.RouteNotFound

        val isParticipant = WalkParticipantsTable.selectAll()
            .where {
                (WalkParticipantsTable.routeId eq EntityID(routeId, RoutesTable)) and
                    (WalkParticipantsTable.userId eq EntityID(userId, Users))
            }
            .limit(1)
            .any()

        if (isParticipant) ChatRouteAccess.Allowed(owner = false) else ChatRouteAccess.Forbidden
    }

    override suspend fun routeAudience(routeId: Long): Set<Long> = transaction {
        val route = RoutesTable
            .select(RoutesTable.creatorId)
            .where {
                (RoutesTable.id eq EntityID(routeId, RoutesTable)) and
                    RoutesTable.deletedAt.isNull()
            }
            .limit(1)
            .singleOrNull() ?: return@transaction emptySet()

        // One extra query instead of a UNION: both lookups use an index
        // (`routes_pkey`, `walk_participants(route_id, user_id)`).
        val audience = mutableSetOf(route[RoutesTable.creatorId].value)
        WalkParticipantsTable
            .select(WalkParticipantsTable.userId)
            .where { WalkParticipantsTable.routeId eq EntityID(routeId, RoutesTable) }
            .forEach { audience += it[WalkParticipantsTable.userId].value }
        val creatorId = route[RoutesTable.creatorId].value
        val blocked = UserBlocksTable.selectAll().where {
            ((UserBlocksTable.blockerId eq creatorId) and (UserBlocksTable.blockedId inList audience)) or
                ((UserBlocksTable.blockedId eq creatorId) and (UserBlocksTable.blockerId inList audience))
        }.flatMap { row ->
            listOf(row[UserBlocksTable.blockerId], row[UserBlocksTable.blockedId])
        }
        audience.removeAll(blocked.toSet())
        audience
    }

    override suspend fun routeTitle(routeId: Long): String? = transaction {
        RoutesTable
            .select(RoutesTable.title)
            .where {
                (RoutesTable.id eq EntityID(routeId, RoutesTable)) and
                    RoutesTable.deletedAt.isNull()
            }
            .limit(1)
            .singleOrNull()
            ?.get(RoutesTable.title)
    }

    override suspend fun list(routeId: Long, afterId: Long?, limit: Int): List<ChatMessageRecord> =
        transaction {
            messagesWithSender()
                .selectAll()
                .where { listPredicate(routeId, afterId) }
                .orderBy(ChatMessagesTable.id to SortOrder.ASC)
                .limit(limit)
                .map { it.toRecord() }
        }

    override suspend fun findById(routeId: Long, messageId: Long): ChatMessageRecord? = transaction {
        messagesWithSender()
            .selectAll()
            .where {
                (ChatMessagesTable.routeId eq EntityID(routeId, RoutesTable)) and
                    (ChatMessagesTable.id eq EntityID(messageId, ChatMessagesTable)) and
                    ChatMessagesTable.deletedAt.isNull()
            }
            .limit(1)
            .singleOrNull()
            ?.toRecord()
    }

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
        // A unique violation aborts the PostgreSQL transaction, so the replay lookup
        // must happen in a fresh transaction after the failed insert has rolled back.
        val created = try {
            transaction {
                val id = ChatMessagesTable.insertAndGetId {
                    it[ChatMessagesTable.clientId] = clientId
                    it[ChatMessagesTable.routeId] = EntityID(routeId, RoutesTable)
                    it[ChatMessagesTable.senderId] = EntityID(senderId, Users)
                it[ChatMessagesTable.message] = message
                it[ChatMessagesTable.replyToId] = replyToId
                it[ChatMessagesTable.replyToSender] = replyToSender
                it[ChatMessagesTable.replyToText] = replyToText
                it[ChatMessagesTable.imageUrl] = imageUrl
                    it[ChatMessagesTable.createdAt] = now
                    it[ChatMessagesTable.updatedAt] = now
                }.value

                requireNotNull(load(routeId, id)) {
                    "Message $id was not found right after insertion"
                }
            }
        } catch (e: ExposedSQLException) {
            return when {
                // Only a clientId can collide: `client_id` is the sole unique column here.
                e.isUniqueViolation() -> resolveReplay(routeId, senderId, clientId)
                // The route was deleted between the access check and the insert.
                e.isForeignKeyViolation() -> throw NotFoundException("Route not found")
                else -> throw e
            }
        }

        return ChatInsertResult.Created(created)
    }

    override suspend fun softDelete(routeId: Long, messageId: Long, now: OffsetDateTime): Boolean =
        transaction {
            val current = ChatMessagesTable
                .select(ChatMessagesTable.version)
                .where {
                    (ChatMessagesTable.routeId eq EntityID(routeId, RoutesTable)) and
                        (ChatMessagesTable.id eq EntityID(messageId, ChatMessagesTable)) and
                        ChatMessagesTable.deletedAt.isNull()
                }
                .limit(1)
                .singleOrNull() ?: return@transaction false

            ChatMessagesTable.update({
                (ChatMessagesTable.routeId eq EntityID(routeId, RoutesTable)) and
                    (ChatMessagesTable.id eq EntityID(messageId, ChatMessagesTable)) and
                    ChatMessagesTable.deletedAt.isNull()
            }) {
                it[deletedAt] = now
                it[updatedAt] = now
                it[version] = current[ChatMessagesTable.version] + 1
            } > 0
        }

    override suspend fun unreadCounts(userId: Long): List<UnreadCountRecord> = transaction {
        val userEntity = EntityID(userId, Users)
        val unread = ChatMessagesTable.id.count()

        // One row per accessible route: LEFT JOINs keep routes with no read marker
        // and no messages, while the join constraints restrict reads/participants to
        // this user and count only other people's non-deleted messages above the cursor.
        RoutesTable
            .leftJoin(ChatReadsTable) {
                (ChatReadsTable.routeId eq RoutesTable.id) and (ChatReadsTable.userId eq userEntity)
            }
            .leftJoin(WalkParticipantsTable) {
                (WalkParticipantsTable.routeId eq RoutesTable.id) and
                    (WalkParticipantsTable.userId eq userEntity)
            }
            .leftJoin(ChatMessagesTable) {
                (ChatMessagesTable.routeId eq RoutesTable.id) and
                    ChatMessagesTable.deletedAt.isNull() and
                    (ChatMessagesTable.senderId.isNull() or (ChatMessagesTable.senderId neq userEntity)) and
                    (
                        ChatReadsTable.lastReadId.isNull() or
                            (ChatMessagesTable.id greater ChatReadsTable.lastReadId)
                        )
            }
            .select(RoutesTable.id, unread)
            .where {
                RoutesTable.deletedAt.isNull() and
                    ((RoutesTable.creatorId eq userEntity) or (WalkParticipantsTable.userId eq userEntity))
            }
            .groupBy(RoutesTable.id)
            .orderBy(RoutesTable.id to SortOrder.ASC)
            .mapNotNull { row ->
                val count = row[unread]
                if (count > 0) UnreadCountRecord(row[RoutesTable.id].value, count) else null
            }
    }

    override suspend fun markRead(
        userId: Long,
        routeId: Long,
        lastMessageId: Long,
        now: OffsetDateTime,
    ): Long {
        val userEntity = EntityID(userId, Users)
        val routeEntity = EntityID(routeId, RoutesTable)
        return try {
            transaction {
                // INSERT ... ON CONFLICT DO NOTHING, then a conditional UPDATE: the
                // composite PK deduplicates concurrent first calls, and `last_read_id < ?`
                // guarantees the cursor only ever moves forward.
                val inserted = ChatReadsTable.insertIgnore {
                    it[ChatReadsTable.userId] = userEntity
                    it[ChatReadsTable.routeId] = routeEntity
                    it[ChatReadsTable.lastReadId] = lastMessageId
                    it[ChatReadsTable.updatedAt] = now
                }.insertedCount > 0

                if (!inserted) {
                    ChatReadsTable.update({
                        (ChatReadsTable.userId eq userEntity) and
                            (ChatReadsTable.routeId eq routeEntity) and
                            (ChatReadsTable.lastReadId less lastMessageId)
                    }) {
                        it[ChatReadsTable.lastReadId] = lastMessageId
                        it[ChatReadsTable.updatedAt] = now
                    }
                }

                ChatReadsTable.select(ChatReadsTable.lastReadId)
                    .where {
                        (ChatReadsTable.userId eq userEntity) and
                            (ChatReadsTable.routeId eq routeEntity)
                    }
                    .limit(1)
                    .single()[ChatReadsTable.lastReadId]
            }
        } catch (e: ExposedSQLException) {
            // The route was deleted between the service access check and the upsert.
            if (e.isForeignKeyViolation()) throw NotFoundException("Route not found")
            throw e
        }
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    /** LEFT JOIN keeps messages whose author was deleted (`sender_id = NULL`). */
    private fun messagesWithSender() = ChatMessagesTable.leftJoin(Users)

    private fun listPredicate(routeId: Long, afterId: Long?): Op<Boolean> = Op.build {
        var predicate: Op<Boolean> =
            (ChatMessagesTable.routeId eq EntityID(routeId, RoutesTable)) and
                ChatMessagesTable.deletedAt.isNull()
        if (afterId != null) {
            predicate = predicate and (ChatMessagesTable.id greater EntityID(afterId, ChatMessagesTable))
        }
        predicate
    }

    private fun load(routeId: Long, messageId: Long): ChatMessageRecord? =
        messagesWithSender()
            .selectAll()
            .where {
                (ChatMessagesTable.routeId eq EntityID(routeId, RoutesTable)) and
                    (ChatMessagesTable.id eq EntityID(messageId, ChatMessagesTable))
            }
            .limit(1)
            .singleOrNull()
            ?.toRecord()

    private fun resolveReplay(
        routeId: Long,
        senderId: Long,
        clientId: UUID?,
    ): ChatInsertResult {
        if (clientId == null) return ChatInsertResult.ClientIdConflict

        val existing = transaction {
            messagesWithSender()
                .selectAll()
                .where { ChatMessagesTable.clientId eq clientId }
                .limit(1)
                .singleOrNull()
                ?.toRecord()
        } ?: return ChatInsertResult.ClientIdConflict

        return if (
            existing.routeId == routeId &&
            existing.senderId == senderId &&
            existing.deletedAt == null
        ) {
            ChatInsertResult.Replayed(existing)
        } else {
            ChatInsertResult.ClientIdConflict
        }
    }

    private fun ResultRow.toRecord(): ChatMessageRecord = ChatMessageRecord(
        id = this[ChatMessagesTable.id].value,
        routeId = this[ChatMessagesTable.routeId].value,
        senderId = this[ChatMessagesTable.senderId]?.value,
        senderName = this.getOrNull(Users.username),
        message = this[ChatMessagesTable.message],
        clientId = this[ChatMessagesTable.clientId],
        createdAt = this[ChatMessagesTable.createdAt],
        deletedAt = this[ChatMessagesTable.deletedAt],
        replyToId = this[ChatMessagesTable.replyToId],
        replyToSender = this[ChatMessagesTable.replyToSender],
        replyToText = this[ChatMessagesTable.replyToText],
        imageUrl = this[ChatMessagesTable.imageUrl],
    )
}
