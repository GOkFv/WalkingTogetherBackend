package com.walkingtogether.features.invites.table

import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.routes.table.RoutesTable
import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone

/**
 * `invites` mapping. The schema itself is owned by Flyway (`V2__domain.sql`):
 * Exposed only reads/writes rows, it never creates DDL.
 *
 * The V2 table has no `updated_at`/`version` columns (only `created_at`), so
 * they are intentionally not mapped here. `expires_at` is nullable in the schema;
 * invites created by the API always set it.
 */
object InvitesTable : LongIdTable("invites", "id") {
    val code = varchar("code", 64).uniqueIndex()
    val routeId = reference("route_id", RoutesTable, onDelete = ReferenceOption.CASCADE)
    val createdBy = reference("created_by", Users, onDelete = ReferenceOption.CASCADE)
    val expiresAt = timestampWithTimeZone("expires_at").nullable()
    val maxUses = integer("max_uses")
    val uses = integer("uses").default(0)
    val createdAt = timestampWithTimeZone("created_at")
}
