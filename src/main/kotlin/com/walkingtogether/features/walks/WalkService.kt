package com.walkingtogether.features.walks

import com.walkingtogether.core.http.ForbiddenException
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.features.walks.models.CreateWalkRequest
import com.walkingtogether.features.walks.models.FinishWalkRequest
import com.walkingtogether.features.walks.models.TrackPointsBatchRequest
import com.walkingtogether.features.walks.models.TrackPointsBatchResponse
import com.walkingtogether.features.walks.models.UpdateWalkRequest
import com.walkingtogether.features.walks.models.WalkDto
import com.walkingtogether.features.walks.models.WalkListResponse
import com.walkingtogether.features.walks.models.WalkQualityDto
import com.walkingtogether.features.walks.models.WalkTrackPointDto
import com.walkingtogether.features.walks.models.WalkTrackPointsResponse
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Walks business logic. Validation is pure; all blocking work (JDBC) runs on an IO
 * dispatcher so Ktor handlers never block an event-loop thread.
 */
class WalkService(
    private val repository: WalkRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> OffsetDateTime = { OffsetDateTime.now(ZoneOffset.UTC) },
) {

    suspend fun create(userId: Long, request: CreateWalkRequest): WalkDto = withContext(ioDispatcher) {
        val now = clock()
        val newWalk = WalkValidation.validateCreate(request, startedAt = now)
        repository.create(userId, newWalk).toDto()
    }

    /**
     * Finishes a walk. Idempotent: finishing an already finished walk returns its
     * current state without overwriting `finishedAt`.
     */
    suspend fun finish(userId: Long, id: Long, request: FinishWalkRequest): WalkDto =
        withContext(ioDispatcher) {
            val current = repository.findActiveById(id) ?: throw notFound()
            requireOwner(current, userId)
            if (current.status == WalkValidation.STATUS_FINISHED) {
                return@withContext current.toDto()
            }

            val finish = WalkValidation.validateFinish(request)
            val now = clock()
            val merged = current.copy(
                status = WalkValidation.STATUS_FINISHED,
                finishedAt = current.finishedAt ?: now,
                distanceKm = finish.distanceKm ?: current.distanceKm,
                avgSpeedKmh = finish.avgSpeedKmh ?: current.avgSpeedKmh,
                version = current.version + 1,
                updatedAt = now,
            )

            repository.update(merged)?.toDto() ?: throw notFound()
        }

    suspend fun addTrackPoints(
        userId: Long,
        id: Long,
        request: TrackPointsBatchRequest,
    ): TrackPointsBatchResponse = withContext(ioDispatcher) {
        val current = repository.findActiveById(id) ?: throw notFound()
        requireOwner(current, userId)

        val points = WalkValidation.validateBatch(request.points, now = clock())
        val inserted = repository.insertTrackPoints(id, points)
        TrackPointsBatchResponse(inserted = inserted, duplicates = points.size - inserted)
    }

    /**
     * Updates the mutable walk title (owner only, soft-deleted walks are 404).
     * Omitted/`null` title is a no-op; a blank string clears it. When the normalized
     * value differs, `version` is bumped and `updatedAt` set; otherwise the current
     * walk is returned unchanged.
     */
    suspend fun updateTitle(userId: Long, id: Long, request: UpdateWalkRequest): WalkDto =
        withContext(ioDispatcher) {
            val current = repository.findActiveById(id) ?: throw notFound()
            requireOwner(current, userId)
            if (request.title == null) return@withContext current.toDto()

            val normalized = WalkValidation.validateUpdate(request)
            if (normalized == current.title) return@withContext current.toDto()

            val merged = current.copy(
                title = normalized,
                version = current.version + 1,
                updatedAt = clock(),
            )
            repository.update(merged)?.toDto() ?: throw notFound()
        }

    /**
     * Soft delete by the owner. Deleting an already deleted or unknown walk is a
     * `404` (the DELETE endpoint is deliberately not idempotent with `204`), and
     * the walk disappears from history and track-point reads.
     */
    suspend fun delete(userId: Long, id: Long) {
        withContext(ioDispatcher) {
            val current = repository.findActiveById(id) ?: throw notFound()
            requireOwner(current, userId)
            if (!repository.softDelete(id, clock())) throw notFound()
        }
    }

    /** Stored GPS track of an active walk; owner only. Ordered by `seq`/time. */
    suspend fun trackPoints(userId: Long, id: Long): WalkTrackPointsResponse =
        withContext(ioDispatcher) {
            val current = repository.findActiveById(id) ?: throw notFound()
            requireOwner(current, userId)
            WalkTrackPointsResponse(items = repository.listTrackPoints(id).map { it.toDto() })
        }

    /**
     * GPS-quality report for one stored track. Owner only; soft-deleted and
     * unknown walks are 404. Read-only: does not change the walk or its points.
     */
    suspend fun quality(userId: Long, id: Long): WalkQualityDto =
        withContext(ioDispatcher) {
            val current = repository.findActiveById(id) ?: throw notFound()
            requireOwner(current, userId)
            TrackQualityCalculator.calculate(id, repository.listTrackPoints(id))
        }

    suspend fun history(userId: Long, limit: Int, offset: Int): WalkListResponse {
        val page = WalkValidation.validatePage(limit, offset)
        val (items, total) = withContext(ioDispatcher) {
            repository.listByUser(userId, page.limit, page.offset) to repository.countByUser(userId)
        }
        return WalkListResponse(
            items = items.map { it.toDto() },
            total = total,
            limit = page.limit,
            offset = page.offset,
        )
    }

    private fun requireOwner(walk: WalkRecord, userId: Long) {
        if (walk.userId != userId) {
            throw ForbiddenException("Only the walk owner can modify this walk")
        }
    }

    private fun notFound() = NotFoundException("Walk not found")
}

// ---------------------------------------------------------------------------
// Domain record -> API DTO mapping
// ---------------------------------------------------------------------------

internal fun WalkRecord.toDto(): WalkDto = WalkDto(
    id = id,
    clientId = clientId?.toString(),
    userId = userId,
    routeId = routeId,
    mode = mode,
    status = status,
    title = title,
    startedAt = startedAt.toString(),
    finishedAt = finishedAt?.toString(),
    distanceKm = distanceKm,
    avgSpeedKmh = avgSpeedKmh,
    createdAt = createdAt.toString(),
    updatedAt = updatedAt.toString(),
    version = version,
)

internal fun WalkTrackPointRecord.toDto(): WalkTrackPointDto = WalkTrackPointDto(
    seq = seq,
    latitude = latitude,
    longitude = longitude,
    recordedAt = recordedAt.toString(),
    accuracy = accuracy,
)
