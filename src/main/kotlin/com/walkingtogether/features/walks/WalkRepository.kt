package com.walkingtogether.features.walks

import com.walkingtogether.core.database.isForeignKeyViolation
import com.walkingtogether.core.database.isUniqueViolation
import com.walkingtogether.core.http.ConflictException
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.routes.table.RoutesTable
import com.walkingtogether.features.walks.table.WalkTrackPointsTable
import com.walkingtogether.features.walks.table.WalksTable
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.exceptions.ExposedSQLException
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.insertIgnore
import org.jetbrains.exposed.sql.select
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.time.OffsetDateTime
import java.util.UUID

// ---------------------------------------------------------------------------
// Internal domain records (not serializable: API shapes live in models/)
// ---------------------------------------------------------------------------

data class WalkRecord(
    val id: Long,
    val clientId: UUID?,
    val userId: Long,
    val routeId: Long?,
    val mode: String,
    val status: String,
    val title: String?,
    val startedAt: OffsetDateTime,
    val finishedAt: OffsetDateTime?,
    val distanceKm: Double,
    val avgSpeedKmh: Double?,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
    val version: Int,
)

/** Stored GPS point of a walk (API shape lives in `models/`). */
data class WalkTrackPointRecord(
    val seq: Int,
    val latitude: Double,
    val longitude: Double,
    val recordedAt: OffsetDateTime,
    val accuracy: Double?,
    /** `true` on the first point of a segment explicitly started by the client. */
    val startsNewSegment: Boolean = false,
)

/**
 * Persistence boundary for walks. Implementations may perform blocking JDBC calls:
 * callers (see [WalkService]) run them on an IO dispatcher.
 *
 * Only non-deleted walks are visible: every lookup filters `deleted_at IS NULL`.
 */
interface WalkRepository {

    suspend fun create(userId: Long, walk: NewWalk): WalkRecord

    suspend fun findActiveById(id: Long): WalkRecord?

    /** Writes all mutable columns of [walk] and returns the persisted state. */
    suspend fun update(walk: WalkRecord): WalkRecord?

    /**
     * Appends track points, skipping ones whose (`walk_id`, `seq`) already exists.
     * Returns the number of rows actually inserted.
     */
    suspend fun insertTrackPoints(walkId: Long, points: List<NewTrackPoint>): Int

    suspend fun listByUser(userId: Long, limit: Int, offset: Int): List<WalkRecord>

    suspend fun countByUser(userId: Long): Long

    /**
     * Soft delete (`deleted_at = now`, `version + 1`); `true` when an active walk
     * was updated. An already deleted walk returns `false` (the API maps it to 404).
     */
    suspend fun softDelete(id: Long, now: OffsetDateTime): Boolean

    /** Track points of [walkId] ordered by `seq ASC, recorded_at ASC, id ASC`. */
    suspend fun listTrackPoints(walkId: Long): List<WalkTrackPointRecord>
}

class ExposedWalkRepository : WalkRepository {

    override suspend fun create(userId: Long, walk: NewWalk): WalkRecord = transaction {
        val walkId = try {
            WalksTable.insertAndGetId {
                it[WalksTable.clientId] = walk.clientId
                it[WalksTable.userId] = EntityID(userId, Users)
                it[WalksTable.routeId] = walk.routeId?.let { routeId -> EntityID(routeId, RoutesTable) }
                it[WalksTable.mode] = walk.mode
                it[WalksTable.status] = WalkValidation.STATUS_IN_PROGRESS
                it[WalksTable.title] = walk.title
                it[WalksTable.startedAt] = walk.startedAt
            }.value
        } catch (e: ExposedSQLException) {
            when {
                e.isForeignKeyViolation() -> throw NotFoundException("Route not found")
                e.isUniqueViolation() -> throw ConflictException(
                    "Walk with this clientId already exists",
                    "client_id_conflict",
                )
                else -> throw e
            }
        }

        requireNotNull(load(walkId)) { "Walk $walkId was not found right after insertion" }
    }

    override suspend fun findActiveById(id: Long): WalkRecord? = transaction { load(id) }

    override suspend fun update(walk: WalkRecord): WalkRecord? = transaction {
        val updated = WalksTable.update({
            (WalksTable.id eq EntityID(walk.id, WalksTable)) and WalksTable.deletedAt.isNull()
        }) {
            it[WalksTable.title] = walk.title
            it[WalksTable.status] = walk.status
            it[WalksTable.finishedAt] = walk.finishedAt
            it[WalksTable.distanceKm] = walk.distanceKm
            it[WalksTable.avgSpeedKmh] = walk.avgSpeedKmh
            it[WalksTable.version] = walk.version
            it[WalksTable.updatedAt] = walk.updatedAt
        }
        if (updated == 0) null else load(walk.id)
    }

