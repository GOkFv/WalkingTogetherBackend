package com.walkingtogether.features.chat.table

import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.routes.table.RoutesTable
import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone

/**
 * `chat_messages` mapping. The schema is owned by Flyway (`V2__domain.sql`);
 * Exposed only reads/writes rows and never creates DDL.
 *
 * The DDL keeps `route_id` nullable for legacy compatibility, but this API is
 * route-scoped and always writes a route id, so the mapping declares it non-null.
 * `sender_id` really is nullable (`ON DELETE SET NULL`), so messages survive when
 * their author is deleted and `senderName` degrades to `null`.
 *
 * `client_id` is globally `UNIQUE`: it doubles as the per-client idempotency key.
 */
object ChatMessagesTable : LongIdTable("chat_messages", "id") {
    val clientId = uuid("client_id").nullable().uniqueIndex()
    val routeId = reference("route_id", RoutesTable, onDelete = ReferenceOption.CASCADE)
    val senderId = reference("sender_id", Users, onDelete = ReferenceOption.SET_NULL).nullable()
    val message = text("message")
    val createdAt = timestampWithTimeZone("created_at")
    val updatedAt = timestampWithTimeZone("updated_at")
    val deletedAt = timestampWithTimeZone("deleted_at").nullable()
    val version = integer("version").default(1)
    val replyToId = long("reply_to_id").nullable()
    val replyToSender = varchar("reply_to_sender", 100).nullable()
    val replyToText = varchar("reply_to_text", 500).nullable()
    val imageUrl = varchar("image_url", 500).nullable()
}
