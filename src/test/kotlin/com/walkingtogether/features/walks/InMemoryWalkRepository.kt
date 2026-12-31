package com.walkingtogether.features.walks

import com.walkingtogether.core.http.ConflictException
import java.time.OffsetDateTime

/** In-memory [WalkRepository] for unit and Ktor tests (no database required). */
class InMemoryWalkRepository : WalkRepository {

    private val walks = linkedMapOf<Long, WalkRecord>()
    private val deletedIds = mutableSetOf<Long>()
    private val trackPoints = mutableMapOf<Long, MutableList<NewTrackPoint>>()
    private var nextId = 1L

    override suspend fun create(userId: Long, walk: NewWalk): WalkRecord {
        if (walk.clientId != null && walks.values.any { it.clientId == walk.clientId }) {
            throw ConflictException("Walk with this clientId already exists", "client_id_conflict")
        }
        return WalkRecord(
            id = nextId++,
            clientId = walk.clientId,
            userId = userId,
            routeId = walk.routeId,
            mode = walk.mode,
            status = WalkValidation.STATUS_IN_PROGRESS,
            title = walk.title,
            startedAt = walk.startedAt,
            finishedAt = null,
            distanceKm = 0.0,
            avgSpeedKmh = null,
            createdAt = walk.startedAt,
            updatedAt = walk.startedAt,
            version = 1,
        ).also { record ->
            walks[record.id] = record
            trackPoints[record.id] = mutableListOf()
        }
    }

    override suspend fun findActiveById(id: Long): WalkRecord? =
        if (id in deletedIds) null else walks[id]

    override suspend fun update(walk: WalkRecord): WalkRecord? {
        if (walk.id in deletedIds || !walks.containsKey(walk.id)) return null
        walks[walk.id] = walk
        return walk
    }

    override suspend fun insertTrackPoints(walkId: Long, points: List<NewTrackPoint>): Int {
        val stored = trackPoints.getOrPut(walkId) { mutableListOf() }
        val sequences = stored.map { it.seq }.toMutableSet()
        var inserted = 0
        points.forEach { point ->
            if (sequences.add(point.seq)) {
                stored += point
                inserted++
            }
        }
        return inserted
    }

    override suspend fun listByUser(userId: Long, limit: Int, offset: Int): List<WalkRecord> =
        walks.values
            .filter { it.userId == userId && it.id !in deletedIds }
            .sortedWith(compareByDescending<WalkRecord> { it.startedAt }.thenByDescending { it.id })
            .drop(offset)
            .take(limit)

    override suspend fun countByUser(userId: Long): Long =
        walks.values.count { it.userId == userId && it.id !in deletedIds }.toLong()

    override suspend fun softDelete(id: Long, now: OffsetDateTime): Boolean {
        if (id in deletedIds || !walks.containsKey(id)) return false
        deletedIds += id
        walks[id] = walks.getValue(id).copy(version = walks.getValue(id).version + 1, updatedAt = now)
        return true
    }

    override suspend fun listTrackPoints(walkId: Long): List<WalkTrackPointRecord> =
        trackPoints[walkId].orEmpty()
            .sortedWith(compareBy<NewTrackPoint>({ it.seq }, { it.recordedAt }))
            .map {
                WalkTrackPointRecord(
                    seq = it.seq,
                    latitude = it.latitude,
                    longitude = it.longitude,
                    recordedAt = it.recordedAt,
                    accuracy = it.accuracy,
                    startsNewSegment = it.startsNewSegment,
                )
            }

    fun trackPointCount(walkId: Long): Int = trackPoints[walkId]?.size ?: 0

    fun storedWalk(id: Long): WalkRecord? = walks[id]

    fun updatedAtOf(id: Long): OffsetDateTime? = walks[id]?.updatedAt

    fun isDeleted(id: Long): Boolean = id in deletedIds
}
