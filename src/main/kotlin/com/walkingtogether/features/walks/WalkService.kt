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
import com.walkingtogether.features.walks.models.MatchedTrackPointDto
import com.walkingtogether.features.walks.models.MatchedTrackResponse
import com.walkingtogether.features.walks.models.MatchedTrackRunDto
import com.walkingtogether.features.walks.models.WalkQualityDto
import com.walkingtogether.features.walks.models.WalkTrackPointDto
import com.walkingtogether.features.walks.models.WalkTrackPointsResponse
import com.walkingtogether.core.http.ApiException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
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
    private val mapMatcher: WalkMapMatcher? = null,
) {
    private val matchedTrackCache = MatchedTrackCache()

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

    /**
     * Best-effort snap-to-roads for a stored track (`GET /walks/{id}/matched-track`).
     * Owner only. The original points are never modified; the response is a
     * derived polyline with timestamps interpolated from the input samples.
     * If OSRM is disabled/unavailable → 503, the client keeps its smoothed track.
     */
    suspend fun matchedTrack(userId: Long, id: Long): MatchedTrackResponse =
        withContext(ioDispatcher) {
            val current = repository.findActiveById(id) ?: throw notFound()
            requireOwner(current, userId)
            val points = repository.listTrackPoints(id)
            if (points.size < 2) {
                return@withContext MatchedTrackResponse(id, emptyList(), points.size)
            }
            val matcher = mapMatcher ?: throw ApiException(
                HttpStatusCode.ServiceUnavailable,
                "map_matching_unavailable",
                "Map matching is temporarily unavailable",
            )
            val cacheKey = points.joinToString("|") {
                "${it.seq}:${it.latitude}:${it.longitude}:${it.recordedAt.toInstant().toEpochMilli()}:${it.accuracy}:${it.startsNewSegment}"
            }
            matchedTrackCache.get(id, cacheKey)?.let { return@withContext it }
            val runs = ArrayList<MapMatchRun>()
            for (planned in WalkMapMatchingPlanner.plan(points)) {
                val input = planned.map { point ->
                    MapMatchInputPoint(
                        latitude = point.latitude,
                        longitude = point.longitude,
                        timeMillis = point.recordedAt.toInstant().toEpochMilli(),
                        accuracyMeters = point.accuracy,
                    )
                }
                try {
                    runs += matcher.match(input)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: MapMatchingException) {
                    logger.warn("Map matching failed for walk {}: {}", id, e.message)
                    throw ApiException(
                        HttpStatusCode.ServiceUnavailable,
                        "map_matching_unavailable",
                        "Map matching is temporarily unavailable",
                    )
                } catch (e: Exception) {
                    logger.warn(
                        "Map matching unexpected failure for walk {}: {}: {}",
                        id,
                        e.javaClass.simpleName,
                        e.message,
                    )
                    throw ApiException(
                        HttpStatusCode.ServiceUnavailable,
                        "map_matching_unavailable",
                        "Map matching is temporarily unavailable",
                    )
                }
            }
            val response = MatchedTrackResponse(
                walkId = id,
                runs = runs.map { run ->
                    MatchedTrackRunDto(
                        samples = run.samples.map { sample ->
                            MatchedTrackPointDto(
                                latitude = sample.latitude,
                                longitude = sample.longitude,
                                timeMillis = sample.timeMillis,
                            )
                        },
                        confidence = run.confidence,
                    )
                },
                sourcePointCount = points.size,
            )
            matchedTrackCache.put(id, cacheKey, response)
            response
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

    private companion object {
        private val logger = LoggerFactory.getLogger(WalkService::class.java)
    }
}

private class MatchedTrackCache(private val maxEntries: Int = 64) {
    private val entries = object : LinkedHashMap<String, MatchedTrackResponse>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MatchedTrackResponse>?): Boolean =
            size > maxEntries
    }

    @Synchronized
    fun get(walkId: Long, fingerprint: String): MatchedTrackResponse? = entries["$walkId:$fingerprint"]

    @Synchronized
    fun put(walkId: Long, fingerprint: String, response: MatchedTrackResponse) {
        entries["$walkId:$fingerprint"] = response
    }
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
    startsNewSegment = startsNewSegment,
)
