package com.walkingtogether.features.routes

import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.features.auth.table.Users
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import java.time.OffsetDateTime
import java.time.ZoneOffset

object RouteLiveLocationsTable : Table("route_live_locations") {
    val routeId = long("route_id")
    val userId = long("user_id")
    val latitude = double("latitude")
    val longitude = double("longitude")
    val updatedAt = timestampWithTimeZone("updated_at")
    override val primaryKey = PrimaryKey(routeId, userId)
}

@Serializable
data class UpdateRouteLocationRequest(
    val latitude: Double,
    val longitude: Double,
)

@Serializable
data class LiveRouteLocationDto(
    val userId: Long,
    val username: String,
    val latitude: Double,
    val longitude: Double,
    val updatedAt: String,
)

@Serializable
data class RouteLiveLocationsResponse(
    val items: List<LiveRouteLocationDto> = emptyList(),
)

class RouteLiveLocationService(
    private val routeRepository: RouteRepository = ExposedRouteRepository(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun update(userId: Long, routeId: Long, request: UpdateRouteLocationRequest): Unit =
        withContext(ioDispatcher) {
            if (!request.latitude.isFinite() || !request.longitude.isFinite() ||
                request.latitude !in -90.0..90.0 || request.longitude !in -180.0..180.0
            ) throw ValidationException("Invalid coordinates")
            if (routeRepository.findVisibleById(routeId, userId) == null) {
                throw NotFoundException("Route not found")
            }
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            transaction {
                RouteLiveLocationsTable.deleteWhere {
                    (RouteLiveLocationsTable.routeId eq routeId) and
                        (RouteLiveLocationsTable.userId eq userId)
                }
                RouteLiveLocationsTable.insert {
                    it[RouteLiveLocationsTable.routeId] = routeId
                    it[RouteLiveLocationsTable.userId] = userId
                    it[RouteLiveLocationsTable.latitude] = request.latitude
                    it[RouteLiveLocationsTable.longitude] = request.longitude
                    it[RouteLiveLocationsTable.updatedAt] = now
                }
            }
        }

    suspend fun list(viewerId: Long, routeId: Long): RouteLiveLocationsResponse =
        withContext(ioDispatcher) {
            if (routeRepository.findVisibleById(routeId, viewerId) == null) {
                throw NotFoundException("Route not found")
            }
            val cutoff = OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(10)
            transaction {
                val rows = RouteLiveLocationsTable.selectAll()
                    .where {
                        (RouteLiveLocationsTable.routeId eq routeId) and
                            (RouteLiveLocationsTable.updatedAt greaterEq cutoff)
                    }
                    .toList()
                val userIds = rows.map { it[RouteLiveLocationsTable.userId] }.distinct()
                val names = if (userIds.isEmpty()) emptyMap() else Users.select(Users.id, Users.username)
                    .where { Users.id inList userIds.map { EntityID(it, Users) } }
                    .associate { it[Users.id].value to it[Users.username] }
                RouteLiveLocationsResponse(
                    rows.map { row ->
                        LiveRouteLocationDto(
                            userId = row[RouteLiveLocationsTable.userId],
                            username = names[row[RouteLiveLocationsTable.userId]] ?: "Участник",
                            latitude = row[RouteLiveLocationsTable.latitude],
                            longitude = row[RouteLiveLocationsTable.longitude],
                            updatedAt = row[RouteLiveLocationsTable.updatedAt].toString(),
                        )
                    }
                )
            }
        }
}
