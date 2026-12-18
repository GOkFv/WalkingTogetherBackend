package com.walkingtogether.features.routes

import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.core.http.receiveJson
import com.walkingtogether.core.http.requirePathId
import com.walkingtogether.core.http.requireUserId
import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.Op
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insertIgnore
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.math.roundToInt

@Serializable
data class RouteFeedbackSummary(
    val routeId: Long,
    val completedCount: Int,
    val completedByMe: Boolean,
    val ratingCount: Int,
    val myRating: Int? = null,
    val ratingAverage: Double? = null,
)

@Serializable
data class SetRouteCompletionRequest(val completed: Boolean)

@Serializable
data class SetRouteRatingRequest(val rating: Int)

object RouteCompletionsTable : Table("route_completions") {
    val userId = long("user_id")
    val routeId = long("route_id")
    val completedAt = timestampWithTimeZone("completed_at")
    override val primaryKey = PrimaryKey(userId, routeId)
}

object RouteRatingsTable : Table("route_ratings") {
    val userId = long("user_id")
    val routeId = long("route_id")
    val rating = short("rating")
    val updatedAt = timestampWithTimeZone("updated_at")
    override val primaryKey = PrimaryKey(userId, routeId)
}

interface RouteFeedbackRepository {
    suspend fun summary(routeId: Long, viewerId: Long): RouteFeedbackSummary

    suspend fun setCompleted(routeId: Long, userId: Long, completed: Boolean): RouteFeedbackSummary

    suspend fun setRating(routeId: Long, userId: Long, rating: Int): RouteFeedbackSummary
}

class ExposedRouteFeedbackRepository : RouteFeedbackRepository {

    override suspend fun summary(routeId: Long, viewerId: Long): RouteFeedbackSummary = transaction {
        readSummary(routeId, viewerId)
    }

    override suspend fun setCompleted(
        routeId: Long,
        userId: Long,
        completed: Boolean,
    ): RouteFeedbackSummary = transaction {
        if (completed) {
            RouteCompletionsTable.insertIgnore {
                it[RouteCompletionsTable.userId] = userId
                it[RouteCompletionsTable.routeId] = routeId
                it[RouteCompletionsTable.completedAt] = OffsetDateTime.now(ZoneOffset.UTC)
            }
        } else {
            RouteCompletionsTable.deleteWhere {
                (RouteCompletionsTable.userId eq userId) and (RouteCompletionsTable.routeId eq routeId)
            }
        }
        readSummary(routeId, userId)
    }

    override suspend fun setRating(
        routeId: Long,
        userId: Long,
        rating: Int,
    ): RouteFeedbackSummary = transaction {
        val existing = RouteRatingsTable.selectAll().where {
            (RouteRatingsTable.userId eq userId) and (RouteRatingsTable.routeId eq routeId)
        }.any()
        if (existing) {
            RouteRatingsTable.update({
                (RouteRatingsTable.userId eq userId) and (RouteRatingsTable.routeId eq routeId)
            }) {
                it[RouteRatingsTable.rating] = rating.toShort()
                it[RouteRatingsTable.updatedAt] = OffsetDateTime.now(ZoneOffset.UTC)
            }
        } else {
            RouteRatingsTable.insertIgnore {
                it[RouteRatingsTable.userId] = userId
                it[RouteRatingsTable.routeId] = routeId
                it[RouteRatingsTable.rating] = rating.toShort()
                it[RouteRatingsTable.updatedAt] = OffsetDateTime.now(ZoneOffset.UTC)
            }
        }
        readSummary(routeId, userId)
    }

    private fun readSummary(routeId: Long, viewerId: Long): RouteFeedbackSummary {
        val completedCount = RouteCompletionsTable.selectAll().where {
            RouteCompletionsTable.routeId eq routeId
        }.count().toInt()
        val completedByMe = RouteCompletionsTable.selectAll().where {
            (RouteCompletionsTable.routeId eq routeId) and (RouteCompletionsTable.userId eq viewerId)
        }.any()
        val ratings = RouteRatingsTable.selectAll().where {
            RouteRatingsTable.routeId eq routeId
        }.map { it[RouteRatingsTable.rating].toInt() }
        val myRating = RouteRatingsTable.selectAll().where {
            (RouteRatingsTable.routeId eq routeId) and (RouteRatingsTable.userId eq viewerId)
        }.limit(1).singleOrNull()?.get(RouteRatingsTable.rating)?.toInt()
        val avg = if (ratings.isEmpty()) null else {
            (ratings.average() * 10.0).roundToInt() / 10.0
        }
        return RouteFeedbackSummary(
            routeId = routeId,
            completedCount = completedCount,
            completedByMe = completedByMe,
            ratingCount = ratings.size,
            myRating = myRating,
            ratingAverage = avg,
        )
    }
}

class RouteFeedbackService(
    private val repository: RouteFeedbackRepository = ExposedRouteFeedbackRepository(),
    private val routeRepository: RouteRepository = ExposedRouteRepository(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun get(userId: Long, routeId: Long): RouteFeedbackSummary = withContext(ioDispatcher) {
        requireVisible(userId, routeId)
        repository.summary(routeId, userId)
    }

    suspend fun setCompleted(
        userId: Long,
        routeId: Long,
        completed: Boolean,
    ): RouteFeedbackSummary = withContext(ioDispatcher) {
        requireVisible(userId, routeId)
        repository.setCompleted(routeId, userId, completed)
    }

    suspend fun setRating(
        userId: Long,
        routeId: Long,
        rating: Int,
    ): RouteFeedbackSummary = withContext(ioDispatcher) {
        if (rating !in 1..5) throw ValidationException("rating must be between 1 and 5")
        requireVisible(userId, routeId)
        repository.setRating(routeId, userId, rating)
    }

    private suspend fun requireVisible(userId: Long, routeId: Long) {
        routeRepository.findVisibleById(routeId, userId) ?: throw NotFoundException("Route not found")
    }
}

fun Route.routeFeedbackRoutes(feedbackService: RouteFeedbackService) {
    route("/routes/{id}") {
        get("/feedback") {
            call.respond(feedbackService.get(call.requireUserId(), call.requirePathId()))
        }
        put("/completion") {
            val request = call.receiveJson<SetRouteCompletionRequest>()
            call.respond(
                feedbackService.setCompleted(call.requireUserId(), call.requirePathId(), request.completed)
            )
        }
        put("/rating") {
            val request = call.receiveJson<SetRouteRatingRequest>()
            call.respond(
                feedbackService.setRating(call.requireUserId(), call.requirePathId(), request.rating)
            )
        }
    }
}
