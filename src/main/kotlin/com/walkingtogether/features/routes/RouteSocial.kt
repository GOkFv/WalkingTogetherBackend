package com.walkingtogether.features.routes

import com.walkingtogether.core.http.ForbiddenException
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.core.http.receiveJson
import com.walkingtogether.core.http.requirePathId
import com.walkingtogether.core.http.requireUserId
import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.routes.table.RoutesTable
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.isNull
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.insertIgnore
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone
import org.jetbrains.exposed.sql.or
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Serializable
data class AddRouteCommentRequest(val text: String = "")

@Serializable
data class AddRouteDifficultyRequest(
    val kind: String = "OTHER",
    val comment: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
)

@Serializable
data class RouteCommentDto(
    val id: Long,
    val userId: Long,
    val username: String,
    val text: String,
    val createdAt: String,
)

@Serializable
data class RouteDifficultyDto(
    val id: Long,
    val userId: Long,
    val username: String,
    val kind: String,
    val comment: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val createdAt: String,
)

@Serializable
data class RouteSocialResponse(
    val likeCount: Int,
    val likedByMe: Boolean,
    val commentCount: Int,
    val comments: List<RouteCommentDto> = emptyList(),
    val difficultyCount: Int,
    val difficulties: List<RouteDifficultyDto> = emptyList(),
)

object RouteLikesTable : Table("route_likes") {
    val routeId = long("route_id").references(RoutesTable.id, onDelete = ReferenceOption.CASCADE)
    val userId = long("user_id").references(Users.id, onDelete = ReferenceOption.CASCADE)
    val createdAt = timestampWithTimeZone("created_at")
    override val primaryKey = PrimaryKey(routeId, userId)
}

object RouteCommentsTable : LongIdTable("route_comments", "id") {
    val routeId = long("route_id").references(RoutesTable.id, onDelete = ReferenceOption.CASCADE)
    val userId = long("user_id").references(Users.id, onDelete = ReferenceOption.CASCADE)
    val body = varchar("body", 1000)
    val createdAt = timestampWithTimeZone("created_at")
    val deletedAt = timestampWithTimeZone("deleted_at").nullable()
}

object RouteDifficultiesTable : LongIdTable("route_difficulties", "id") {
    val routeId = long("route_id").references(RoutesTable.id, onDelete = ReferenceOption.CASCADE)
    val userId = long("user_id").references(Users.id, onDelete = ReferenceOption.CASCADE)
    val kind = varchar("kind", 24)
    val comment = varchar("comment", 500).nullable()
    val latitude = double("latitude").nullable()
    val longitude = double("longitude").nullable()
    val createdAt = timestampWithTimeZone("created_at")
}