    override suspend fun insertTrackPoints(walkId: Long, points: List<NewTrackPoint>): Int {
        if (points.isEmpty()) return 0
        return transaction {
            val now = OffsetDateTime.now(java.time.ZoneOffset.UTC)
            // INSERT ... ON CONFLICT DO NOTHING: the unique (walk_id, seq) index is the dedup source of truth.
            points.count { point ->
                WalkTrackPointsTable.insertIgnore {
                    it[WalkTrackPointsTable.walkId] = EntityID(walkId, WalksTable)
                    it[WalkTrackPointsTable.seq] = point.seq
                    it[WalkTrackPointsTable.latitude] = point.latitude
                    it[WalkTrackPointsTable.longitude] = point.longitude
                    it[WalkTrackPointsTable.recordedAt] = point.recordedAt
                    it[WalkTrackPointsTable.accuracy] = point.accuracy
                    it[WalkTrackPointsTable.startsNewSegment] = point.startsNewSegment
                    it[WalkTrackPointsTable.createdAt] = now
                }.insertedCount > 0
            }
        }
    }

    override suspend fun listByUser(userId: Long, limit: Int, offset: Int): List<WalkRecord> = transaction {
        WalksTable.selectAll()
            .where { (WalksTable.userId eq EntityID(userId, Users)) and WalksTable.deletedAt.isNull() }
            .orderBy(WalksTable.startedAt to SortOrder.DESC, WalksTable.id to SortOrder.DESC)
            .limit(limit, offset.toLong())
            .map { it.toWalkRecord() }
    }

    override suspend fun countByUser(userId: Long): Long = transaction {
        WalksTable.selectAll()
            .where { (WalksTable.userId eq EntityID(userId, Users)) and WalksTable.deletedAt.isNull() }
            .count()
    }

    override suspend fun softDelete(id: Long, now: OffsetDateTime): Boolean = transaction {
        val current = WalksTable
            .select(WalksTable.version)
            .where {
                (WalksTable.id eq EntityID(id, WalksTable)) and WalksTable.deletedAt.isNull()
            }
            .limit(1)
            .singleOrNull() ?: return@transaction false

        WalksTable.update({
            (WalksTable.id eq EntityID(id, WalksTable)) and WalksTable.deletedAt.isNull()
        }) {
            it[deletedAt] = now
            it[updatedAt] = now
            it[version] = current[WalksTable.version] + 1
        } > 0
    }

    override suspend fun listTrackPoints(walkId: Long): List<WalkTrackPointRecord> = transaction {
        WalkTrackPointsTable.selectAll()
            .where { WalkTrackPointsTable.walkId eq EntityID(walkId, WalksTable) }
            .orderBy(
                WalkTrackPointsTable.seq to SortOrder.ASC,
                WalkTrackPointsTable.recordedAt to SortOrder.ASC,
                WalkTrackPointsTable.id to SortOrder.ASC,
            )
            .map { row ->
                WalkTrackPointRecord(
                    seq = row[WalkTrackPointsTable.seq],
                    latitude = row[WalkTrackPointsTable.latitude],
                    longitude = row[WalkTrackPointsTable.longitude],
                    recordedAt = row[WalkTrackPointsTable.recordedAt],
                    accuracy = row[WalkTrackPointsTable.accuracy],
                    startsNewSegment = row[WalkTrackPointsTable.startsNewSegment],
                )
            }
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private fun load(walkId: Long): WalkRecord? =
        WalksTable.selectAll()
            .where { (WalksTable.id eq EntityID(walkId, WalksTable)) and WalksTable.deletedAt.isNull() }
            .limit(1)
            .singleOrNull()
            ?.toWalkRecord()

    private fun ResultRow.toWalkRecord(): WalkRecord = WalkRecord(
        id = this[WalksTable.id].value,
        clientId = this[WalksTable.clientId],
        userId = this[WalksTable.userId].value,
        routeId = this[WalksTable.routeId]?.value,
        mode = this[WalksTable.mode],
        status = this[WalksTable.status],
        title = this[WalksTable.title],
        startedAt = this[WalksTable.startedAt],
        finishedAt = this[WalksTable.finishedAt],
        distanceKm = this[WalksTable.distanceKm],
        avgSpeedKmh = this[WalksTable.avgSpeedKmh],
        createdAt = this[WalksTable.createdAt],
        updatedAt = this[WalksTable.updatedAt],
        version = this[WalksTable.version],
    )
}
