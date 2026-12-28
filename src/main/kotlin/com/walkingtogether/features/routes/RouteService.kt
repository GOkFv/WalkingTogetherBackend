package com.walkingtogether.features.routes

import com.walkingtogether.core.http.ForbiddenException
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.features.routes.models.CreateRouteRequest
import com.walkingtogether.features.routes.models.ReplaceRoutePointsRequest
import com.walkingtogether.features.routes.models.RouteDto
import com.walkingtogether.features.routes.models.RouteListResponse
import com.walkingtogether.features.routes.models.RoutePointDto
import com.walkingtogether.features.routes.models.RouteSummaryDto
import com.walkingtogether.features.routes.models.UpdateRouteRequest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Routes business logic. Validation is pure; all blocking work (JDBC) runs on an IO
 * dispatcher so Ktor handlers never block an event-loop thread.
 */
class RouteService(
    private val repository: RouteRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> OffsetDateTime = { OffsetDateTime.now(ZoneOffset.UTC) },
    private val homeZoneProvider: suspend (Long) -> com.walkingtogether.features.social.HomeZone? = { null },
) {

    suspend fun create(userId: Long, request: CreateRouteRequest): RouteDto = withContext(ioDispatcher) {
        val newRoute = RouteValidation.validateCreate(request)
        repository.create(userId, newRoute).toDto()
    }

    suspend fun list(filter: RouteFilter, viewerId: Long? = null): RouteListResponse {
        val validated = RouteValidation.validateFilter(filter).copy(viewerId = viewerId)
        val (items, total) = withContext(ioDispatcher) {
            repository.list(validated) to repository.count(validated)
        }
        return RouteListResponse(
            items = items.map { it.toSummaryDto() },
            total = total,
            limit = validated.limit,
            offset = validated.offset,
        )
    }

    suspend fun get(id: Long, viewerId: Long? = null): RouteDto = withContext(ioDispatcher) {
        val route = if (viewerId == null) repository.findActiveById(id) else repository.findVisibleById(id, viewerId)
        val record = route ?: throw notFound()
        val dto = record.toDto()
        if (viewerId != null && viewerId != record.creatorId) {
            val zone = homeZoneProvider(record.creatorId)
            if (zone != null) {
                return@withContext dto.copy(
                    points = dto.points.filterNot { distanceMeters(it.latitude, it.longitude, zone.latitude, zone.longitude) <= zone.radiusMeters }
                )
            }
        }
        dto
    }

    suspend fun update(userId: Long, id: Long, request: UpdateRouteRequest): RouteDto =
        withContext(ioDispatcher) {
            val current = repository.findActiveById(id) ?: throw notFound()
            requireOwner(current, userId)
            val patch = RouteValidation.validateUpdate(request)

            val merged = current.copy(
                title = patch.title.update(current.title),
                description = patch.description.updateOrNull(current.description),
                city = patch.city.updateOrNull(current.city),
                type = patch.type.update(current.type),
                difficulty = patch.difficulty.update(current.difficulty),
                startsAt = patch.startsAt.updateOrNull(current.startsAt),
                maxParticipants = patch.maxParticipants.update(current.maxParticipants),
                interests = patch.interests.updateOrNull(current.interests),
                status = patch.status.update(current.status),
                visibility = patch.visibility.update(current.visibility),
                version = current.version + 1,
                updatedAt = clock(),
            )

            repository.update(merged)?.toDto() ?: throw notFound()
        }

    suspend fun replacePoints(userId: Long, id: Long, request: ReplaceRoutePointsRequest): RouteDto =
        withContext(ioDispatcher) {
            val current = repository.findActiveById(id) ?: throw notFound()
            requireOwner(current, userId)
            val points = RouteValidation.validatePoints(request.points)
            repository.replacePoints(id, points)?.toDto() ?: throw notFound()
        }

    suspend fun delete(userId: Long, id: Long) {
        withContext(ioDispatcher) {
            val current = repository.findActiveById(id) ?: throw notFound()
            requireOwner(current, userId)
            if (!repository.softDelete(id)) throw notFound()
        }
    }

    /** Owner finished walking the route: keep it for history but hide it from active lists. */
    suspend fun finish(userId: Long, id: Long): RouteDto = withContext(ioDispatcher) {
        val current = repository.findActiveById(id) ?: throw notFound()
        requireOwner(current, userId)
        if (current.status == "FINISHED") return@withContext current.toDto()
        repository.update(
            current.copy(
                status = "FINISHED",
                version = current.version + 1,
                updatedAt = clock(),
            )
        )?.toDto() ?: throw notFound()
    }

    private fun requireOwner(route: RouteRecord, userId: Long) {
        if (route.creatorId != userId) {
            throw ForbiddenException("Only the route creator can modify this route")
        }
    }

    private fun notFound() = NotFoundException("Route not found")
}

private fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6_371_000.0
    val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
    val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
    val a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2)
    return r * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
}

// ---------------------------------------------------------------------------
// Domain record -> API DTO mapping
// ---------------------------------------------------------------------------

internal fun RouteRecord.toDto(): RouteDto = RouteDto(
    id = id,
    clientId = clientId?.toString(),
    creatorId = creatorId,
    creatorName = creatorName,
    title = title,
    description = description,
    city = city,
    regionId = regionId,
    type = type,
    difficulty = difficulty,
    startsAt = startsAt?.toIso(),
    maxParticipants = maxParticipants,
    currentParticipants = currentParticipants,
    status = status,
    interests = interests,
    visibility = visibility,
    createdAt = createdAt.toIso(),
    updatedAt = updatedAt.toIso(),
    version = version,
    distanceKm = routeDistanceKm(points),
    points = points.map { it.toDto() },
)

internal fun RouteRecord.toSummaryDto(): RouteSummaryDto = RouteSummaryDto(
    id = id,
    clientId = clientId?.toString(),
    creatorId = creatorId,
    creatorName = creatorName,
    title = title,
    description = description,
    city = city,
    regionId = regionId,
    type = type,
    difficulty = difficulty,
    startsAt = startsAt?.toIso(),
    maxParticipants = maxParticipants,
    currentParticipants = currentParticipants,
    status = status,
    interests = interests,
    visibility = visibility,
    createdAt = createdAt.toIso(),
    updatedAt = updatedAt.toIso(),
    version = version,
)

internal fun RoutePointRecord.toDto(): RoutePointDto = RoutePointDto(
    id = id,
    seq = seq,
    latitude = latitude,
    longitude = longitude,
    kind = kind,
)

private fun OffsetDateTime.toIso(): String = toString()

/** Full route length from stored points; callers may later hide a privacy zone from the geometry. */
private fun routeDistanceKm(points: List<RoutePointRecord>): Double? = when {
    points.isEmpty() -> null
    points.size == 1 -> 0.0
    else -> points.zipWithNext().sumOf { (from, to) ->
        distanceMeters(from.latitude, from.longitude, to.latitude, to.longitude) / 1000.0
    }
}
