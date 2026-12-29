package com.walkingtogether.features.routes

import com.walkingtogether.core.http.Pagination
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.core.validation.InputValidation
import com.walkingtogether.features.routes.models.CreateRouteRequest
import com.walkingtogether.features.routes.models.RoutePointInput
import com.walkingtogether.features.routes.models.UpdateRouteRequest
import java.time.OffsetDateTime
import java.util.UUID

/**
 * `PATCH`-like field holder: distinguishes "not provided" (leave unchanged)
 * from "provided, possibly cleared to null".
 */
data class Patch<T : Any>(val present: Boolean, val value: T?) {

    fun update(existing: T): T = if (present) value ?: existing else existing

    fun updateOrNull(existing: T?): T? = if (present) value else existing

    companion object {
        fun <T : Any> unchanged(): Patch<T> = Patch(present = false, value = null)

        fun <T : Any> set(value: T?): Patch<T> = Patch(present = true, value = value)
    }
}

/** Validated and normalized route creation payload. */
data class NewRoute(
    val clientId: UUID?,
    val title: String,
    val description: String?,
    val city: String?,
    val regionId: String? = null,
    val type: String,
    val difficulty: String,
    val startsAt: OffsetDateTime?,
    val maxParticipants: Int,
    val interests: String?,
    val visibility: String = "PUBLIC",
    val points: List<NewRoutePoint>,
)

/** Validated point with the final `seq` (0..N, re-assigned by the server). */
data class NewRoutePoint(
    val seq: Int,
    val latitude: Double,
    val longitude: Double,
    val kind: String,
)

/** Validated update payload: `Patch.unchanged()` means "keep the stored value". */
data class RouteUpdatePatch(
    val title: Patch<String>,
    val description: Patch<String>,
    val city: Patch<String>,
    val type: Patch<String>,
    val difficulty: Patch<String>,
    val startsAt: Patch<OffsetDateTime>,
    val maxParticipants: Patch<Int>,
    val interests: Patch<String>,
    val status: Patch<String>,
    val visibility: Patch<String>,
)

/** Validated list filters/pagination. */
data class RouteFilter(
    val limit: Int,
    val offset: Int,
    val city: String? = null,
    val type: String? = null,
    val difficulty: String? = null,
    val viewerId: Long? = null,
    val query: String? = null,
    val startsFrom: OffsetDateTime? = null,
    val startsBefore: OffsetDateTime? = null,
    val nearLat: Double? = null,
    val nearLng: Double? = null,
    val radiusKm: Double? = null,
)

/**
 * Server-side validation and normalization for the routes API.
 * All failures are [ValidationException] -> HTTP 400 with a JSON body.
 */
object RouteValidation {

    const val MAX_POINTS = 500
    const val MIN_PARTICIPANTS = 1
    const val MAX_PARTICIPANTS = 10_000
    const val DEFAULT_MAX_PARTICIPANTS = 10_000
    const val DEFAULT_TYPE = "walking"
    const val DEFAULT_DIFFICULTY = "easy"
    const val DEFAULT_KIND = "mid"
    const val DEFAULT_VISIBILITY = "PUBLIC"
    const val MAX_QUERY_LENGTH = 100
    const val DEFAULT_NEAR_RADIUS_KM = 10.0
    private val VISIBILITIES = setOf("PUBLIC", "UNLISTED", "FRIENDS", "FOLLOWERS", "CLOSE", "ONLY_ME")

    private val KINDS = setOf("start", "mid", "finish")

    fun normalizeRegionId(raw: String?): String? {
        val value = raw?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return null
        if (!Regex("^[A-Z0-9_-]{2,24}$").matches(value)) {
            throw ValidationException("regionId contains unsupported characters")
        }
        return value
    }

    fun validateCreate(request: CreateRouteRequest): NewRoute = NewRoute(
        clientId = InputValidation.clientId(request.clientId),
        title = InputValidation.title(request.title),
        description = InputValidation.optionalText(
            request.description,
            "description",
            InputValidation.MAX_DESCRIPTION_LENGTH,
        ),
        city = InputValidation.optionalText(request.city, "city", InputValidation.MAX_CITY_LENGTH),
        regionId = normalizeRegionId(request.regionId),
        type = request.type?.let { normalizeType(it) } ?: DEFAULT_TYPE,
        difficulty = request.difficulty?.let { normalizeDifficulty(it) } ?: DEFAULT_DIFFICULTY,
        startsAt = request.startsAt?.let { InputValidation.dateTime(it, "startsAt") },
        maxParticipants = request.maxParticipants?.let { InputValidation.maxParticipants(it) }
            ?: DEFAULT_MAX_PARTICIPANTS,
        interests = InputValidation.optionalText(
            request.interests,
            "interests",
            InputValidation.MAX_INTERESTS_LENGTH,
        ),
        visibility = request.visibility?.let { normalizeVisibility(it) } ?: DEFAULT_VISIBILITY,
        points = validatePoints(request.points),
    )

