package com.walkingtogether.features.notifications

import java.time.OffsetDateTime

/** In-memory [ServerNotificationRepository] for unit and Ktor tests (no database). */
class InMemoryServerNotificationRepository : ServerNotificationRepository {

    private data class Stored(val userId: Long, val dto: ServerNotificationDto)

    private val rows = mutableListOf<Stored>()
    private var nextId = 1L

    override suspend fun createAll(notifications: List<NewServerNotification>): Int = synchronized(this) {
        notifications.forEach { notification ->
            rows += Stored(
                userId = notification.userId,
                dto = ServerNotificationDto(
                    id = nextId++,
                    type = notification.type,
                    title = notification.title,
                    body = notification.body,
                    actorId = notification.actorId,
                    actorName = notification.actorName,
                    routeId = notification.routeId,
                    routeTitle = notification.routeTitle,
                    inviteCode = notification.inviteCode,
                    createdAt = notification.createdAt.toString(),
                    read = false,
                ),
            )
        }
        notifications.size
    }

    override suspend fun list(userId: Long, afterId: Long?, limit: Int): List<ServerNotificationDto> =
        synchronized(this) {
            val mine = rows.filter { it.userId == userId }.sortedBy { it.dto.id }
            if (afterId != null && afterId > 0L) {
                mine.filter { it.dto.id > afterId }.take(limit).map { it.dto }
            } else {
                mine.takeLast(limit).map { it.dto }
            }
        }

    override suspend fun markRead(userId: Long, ids: List<Long>, now: OffsetDateTime): Int =
        synchronized(this) {
            val targets = ids.toSet()
            var marked = 0
            for (index in rows.indices) {
                val row = rows[index]
                if (row.userId == userId && row.dto.id in targets && !row.dto.read) {
                    rows[index] = row.copy(dto = row.dto.copy(read = true))
                    marked++
                }
            }
            marked
        }

    /** Test helper: every stored row in insertion order, across all users. */
    fun stored(): List<ServerNotificationDto> = synchronized(this) { rows.map { it.dto } }

    fun containedIn(userId: Long): List<ServerNotificationDto> =
        synchronized(this) { rows.filter { it.userId == userId }.map { it.dto } }
}
