package com.walkingtogether.features.walks.table

import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.routes.table.RoutesTable
import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone

/**
 * `walks` mapping. Schema is owned by Flyway (`V2__domain.sql`);
 * Exposed only reads/writes rows.
 */
object WalksTable : LongIdTable("walks", "id") {
    val clientId = uuid("client_id").nullable().uniqueIndex()
    val userId = reference("user_id", Users, onDelete = ReferenceOption.CASCADE)
    val routeId = optReference("route_id", RoutesTable, onDelete = ReferenceOption.SET_NULL)
    val mode = varchar("mode", 16).default("WALK")
    val status = varchar("status", 16).default("IN_PROGRESS")
    val title = varchar("title", 120).nullable()
    val startedAt = timestampWithTimeZone("started_at")
    val finishedAt = timestampWithTimeZone("finished_at").nullable()
    val distanceKm = double("distance_km").default(0.0)
    val avgSpeedKmh = double("avg_speed_kmh").nullable()
    val createdAt = timestampWithTimeZone("created_at")
    val updatedAt = timestampWithTimeZone("updated_at")
    val deletedAt = timestampWithTimeZone("deleted_at").nullable()
    val version = integer("version").default(1)
}

/** `walk_track_points`: append-only GPS log, deduplicated by (`walk_id`, `seq`). */
object WalkTrackPointsTable : LongIdTable("walk_track_points", "id") {
    val walkId = reference("walk_id", WalksTable, onDelete = ReferenceOption.CASCADE)
    val seq = integer("seq")
    val latitude = double("latitude")
    val longitude = double("longitude")
    val recordedAt = timestampWithTimeZone("recorded_at")
    val accuracy = double("accuracy").nullable()
    /** Explicit recording-segment boundary from the client (V35); legacy rows are `false`. */
    val startsNewSegment = bool("starts_new_segment").default(false)
    val createdAt = timestampWithTimeZone("created_at")

    init {
        uniqueIndex(walkId, seq)
    }
}
