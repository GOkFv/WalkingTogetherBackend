package com.walkingtogether.features.routes

import com.walkingtogether.core.http.ForbiddenException
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.core.http.receiveJson
import com.walkingtogether.core.http.requirePathId
import com.walkingtogether.core.http.requireUserId
import com.walkingtogether.features.profile.ExposedProfileRepository
import com.walkingtogether.features.profile.ProfileRepository
import com.walkingtogether.features.walks.WalkRepository
import com.walkingtogether.features.walks.ExposedWalkRepository
import com.walkingtogether.features.walks.table.WalksTable
import com.walkingtogether.features.social.UserFollowsTable
import com.walkingtogether.features.routes.models.RouteSummaryDto
import com.walkingtogether.features.routes.table.RoutePointsTable
import com.walkingtogether.features.routes.table.RoutesTable
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.isNotNull
import org.jetbrains.exposed.sql.SqlExpressionBuilder.isNull
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.select
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.math.ceil

@Serializable
data class PublishWalkRequest(
    val title: String? = null,
    val description: String? = null,
    val visibility: String = "PUBLIC",
)

@Serializable
data class PublishWalkResponse(
    val routeId: Long,
    val title: String,
    val visibility: String,
    val created: Boolean,
)

@Serializable
data class CommunityRoutesResponse(
    val items: List<RouteSummaryDto> = emptyList(),
    val total: Int = items.size,
)

private data class RouteGeometry(
    val distanceKm: Double?,
    val firstPoint: Pair<Double, Double>?,
)

internal data class CatalogEntry(
    val summary: RouteSummaryDto,
    val createdAt: OffsetDateTime,
    val nearDistanceKm: Double?,
)

