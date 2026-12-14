package com.walkingtogether.features.chat.table

import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.routes.table.RoutesTable
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone

/**
 * `chat_reads` mapping (Flyway V4): per-user, per-route read cursor. The schema
 * is owned by Flyway; Exposed only reads/writes rows.
 *
 * `last_read_id` is the exclusive cursor for unread messages: messages with a
 * greater id are unread. The composite PK `(user_id, route_id)` makes the
 * `POST /routes/{id}/read` upsert idempotent, and the repository never lowers
 * an existing cursor.
 */
object ChatReadsTable : Table("chat_reads") {
    val userId = reference("user_id", Users, onDelete = ReferenceOption.CASCADE)
    val routeId = reference("route_id", RoutesTable, onDelete = ReferenceOption.CASCADE)
    val lastReadId = long("last_read_id").default(0L)
    val updatedAt = timestampWithTimeZone("updated_at")

    override val primaryKey = PrimaryKey(userId, routeId)
}
