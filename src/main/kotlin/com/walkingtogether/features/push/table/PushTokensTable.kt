package com.walkingtogether.features.push.table

import com.walkingtogether.features.auth.table.Users
import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone

/**
 * `push_tokens` mapping. The schema is owned by Flyway (`V3__push_tokens.sql`);
 * Exposed only reads/writes rows and never creates DDL.
 *
 * `token` is globally UNIQUE: a device token belongs to exactly one account, and
 * registering it for another user reassigns the row instead of duplicating it.
 */
object PushTokensTable : LongIdTable("push_tokens", "id") {
    val userId = reference("user_id", Users, onDelete = ReferenceOption.CASCADE)
    val token = text("token").uniqueIndex()
    val platform = varchar("platform", 32).default("RUSTORE")
    val createdAt = timestampWithTimeZone("created_at")
    val updatedAt = timestampWithTimeZone("updated_at")
}
