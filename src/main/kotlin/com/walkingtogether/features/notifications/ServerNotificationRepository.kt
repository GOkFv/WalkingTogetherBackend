package com.walkingtogether.features.notifications

import com.walkingtogether.features.auth.table.Users
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.greater
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.time.OffsetDateTime

/** One inbox row to persist; shared by every notification producer (see `ServerNotificationService`). */
data class NewServerNotification(
    val userId: Long,
    val type: String,
    val title: String,
    val body: String,
    val actorId: Long? = null,
    val actorName: String? = null,
    val routeId: Long? = null,
    val routeTitle: String? = null,
    val inviteCode: String? = null,
    val createdAt: OffsetDateTime,
)

/**
 * Persistence boundary for the server notification inbox. Implementations may
 * perform blocking JDBC calls; callers run them on an IO dispatcher.
 */
interface ServerNotificationRepository {

    /** Inserts all rows in one transaction and returns how many were written. */
    suspend fun createAll(notifications: List<NewServerNotification>): Int

    /**
     * Notifications of one user ascending by id.
     *  - [afterId] null/0: the latest [limit] rows (still returned ascending).
     *  - [afterId] > 0: rows with `id > afterId`, ascending, at most [limit].
     */
    suspend fun list(userId: Long, afterId: Long?, limit: Int): List<ServerNotificationDto>

    /** Marks only rows owned by [userId] that are still unread; returns updated row count. */
    suspend fun markRead(userId: Long, ids: List<Long>, now: OffsetDateTime): Int
}

class ExposedServerNotificationRepository : ServerNotificationRepository {

    override suspend fun createAll(notifications: List<NewServerNotification>): Int =
        if (notifications.isEmpty()) 0 else transaction {
            notifications.forEach { notification ->
                ServerNotificationsTable.insert {
                    it[userId] = EntityID(notification.userId, Users)
                    it[type] = notification.type
                    it[title] = notification.title
                    it[body] = notification.body
                    it[actorId] = notification.actorId?.let { actorId -> EntityID(actorId, Users) }
                    it[actorName] = notification.actorName
                    it[routeId] = notification.routeId
                    it[routeTitle] = notification.routeTitle
                    it[inviteCode] = notification.inviteCode
                    it[createdAt] = notification.createdAt
                }
            }
            notifications.size
        }

    override suspend fun list(userId: Long, afterId: Long?, limit: Int): List<ServerNotificationDto> =
        transaction {
            val condition = ServerNotificationsTable.userId eq EntityID(userId, Users)
            if (afterId != null && afterId > 0L) {
                ServerNotificationsTable.selectAll()
                    .where {
                        condition and
                            (ServerNotificationsTable.id greater EntityID(afterId, ServerNotificationsTable))
                    }
                    .orderBy(ServerNotificationsTable.id to SortOrder.ASC)
                    .limit(limit)
                    .map { it.toDto() }
            } else {
                ServerNotificationsTable.selectAll()
                    .where { condition }
                    .orderBy(ServerNotificationsTable.id to SortOrder.DESC)
                    .limit(limit)
                    .toList()
                    .reversed()
                    .map { it.toDto() }
            }
        }

    override suspend fun markRead(userId: Long, ids: List<Long>, now: OffsetDateTime): Int {
        if (ids.isEmpty()) return 0
        return transaction {
            ServerNotificationsTable.update({
                (ServerNotificationsTable.userId eq EntityID(userId, Users)) and
                    (ServerNotificationsTable.id inList ids.map { EntityID(it, ServerNotificationsTable) }) and
                    ServerNotificationsTable.readAt.isNull()
            }) {
                it[readAt] = now
            }
        }
    }

    private fun org.jetbrains.exposed.sql.ResultRow.toDto() = ServerNotificationDto(
        id = this[ServerNotificationsTable.id].value,
        type = this[ServerNotificationsTable.type],
        title = this[ServerNotificationsTable.title],
        body = this[ServerNotificationsTable.body],
        actorId = this[ServerNotificationsTable.actorId]?.value,
        actorName = this[ServerNotificationsTable.actorName],
        routeId = this[ServerNotificationsTable.routeId],
        routeTitle = this[ServerNotificationsTable.routeTitle],
        inviteCode = this[ServerNotificationsTable.inviteCode],
        createdAt = this[ServerNotificationsTable.createdAt].toString(),
        read = this[ServerNotificationsTable.readAt] != null,
    )
}
