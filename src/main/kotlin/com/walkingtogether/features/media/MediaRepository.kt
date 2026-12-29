package com.walkingtogether.features.media

import com.walkingtogether.core.database.isForeignKeyViolation
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.media.table.UserMediaTable
import com.walkingtogether.features.routes.table.RoutesTable
import com.walkingtogether.features.walks.table.WalksTable
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.exceptions.ExposedSQLException
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.time.OffsetDateTime

// ---------------------------------------------------------------------------
// Internal domain records (not serializable: API shapes live in models/)
// ---------------------------------------------------------------------------

data class MediaRecord(
    val id: Long,
    val userId: Long,
    val routeId: Long?,
    val walkId: Long?,
    /** Direct-chat recipient; null for route/walk/plain media. */
    val directPeerId: Long? = null,
    val kind: String,
    val storagePath: String,
    val mimeType: String?,
    val sizeBytes: Long?,
    val latitude: Double?,
    val longitude: Double?,
    val createdAt: OffsetDateTime,
)

/** Data needed to insert a new media row (the file is already stored on disk). */
data class NewMedia(
    val userId: Long,
    val routeId: Long?,
    val walkId: Long?,
    val directPeerId: Long? = null,
    val kind: String,
    val storagePath: String,
    val mimeType: String?,
    val sizeBytes: Long?,
    val latitude: Double?,
    val longitude: Double?,
)

/**
 * Persistence boundary for user media. Implementations may perform blocking JDBC
 * calls: callers (see [MediaService]) run them on an IO dispatcher.
 *
 * Only non-deleted rows are visible: every lookup filters `deleted_at IS NULL`.
 */
interface MediaRepository {

    suspend fun create(media: NewMedia): MediaRecord

    suspend fun findActiveById(id: Long): MediaRecord?

    /** Media of one user, newest first, optionally filtered by route and/or walk. */
    suspend fun listByUser(userId: Long, routeId: Long?, walkId: Long?): List<MediaRecord>

    /** Soft delete (`deleted_at = now`); `true` when an active row was updated. */
    suspend fun softDelete(id: Long, now: OffsetDateTime): Boolean
}

class ExposedMediaRepository : MediaRepository {

    override suspend fun create(media: NewMedia): MediaRecord = transaction {
        val id = try {
            UserMediaTable.insertAndGetId {
                it[userId] = EntityID(media.userId, Users)
                it[routeId] = media.routeId?.let { routeId -> EntityID(routeId, RoutesTable) }
                it[walkId] = media.walkId?.let { walkId -> EntityID(walkId, WalksTable) }
                it[directPeerId] = media.directPeerId?.let { peerId -> EntityID(peerId, Users) }
                it[kind] = media.kind
                it[storagePath] = media.storagePath
                it[mimeType] = media.mimeType
                it[sizeBytes] = media.sizeBytes
                it[latitude] = media.latitude
                it[longitude] = media.longitude
            }.value
        } catch (e: ExposedSQLException) {
            // The route/walk may have been deleted between the ownership check and
            // the insert; the FK violation is reported as a plain 404.
            if (e.isForeignKeyViolation()) throw NotFoundException("Route or walk not found")
            throw e
        }

        requireNotNull(load(id)) { "Media $id was not found right after insertion" }
    }

    override suspend fun findActiveById(id: Long): MediaRecord? = transaction { load(id) }

    override suspend fun listByUser(userId: Long, routeId: Long?, walkId: Long?): List<MediaRecord> =
        transaction {
            UserMediaTable.selectAll()
                .where {
                    var condition = (UserMediaTable.userId eq EntityID(userId, Users)) and
                        UserMediaTable.deletedAt.isNull() and
                        // Direct-chat photos belong to the conversation, not to the
                        // regular route/walk/plain media library.
                        UserMediaTable.directPeerId.isNull()
                    routeId?.let { condition = condition and (UserMediaTable.routeId eq EntityID(it, RoutesTable)) }
                    walkId?.let { condition = condition and (UserMediaTable.walkId eq EntityID(it, WalksTable)) }
                    condition
                }
                .orderBy(UserMediaTable.id to SortOrder.DESC)
                .map { it.toMediaRecord() }
        }

    override suspend fun softDelete(id: Long, now: OffsetDateTime): Boolean = transaction {
        UserMediaTable.update({
            (UserMediaTable.id eq EntityID(id, UserMediaTable)) and UserMediaTable.deletedAt.isNull()
        }) {
            it[deletedAt] = now
        } > 0
    }

    private fun load(id: Long): MediaRecord? =
        UserMediaTable.selectAll()
            .where {
                (UserMediaTable.id eq EntityID(id, UserMediaTable)) and UserMediaTable.deletedAt.isNull()
            }
            .limit(1)
            .singleOrNull()
            ?.toMediaRecord()

    private fun ResultRow.toMediaRecord(): MediaRecord = MediaRecord(
        id = this[UserMediaTable.id].value,
        userId = this[UserMediaTable.userId].value,
        routeId = this[UserMediaTable.routeId]?.value,
        walkId = this[UserMediaTable.walkId]?.value,
        directPeerId = this[UserMediaTable.directPeerId]?.value,
        kind = this[UserMediaTable.kind],
        storagePath = this[UserMediaTable.storagePath],
        mimeType = this[UserMediaTable.mimeType],
        sizeBytes = this[UserMediaTable.sizeBytes],
        latitude = this[UserMediaTable.latitude],
        longitude = this[UserMediaTable.longitude],
        createdAt = this[UserMediaTable.createdAt],
    )
}
