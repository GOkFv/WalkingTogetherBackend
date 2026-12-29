package com.walkingtogether.features.routes.table

import com.walkingtogether.features.auth.table.Users
import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone

/**
 * `routes` mapping. The schema itself is owned by Flyway (`V2__domain.sql`):
 * Exposed only reads/writes rows, it never creates DDL.
 */
object RoutesTable : LongIdTable("routes", "id") {
    val clientId = uuid("client_id").nullable().uniqueIndex()
    val creatorId = reference("creator_id", Users, onDelete = ReferenceOption.CASCADE)
    val title = varchar("title", 120)
    val description = text("description").nullable()
    val city = varchar("city", 120).nullable()
    val regionId = varchar("region_id", 24).nullable()
    val type = varchar("type", 32).default("walking")
    val difficulty = varchar("difficulty", 16).default("easy")
    val startsAt = timestampWithTimeZone("starts_at").nullable()
    val maxParticipants = integer("max_participants").default(10_000)
    val currentParticipants = integer("current_participants").default(0)
    val status = varchar("status", 16).default("ACTIVE")
    val visibility = varchar("visibility", 16).default("PUBLIC")
    val interests = text("interests").nullable()
    val createdAt = timestampWithTimeZone("created_at")
    val updatedAt = timestampWithTimeZone("updated_at")
    val deletedAt = timestampWithTimeZone("deleted_at").nullable()
    val version = integer("version").default(1)
}

/** `route_points` mapping: ordered geometry of a route (`seq` 0..N, unique per route). */
object RoutePointsTable : LongIdTable("route_points", "id") {
    val routeId = reference("route_id", RoutesTable, onDelete = ReferenceOption.CASCADE)
    val seq = integer("seq")
    val latitude = double("latitude")
    val longitude = double("longitude")
    val kind = varchar("kind", 16).default("mid")
    val createdAt = timestampWithTimeZone("created_at")
    val updatedAt = timestampWithTimeZone("updated_at")
    val version = integer("version").default(1)

    init {
        uniqueIndex(routeId, seq)
    }
}
