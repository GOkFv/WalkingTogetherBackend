package com.walkingtogether.features.walks

import com.walkingtogether.core.http.Pagination
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.core.validation.InputValidation
import com.walkingtogether.features.walks.models.CreateWalkRequest
import com.walkingtogether.features.walks.models.FinishWalkRequest
import com.walkingtogether.features.walks.models.TrackPointInput
import com.walkingtogether.features.walks.models.UpdateWalkRequest
import java.time.OffsetDateTime
import java.util.UUID

/** Validated walk creation payload. `startedAt` is always server-side "now". */
data class NewWalk(
    val clientId: UUID?,
    val routeId: Long?,
    val mode: String,
    val title: String?,
    val startedAt: OffsetDateTime,
)

/** Validated finish payload: `null` means "keep the stored value". */
data class NewWalkFinish(
    val distanceKm: Double?,
    val avgSpeedKmh: Double?,
)

/** Validated track point with a resolved `recordedAt` (defaults to server "now"). */
data class NewTrackPoint(
    val seq: Int,
    val latitude: Double,
    val longitude: Double,
    val recordedAt: OffsetDateTime,
    val accuracy: Double?,
    /** Explicit segment boundary; `false` for legacy points/clients. */
    val startsNewSegment: Boolean = false,
)

/** Validated pagination for walk history. */
data class WalkPage(val limit: Int, val offset: Int)

/**
 * Server-side validation and normalization for the walks API.
 * All failures are [ValidationException] -> HTTP 400 with a JSON body.
 */
object WalkValidation {

    const val MAX_BATCH = 500
    const val DEFAULT_MODE = "WALK"
    const val STATUS_IN_PROGRESS = "IN_PROGRESS"
    const val STATUS_FINISHED = "FINISHED"

    fun validateCreate(request: CreateWalkRequest, startedAt: OffsetDateTime): NewWalk {
        val routeId = request.routeId?.also {
            if (it <= 0) throw ValidationException("routeId must be a positive integer")
        }
        return NewWalk(
            clientId = InputValidation.clientId(request.clientId),
            routeId = routeId,
            mode = request.mode?.let { normalizeMode(it) } ?: DEFAULT_MODE,
            title = InputValidation.optionalTitle(request.title),
            startedAt = startedAt,
        )
    }

    fun validateFinish(request: FinishWalkRequest): NewWalkFinish = NewWalkFinish(
        distanceKm = request.distanceKm?.let { InputValidation.nonNegative(it, "distanceKm") },
        avgSpeedKmh = request.avgSpeedKmh?.let { InputValidation.nonNegative(it, "avgSpeedKmh") },
    )

    /**
     * `null`/omitted `title` means "leave unchanged" and returns `null` here as well.
     * A blank string clears the title (normalized to `null`); a non-blank value is
     * trimmed and must be at most 120 characters.
     */
    fun validateUpdate(request: UpdateWalkRequest): String? =
        request.title?.let { InputValidation.optionalTitle(it) }

    fun validateBatch(points: List<TrackPointInput>, now: OffsetDateTime): List<NewTrackPoint> {
        if (points.size > MAX_BATCH) {
            throw ValidationException("points must contain at most $MAX_BATCH items per batch")
        }
        return points.map { point ->
            NewTrackPoint(
                seq = InputValidation.seq(point.seq),
                latitude = InputValidation.latitude(point.latitude),
                longitude = InputValidation.longitude(point.longitude),
                recordedAt = point.recordedAt?.let { InputValidation.dateTime(it, "recordedAt") } ?: now,
                accuracy = InputValidation.accuracy(point.accuracy),
                startsNewSegment = point.startsNewSegment ?: false,
            )
        }
    }

    fun validatePage(limit: Int, offset: Int): WalkPage {
        if (limit !in 1..Pagination.MAX_LIMIT) {
            throw ValidationException("limit must be between 1 and ${Pagination.MAX_LIMIT}")
        }
        if (offset < 0) throw ValidationException("offset must be greater than or equal to 0")
        return WalkPage(limit = limit, offset = offset)
    }

    fun normalizeMode(raw: String): String =
        InputValidation.upperToken(raw, "mode", InputValidation.MAX_MODE_LENGTH)
}
