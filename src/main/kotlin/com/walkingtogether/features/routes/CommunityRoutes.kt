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
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.isNotNull
import org.jetbrains.exposed.sql.SqlExpressionBuilder.isNull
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
    ): CommunityRoutesResponse =
        withContext(ioDispatcher) {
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
            val routes = routeRepository.list(
                RouteFilter(limit = limit.coerceIn(1, 100), offset = 0, viewerId = viewerId)
            ).filter {
                it.id in routeIds &&
                    (regionId.isNullOrBlank() || it.regionId == regionId) &&
                    (followedIds == null || it.creatorId in followedIds)
            }
            val enriched = routes.map { route ->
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
                route.toSummaryDto().copy(
                    likeCount = likes,
                    commentCount = comments,
                    completionCount = completions,
                ) to route.createdAt
            }
            val sorted = when (sort?.lowercase()) {
                "new" -> enriched.sortedByDescending { it.second }
                "popular" -> enriched.sortedByDescending { it.first.likeCount * 3 + it.first.completionCount * 2 + it.first.commentCount }
                else -> enriched
            }
            CommunityRoutesResponse(sorted.map { it.first }, sorted.size)
        }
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
        val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 50
        call.respond(service.catalog(call.requireUserId(), region, limit, feed, sort))
    }
}
