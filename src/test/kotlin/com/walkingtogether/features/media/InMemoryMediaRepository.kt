package com.walkingtogether.features.media

import java.time.OffsetDateTime
import java.time.ZoneOffset

/** In-memory [MediaRepository] for unit and Ktor tests (no database required). */
class InMemoryMediaRepository : MediaRepository {

    private val records = linkedMapOf<Long, MediaRecord>()
    private val deletedIds = mutableSetOf<Long>()
    private var nextId = 1L

    override suspend fun create(media: NewMedia): MediaRecord {
        val record = MediaRecord(
            id = nextId++,
            userId = media.userId,
            routeId = media.routeId,
            walkId = media.walkId,
            directPeerId = media.directPeerId,
            kind = media.kind,
            storagePath = media.storagePath,
            mimeType = media.mimeType,
            sizeBytes = media.sizeBytes,
            latitude = media.latitude,
            longitude = media.longitude,
            createdAt = OffsetDateTime.now(ZoneOffset.UTC),
        )
        records[record.id] = record
        return record
    }

    override suspend fun findActiveById(id: Long): MediaRecord? =
        if (id in deletedIds) null else records[id]

    override suspend fun listByUser(userId: Long, routeId: Long?, walkId: Long?): List<MediaRecord> =
        records.values
            .filter { it.userId == userId && it.id !in deletedIds }
            // Direct-chat photos stay out of the regular media library.
            .filter { it.directPeerId == null }
            .filter { routeId == null || it.routeId == routeId }
            .filter { walkId == null || it.walkId == walkId }
            .sortedByDescending { it.id }

    override suspend fun softDelete(id: Long, now: OffsetDateTime): Boolean {
        if (id in deletedIds || !records.containsKey(id)) return false
        deletedIds += id
        return true
    }

    fun stored(id: Long): MediaRecord? = records[id]

    fun isDeleted(id: Long): Boolean = id in deletedIds

    fun count(): Int = records.size
}