/** One canonical route per walk; republishing the same walk edits/reuses it instead of copying. */
class CommunityRouteService(
    private val routeRepository: RouteRepository = ExposedRouteRepository(),
    private val walkRepository: WalkRepository = ExposedWalkRepository(),
    private val profileRepository: ProfileRepository = ExposedProfileRepository(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun publish(userId: Long, walkId: Long, request: PublishWalkRequest): PublishWalkResponse =
        withContext(ioDispatcher) {
            val walk = walkRepository.findActiveById(walkId) ?: throw NotFoundException("Прогулка не найдена")
            if (walk.userId != userId) throw ForbiddenException("Опубликовать можно только свою прогулку")
            if (walk.status != "FINISHED") throw ValidationException("Сначала завершите прогулку")
            val visibility = RouteValidation.normalizeVisibility(request.visibility)
            val requestedTitle = request.title?.trim()?.takeIf { it.isNotEmpty() }
            val requestedDescription = request.description?.trim()?.takeIf { it.isNotEmpty() }
            val existingRoute = walk.routeId?.let { routeRepository.findActiveById(it) }
            if (existingRoute != null) {
                if (existingRoute.creatorId != userId) throw ForbiddenException("Это чужой маршрут")
                val updated = routeRepository.update(
                    existingRoute.copy(
                        title = requestedTitle ?: existingRoute.title,
                        description = requestedDescription ?: existingRoute.description,
                        visibility = visibility,
                        version = existingRoute.version + 1,
                        updatedAt = OffsetDateTime.now(ZoneOffset.UTC),
                    )
                ) ?: throw NotFoundException("Маршрут не найден")
                return@withContext PublishWalkResponse(updated.id, updated.title, updated.visibility, created = false)
            }
            val points = walkRepository.listTrackPoints(walkId)
            if (points.size < 2) throw ValidationException("В прогулке слишком мало точек для маршрута")
            val stride = ceil(points.size / 500.0).toInt().coerceAtLeast(1)
            val sampled = points.filterIndexed { index, _ -> index % stride == 0 || index == points.lastIndex }
            val newRoutePoints = sampled.mapIndexed { index, point ->
                NewRoutePoint(
                    seq = index,
                    latitude = point.latitude,
                    longitude = point.longitude,
                    kind = when {
                        sampled.size == 1 -> "start"
                        index == 0 -> "start"
                        index == sampled.lastIndex -> "finish"
                        else -> "mid"
                    },
                )
            }
            val title = (requestedTitle ?: walk.title ?: "Маршрут из прогулки").take(120)
            val created = routeRepository.create(
                userId,
                NewRoute(
                    clientId = UUID.randomUUID(),
                    title = title,
                    description = requestedDescription,
                    city = null,
                    type = if (walk.mode.equals("BIKE", ignoreCase = true)) "bike" else "walking",
                    difficulty = "easy",
                    startsAt = walk.startedAt,
                    maxParticipants = 1,
                    interests = null,
                    visibility = visibility,
                    points = newRoutePoints,
                    regionId = profileRepository.getProfile(userId)?.regionId,
                )
            )
            transaction {
                WalksTable.update({ WalksTable.id eq EntityID(walkId, WalksTable) }) {
                    it[routeId] = EntityID(created.id, com.walkingtogether.features.routes.table.RoutesTable)
                }
            }
            PublishWalkResponse(created.id, created.title, created.visibility, created = true)
        }

    suspend fun catalog(
        viewerId: Long,
        regionId: String?,
        limit: Int,
        feed: String? = null,
        sort: String? = null,
        difficulty: String? = null,
        type: String? = null,
        minKm: Double? = null,
        maxKm: Double? = null,
        tag: String? = null,
        nearLat: Double? = null,
        nearLng: Double? = null,
    ): CommunityRoutesResponse =
        withContext(ioDispatcher) {
            val safeLimit = limit.coerceIn(1, 100)
            val normalizedType = type?.trim()?.takeIf { it.isNotEmpty() }?.let(RouteValidation::normalizeType)
            val normalizedDifficulty = difficulty?.trim()?.takeIf { it.isNotEmpty() }
                ?.let(RouteValidation::normalizeDifficulty)
            val normalizedTag = tag?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            if ((nearLat == null) != (nearLng == null)) {
                throw ValidationException("nearLat and nearLng must be provided together")
            }
            if (nearLat != null && (!nearLat.isFinite() || nearLat !in -90.0..90.0)) {
                throw ValidationException("nearLat must be between -90 and 90")
            }
            if (nearLng != null && (!nearLng.isFinite() || nearLng !in -180.0..180.0)) {
                throw ValidationException("nearLng must be between -180 and 180")
            }
            if (minKm != null && (!minKm.isFinite() || minKm < 0.0)) {
                throw ValidationException("minKm must be greater than or equal to 0")
            }
            if (maxKm != null && (!maxKm.isFinite() || maxKm < 0.0)) {
                throw ValidationException("maxKm must be greater than or equal to 0")
            }
            if (minKm != null && maxKm != null && minKm > maxKm) {
                throw ValidationException("minKm must not be greater than maxKm")
            }
            val sortMode = sort?.trim()?.lowercase()
            if (sortMode == "distance" && (nearLat == null || nearLng == null)) {
                throw ValidationException("nearLat and nearLng are required for sort=distance")
            }
            val routeIds = transaction {
                WalksTable.select(WalksTable.routeId)
                    .where { WalksTable.routeId.isNotNull() and (WalksTable.status eq "FINISHED") }
                    .mapNotNull { it[WalksTable.routeId]?.value }
                    .toSet()
            }
            val followedIds = if (feed.equals("subscriptions", ignoreCase = true)) {
                transaction {
                    UserFollowsTable.select(UserFollowsTable.followeeId)
                        .where { UserFollowsTable.followerId eq viewerId }
                        .map { it[UserFollowsTable.followeeId] }
                        .toSet()
                }
            } else null
            // The repository applies pagination before the community-specific
            // filters. Page through its full visible set so a rare community
            // route is not lost just because dozens of editorial routes precede it.
            val allRoutes = buildList {
                var offset = 0
                while (true) {
                    val page = routeRepository.list(
                        RouteFilter(limit = 100, offset = offset, viewerId = viewerId)
                    )
                    addAll(page)
                    if (page.size < 100) break
                    offset += page.size
                }
            }
            val routes = allRoutes.filter {
                it.id in routeIds &&
                    matchesCommunityRegion(it.regionId, regionId) &&
                    (followedIds == null || it.creatorId in followedIds) &&
                    (normalizedType == null || it.type.equals(normalizedType, ignoreCase = true)) &&
                    (normalizedDifficulty == null || it.difficulty.equals(normalizedDifficulty, ignoreCase = true)) &&
                    (normalizedTag == null || routeHasTag(it.interests, normalizedTag))
            }
            val withGeometry = routes.map { route -> route to routeGeometry(route.id) }
                .filter { (_, geometry) ->
                    val distance = geometry.distanceKm
                    (minKm == null || (distance != null && distance >= minKm)) &&
                        (maxKm == null || (distance != null && distance <= maxKm))
                }
            val enriched = withGeometry.map { (route, geometry) ->
                val likes = transaction {
                    RouteLikesTable.selectAll().where { RouteLikesTable.routeId eq route.id }.count().toInt()
                }
                val comments = transaction {
                    RouteCommentsTable.selectAll().where {
                        (RouteCommentsTable.routeId eq route.id) and RouteCommentsTable.deletedAt.isNull()
                    }.count().toInt()
                }
                val completions = transaction {
                    RouteCompletionsTable.selectAll().where { RouteCompletionsTable.routeId eq route.id }.count().toInt()
                }
                val nearDistance = if (nearLat != null && nearLng != null && geometry.firstPoint != null) {
                    haversineKm(nearLat, nearLng, geometry.firstPoint.first, geometry.firstPoint.second)
                } else null
                CatalogEntry(
                    summary = route.toSummaryDto().copy(
                        likeCount = likes,
                        commentCount = comments,
                        completionCount = completions,
                        distanceKm = geometry.distanceKm,
                    ),
                    createdAt = route.createdAt,
                    nearDistanceKm = nearDistance,
                )
            }
            val sorted = enriched.sortedWith(communityCatalogComparator(sortMode))
            CommunityRoutesResponse(
                items = sorted.map { it.summary }.take(safeLimit),
                total = sorted.size,
            )
    }
}

private const val LEGACY_COMMUNITY_REGION_ID = "SPB_LO"

/**
 * Ordering for the community catalog (the "Маршруты"/"Обзор" tab).
 *
 * Default (sort missing, blank or unknown) and `new` are identical: newest first
 * by creation date/time, with `routeId DESC` as a deterministic tie-break for
 * routes created in the same instant. `popular` and `distance` keep the same
 * deterministic fallback chain after their primary key.
 */
internal fun communityCatalogComparator(sortMode: String?): Comparator<CatalogEntry> {
    val newestFirst = compareByDescending<CatalogEntry> { it.createdAt }
        .thenByDescending { it.summary.id }
    return when (sortMode?.trim()?.lowercase()) {
        "popular" -> compareByDescending<CatalogEntry> {
            it.summary.likeCount * 3 + it.summary.completionCount * 2 + it.summary.commentCount
        }.thenByDescending { it.createdAt }.thenByDescending { it.summary.id }

        "distance" -> compareBy<CatalogEntry> { it.nearDistanceKm ?: Double.MAX_VALUE }
            .thenByDescending { it.createdAt }
            .thenByDescending { it.summary.id }

        // "new", missing and unknown values all mean "newest first".
        else -> newestFirst
    }
}

/**
 * Community routes published before the profile region was synced have no
 * `regionId`. For the main SPB agglomeration keep them in the regional catalog
 * (same legacy fallback as "Find companions"); otherwise a user's published
 * route is visible only in "My routes" and never in the community catalog.
 */
internal fun matchesCommunityRegion(routeRegionId: String?, requestedRegionId: String?): Boolean {
    if (requestedRegionId.isNullOrBlank()) return true
    if (routeRegionId == requestedRegionId) return true
    return routeRegionId == null &&
        requestedRegionId.equals(LEGACY_COMMUNITY_REGION_ID, ignoreCase = true)
}

fun Route.communityRouteRoutes(service: CommunityRouteService = CommunityRouteService()) {
    post("/walks/{id}/publish") {
        val request = call.receiveJson<PublishWalkRequest>()
        call.respond(HttpStatusCode.Created, service.publish(call.requireUserId(), call.requirePathId(), request))
    }
    get("/community/routes") {
        val region = call.request.queryParameters["region"]
        val feed = call.request.queryParameters["feed"]
        val sort = call.request.queryParameters["sort"]
        val difficulty = call.request.queryParameters["difficulty"]
        val type = call.request.queryParameters["type"]
        val minKm = call.request.queryParameters["minKm"].doubleParam("minKm")
        val maxKm = call.request.queryParameters["maxKm"].doubleParam("maxKm")
        val tag = call.request.queryParameters["tag"]
        val nearLat = call.request.queryParameters["nearLat"].doubleParam("nearLat")
        val nearLng = call.request.queryParameters["nearLng"].doubleParam("nearLng")
        val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 50
        call.respond(
            service.catalog(
                viewerId = call.requireUserId(),
                regionId = region,
                limit = limit,
                feed = feed,
                sort = sort,
                difficulty = difficulty,
                type = type,
                minKm = minKm,
                maxKm = maxKm,
                tag = tag,
                nearLat = nearLat,
                nearLng = nearLng,
            )
        )
    }
}

private fun String?.doubleParam(name: String): Double? {
    if (this.isNullOrBlank()) return null
    return toDoubleOrNull() ?: throw ValidationException("$name must be a number")
}

private fun routeHasTag(interests: String?, tag: String): Boolean =
    interests?.split('|', ',', ';')?.any { it.trim().equals(tag, ignoreCase = true) } == true

private fun routeGeometry(routeId: Long): RouteGeometry {
    val points = transaction {
        RoutePointsTable.select(RoutePointsTable.latitude, RoutePointsTable.longitude)
            .where { RoutePointsTable.routeId eq EntityID(routeId, RoutesTable) }
            .orderBy(RoutePointsTable.seq to SortOrder.ASC)
            .map { it[RoutePointsTable.latitude] to it[RoutePointsTable.longitude] }
    }
    val distance = when {
        points.isEmpty() -> null
        points.size == 1 -> 0.0
        else -> points.zipWithNext().sumOf { (from, to) ->
            haversineKm(from.first, from.second, to.first, to.second)
        }
    }
    return RouteGeometry(distanceKm = distance, firstPoint = points.firstOrNull())
}

private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val radius = 6371.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
        Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
        Math.sin(dLon / 2) * Math.sin(dLon / 2)
    return radius * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
}