    fun validateUpdate(request: UpdateRouteRequest): RouteUpdatePatch = RouteUpdatePatch(
        title = if (request.title == null) {
            Patch.unchanged()
        } else {
            Patch.set(InputValidation.title(request.title))
        },
        description = if (request.description == null) {
            Patch.unchanged()
        } else {
            Patch.set(
                InputValidation.optionalText(
                    request.description,
                    "description",
                    InputValidation.MAX_DESCRIPTION_LENGTH,
                ),
            )
        },
        city = if (request.city == null) {
            Patch.unchanged()
        } else {
            Patch.set(InputValidation.optionalText(request.city, "city", InputValidation.MAX_CITY_LENGTH))
        },
        type = if (request.type == null) Patch.unchanged() else Patch.set(normalizeType(request.type)),
        difficulty = if (request.difficulty == null) {
            Patch.unchanged()
        } else {
            Patch.set(normalizeDifficulty(request.difficulty))
        },
        startsAt = when {
            request.startsAt == null -> Patch.unchanged()
            request.startsAt.isBlank() -> Patch.set(null)
            else -> Patch.set(InputValidation.dateTime(request.startsAt, "startsAt"))
        },
        maxParticipants = if (request.maxParticipants == null) {
            Patch.unchanged()
        } else {
            Patch.set(InputValidation.maxParticipants(request.maxParticipants))
        },
        interests = if (request.interests == null) {
            Patch.unchanged()
        } else {
            Patch.set(
                InputValidation.optionalText(
                    request.interests,
                    "interests",
                    InputValidation.MAX_INTERESTS_LENGTH,
                ),
            )
        },
        status = if (request.status == null) {
            Patch.unchanged()
        } else {
            Patch.set(normalizeStatus(request.status))
        },
        visibility = if (request.visibility == null) {
            Patch.unchanged()
        } else {
            Patch.set(normalizeVisibility(request.visibility))
        },
    )

    /**
     * Validates points and re-assigns `seq` to `0..N-1` in the order of the submitted
     * `seq` values (points without `seq` keep their position in the list).
     */
    fun validatePoints(points: List<RoutePointInput>): List<NewRoutePoint> {
        if (points.size > MAX_POINTS) {
            throw ValidationException("points must contain at most $MAX_POINTS items")
        }
        val ordered = points
            .mapIndexed { index, point ->
                InputValidation.seq(point.seq ?: index)
                Triple(point.seq ?: index, index, point)
            }
            .sortedWith(compareBy({ it.first }, { it.second }))

        return ordered.mapIndexed { position, (_, _, point) ->
            NewRoutePoint(
                seq = position,
                latitude = InputValidation.latitude(point.latitude),
                longitude = InputValidation.longitude(point.longitude),
                kind = normalizeKind(point.kind),
            )
        }
    }

    fun validateFilter(filter: RouteFilter): RouteFilter {
        if (filter.limit !in 1..Pagination.MAX_LIMIT) {
            throw ValidationException("limit must be between 1 and ${Pagination.MAX_LIMIT}")
        }
        if (filter.offset < 0) throw ValidationException("offset must be greater than or equal to 0")

        val query = filter.query?.trim()?.takeIf { it.isNotEmpty() }
        if (query != null && query.length > MAX_QUERY_LENGTH) {
            throw ValidationException("q must be at most $MAX_QUERY_LENGTH characters")
        }
        if ((filter.nearLat == null) != (filter.nearLng == null)) {
            throw ValidationException("nearLat and nearLng must be provided together")
        }
        val hasNear = filter.nearLat != null && filter.nearLng != null
        val nearLat = filter.nearLat?.let { InputValidation.latitude(it) }
        val nearLng = filter.nearLng?.let { InputValidation.longitude(it) }
        val radius = when {
            filter.radiusKm != null -> {
                if (!hasNear) throw ValidationException("nearLat and nearLng are required for radiusKm")
                if (!filter.radiusKm.isFinite() || filter.radiusKm !in 0.1..100.0) {
                    throw ValidationException("radiusKm must be between 0.1 and 100")
                }
                filter.radiusKm
            }
            hasNear -> DEFAULT_NEAR_RADIUS_KM
            else -> null
        }
        if (filter.startsFrom != null && filter.startsBefore != null &&
            filter.startsFrom.isAfter(filter.startsBefore)
        ) {
            throw ValidationException("from must not be after to")
        }
        return filter.copy(
            city = InputValidation.optionalText(filter.city, "city", InputValidation.MAX_CITY_LENGTH),
            type = filter.type?.takeIf { it.isNotBlank() }?.let { normalizeType(it) },
            difficulty = filter.difficulty?.takeIf { it.isNotBlank() }?.let { normalizeDifficulty(it) },
            query = query,
            nearLat = nearLat,
            nearLng = nearLng,
            radiusKm = radius,
        )
    }

    fun normalizeKind(raw: String?): String {
        val value = raw?.trim()?.lowercase() ?: return DEFAULT_KIND
        if (value.isEmpty()) return DEFAULT_KIND
        if (value !in KINDS) {
            throw ValidationException("kind must be one of ${KINDS.joinToString(", ")}")
        }
        return value
    }

    fun normalizeType(raw: String): String =
        InputValidation.lowerToken(raw, "type", InputValidation.MAX_TYPE_LENGTH)

    fun normalizeDifficulty(raw: String): String =
        InputValidation.lowerToken(raw, "difficulty", InputValidation.MAX_DIFFICULTY_LENGTH)

    fun normalizeStatus(raw: String): String =
        InputValidation.upperToken(raw, "status", InputValidation.MAX_STATUS_LENGTH)

    fun normalizeVisibility(raw: String): String {
        val value = raw.trim().uppercase()
        if (value !in VISIBILITIES) {
            throw ValidationException("visibility must be one of ${VISIBILITIES.joinToString(", ")}")
        }
        return value
    }
}