class RouteSocialService(
    private val routeRepository: RouteRepository = ExposedRouteRepository(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun social(userId: Long, routeId: Long): RouteSocialResponse = withContext(ioDispatcher) {
        routeRepository.findVisibleById(routeId, userId) ?: throw NotFoundException("Маршрут не найден")
        transaction {
            val likes = RouteLikesTable.selectAll().where { RouteLikesTable.routeId eq routeId }.toList()
            val comments = RouteCommentsTable.selectAll()
                .where { (RouteCommentsTable.routeId eq routeId) and RouteCommentsTable.deletedAt.isNull() }
                .orderBy(RouteCommentsTable.createdAt)
                .toList()
            val difficulties = RouteDifficultiesTable.selectAll()
                .where { RouteDifficultiesTable.routeId eq routeId }
                .orderBy(RouteDifficultiesTable.createdAt)
                .toList()
            val userIds = (comments.map { it[RouteCommentsTable.userId] } + difficulties.map { it[RouteDifficultiesTable.userId] }).distinct()
            val names = if (userIds.isEmpty()) emptyMap() else Users.select(Users.id, Users.username)
                .where { Users.id inList userIds.map { EntityID(it, Users) } }
                .associate { it[Users.id].value to it[Users.username] }
            RouteSocialResponse(
                likeCount = likes.size,
                likedByMe = likes.any { it[RouteLikesTable.userId] == userId },
                commentCount = comments.size,
                comments = comments.map {
                    RouteCommentDto(
                        id = it[RouteCommentsTable.id].value,
                        userId = it[RouteCommentsTable.userId],
                        username = names[it[RouteCommentsTable.userId]] ?: "Пользователь",
                        text = it[RouteCommentsTable.body],
                        createdAt = it[RouteCommentsTable.createdAt].toString(),
                    )
                },
                difficultyCount = difficulties.size,
                difficulties = difficulties.map {
                    RouteDifficultyDto(
                        id = it[RouteDifficultiesTable.id].value,
                        userId = it[RouteDifficultiesTable.userId],
                        username = names[it[RouteDifficultiesTable.userId]] ?: "Пользователь",
                        kind = it[RouteDifficultiesTable.kind],
                        comment = it[RouteDifficultiesTable.comment],
                        latitude = it[RouteDifficultiesTable.latitude],
                        longitude = it[RouteDifficultiesTable.longitude],
                        createdAt = it[RouteDifficultiesTable.createdAt].toString(),
                    )
                },
            )
        }
    }

    suspend fun toggleLike(userId: Long, routeId: Long): RouteSocialResponse = withContext(ioDispatcher) {
        routeRepository.findVisibleById(routeId, userId) ?: throw NotFoundException("Маршрут не найден")
        transaction {
            val exists = RouteLikesTable.selectAll().where {
                (RouteLikesTable.routeId eq routeId) and (RouteLikesTable.userId eq userId)
            }.any()
            if (exists) {
                RouteLikesTable.deleteWhere { (RouteLikesTable.routeId eq routeId) and (RouteLikesTable.userId eq userId) }
            } else {
                RouteLikesTable.insertIgnore {
                    it[RouteLikesTable.routeId] = routeId
                    it[RouteLikesTable.userId] = userId
                    it[RouteLikesTable.createdAt] = OffsetDateTime.now(ZoneOffset.UTC)
                }
            }
        }
        social(userId, routeId)
    }

    suspend fun addComment(userId: Long, routeId: Long, rawText: String): RouteSocialResponse = withContext(ioDispatcher) {
        val text = rawText.trim()
        if (text.isEmpty()) throw ValidationException("Комментарий не может быть пустым")
        if (text.length > 1000) throw ValidationException("Комментарий слишком длинный")
        routeRepository.findVisibleById(routeId, userId) ?: throw NotFoundException("Маршрут не найден")
        transaction {
            RouteCommentsTable.insertAndGetId {
                it[RouteCommentsTable.routeId] = routeId
                it[RouteCommentsTable.userId] = userId
                it[body] = text
                it[createdAt] = OffsetDateTime.now(ZoneOffset.UTC)
            }
        }
        social(userId, routeId)
    }

    suspend fun deleteComment(userId: Long, routeId: Long, commentId: Long): RouteSocialResponse = withContext(ioDispatcher) {
        val route = routeRepository.findVisibleById(routeId, userId) ?: throw NotFoundException("Маршрут не найден")
        transaction {
            val comment = RouteCommentsTable.selectAll().where { RouteCommentsTable.id eq commentId }.singleOrNull()
                ?: throw NotFoundException("Комментарий не найден")
            if (comment[RouteCommentsTable.routeId] != routeId) throw NotFoundException("Комментарий не найден")
            if (comment[RouteCommentsTable.userId] != userId && route.creatorId != userId) {
                throw ForbiddenException("Удалить комментарий может автор или владелец маршрута")
            }
            RouteCommentsTable.update({ RouteCommentsTable.id eq commentId }) {
                it[deletedAt] = OffsetDateTime.now(ZoneOffset.UTC)
            }
        }
        social(userId, routeId)
    }

    suspend fun addDifficulty(userId: Long, routeId: Long, request: AddRouteDifficultyRequest): RouteSocialResponse = withContext(ioDispatcher) {
        val kind = request.kind.trim().uppercase()
        if (kind !in DIFFICULTY_KINDS) throw ValidationException("Неизвестный тип сложного момента")
        val comment = request.comment?.trim()?.takeIf { it.isNotEmpty() }
        if (comment != null && comment.length > 500) throw ValidationException("Комментарий слишком длинный")
        val lat = request.latitude
        val lon = request.longitude
        if (lat != null && (lat !in -90.0..90.0 || lon == null || lon !in -180.0..180.0)) {
            throw ValidationException("Некорректные координаты сложного момента")
        }
        routeRepository.findVisibleById(routeId, userId) ?: throw NotFoundException("Маршрут не найден")
        transaction {
            RouteDifficultiesTable.insertAndGetId {
                it[RouteDifficultiesTable.routeId] = routeId
                it[RouteDifficultiesTable.userId] = userId
                it[RouteDifficultiesTable.kind] = kind
                it[RouteDifficultiesTable.comment] = comment
                it[RouteDifficultiesTable.latitude] = lat
                it[RouteDifficultiesTable.longitude] = lon
                it[RouteDifficultiesTable.createdAt] = OffsetDateTime.now(ZoneOffset.UTC)
            }
        }
        social(userId, routeId)
    }

    private companion object {
        val DIFFICULTY_KINDS = setOf("STAIRS", "MUD", "ICE", "CLOSED", "DANGEROUS", "GPS", "OTHER")
    }
}

fun Route.routeSocialRoutes(service: RouteSocialService = RouteSocialService()) {
    route("/routes/{id}/social") {
        get { call.respond(service.social(call.requireUserId(), call.requirePathId())) }
    }
    post("/routes/{id}/like") {
        call.respond(service.toggleLike(call.requireUserId(), call.requirePathId()))
    }
    post("/routes/{id}/comments") {
        val request = call.receiveJson<AddRouteCommentRequest>()
        call.respond(HttpStatusCode.Created, service.addComment(call.requireUserId(), call.requirePathId(), request.text))
    }
    delete("/routes/{id}/comments/{commentId}") {
        val routeId = call.requirePathId("id")
        val commentId = call.requirePathId("commentId")
        call.respond(service.deleteComment(call.requireUserId(), routeId, commentId))
    }
    post("/routes/{id}/difficulties") {
        val request = call.receiveJson<AddRouteDifficultyRequest>()
        call.respond(HttpStatusCode.Created, service.addDifficulty(call.requireUserId(), call.requirePathId(), request))
    }
}
