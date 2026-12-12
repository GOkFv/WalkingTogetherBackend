package com.walkingtogether.features.participants.table

import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.routes.table.RoutesTable
import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone

/**
 * `walk_participants` mapping: a user joined to a route. The schema itself is owned
 * by Flyway (`V2__domain.sql`); Exposed never creates DDL.
 *
 * `UNIQUE (route_id, user_id)` makes joining idempotent, and the triggers
 * `walk_participants_count_ins/del` keep `routes.current_participants` in sync.
 */
object WalkParticipantsTable : LongIdTable("walk_participants", "id") {
    val routeId = reference("route_id", RoutesTable, onDelete = ReferenceOption.CASCADE)
    val userId = reference("user_id", Users, onDelete = ReferenceOption.CASCADE)
    val clientId = uuid("client_id").nullable().uniqueIndex()
    val joinedAt = timestampWithTimeZone("joined_at")
    val createdAt = timestampWithTimeZone("created_at")
    val updatedAt = timestampWithTimeZone("updated_at")
    val version = integer("version").default(1)

    init {
        uniqueIndex(routeId, userId)
    }
}
