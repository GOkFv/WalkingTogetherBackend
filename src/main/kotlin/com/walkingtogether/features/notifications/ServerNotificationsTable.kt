package com.walkingtogether.features.notifications

import com.walkingtogether.features.auth.table.Users
import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone

/**
 * `server_notifications` mapping. Schema is owned by Flyway (`V29__server_notifications.sql`).
 *
 * [routeId] is intentionally a plain column (no FK): the route title and id stay
 * readable in the inbox even after the route is soft-deleted or its owner is
 * removed. [userId] cascades with the user; [actorId] is nulled if the actor
 * later disappears while [actorName] keeps the display name.
 */
object ServerNotificationsTable : LongIdTable("server_notifications", "id") {
    val userId = reference("user_id", Users, onDelete = ReferenceOption.CASCADE)
    val type = varchar("type", 32)
    val title = varchar("title", 200)
    val body = text("body")
    val actorId = optReference("actor_id", Users, onDelete = ReferenceOption.SET_NULL)
    val actorName = varchar("actor_name", 120).nullable()
    val routeId = long("route_id").nullable()
    val routeTitle = varchar("route_title", 120).nullable()
    val inviteCode = varchar("invite_code", 32).nullable()
    val createdAt = timestampWithTimeZone("created_at")
    val readAt = timestampWithTimeZone("read_at").nullable()
}
