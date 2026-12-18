package com.walkingtogether.features.routes

import com.walkingtogether.core.http.ConflictException
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** In-memory [RouteRepository] for unit and Ktor tests (no database required). */
class InMemoryRouteRepository(
    usernames: Map<Long, String> = emptyMap(),
) : RouteRepository {

    private val usernames = usernames.toMutableMap()
    private val routes = linkedMapOf<Long, RouteRecord>()
    private val points = mutableMapOf<Long, MutableList<RoutePointRecord>>()
    private val deleted = mutableSetOf<Long>()
    private var nextRouteId = 1L
    private var nextPointId = 1L

    override suspend fun create(ownerId: Long, route: NewRoute): RouteRecord {
        if (route.clientId != null && routes.values.any { it.clientId == route.clientId && it.id !in deleted }) {
            throw ConflictException("Route with this clientId already exists", "client_id_conflict")
        }
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val id = nextRouteId++
        val storedPoints = route.points.map { it.toRecord() }

        val record = RouteRecord(
            id = id,
            clientId = route.clientId,
            creatorId = ownerId,
            creatorName = usernameOf(ownerId),
            title = route.title,
            description = route.description,
            city = route.city,
            type = route.type,
            difficulty = route.difficulty,
            startsAt = route.startsAt,
            maxParticipants = route.maxParticipants,
            currentParticipants = 0,
            status = "ACTIVE",
            interests = route.interests,
            visibility = route.visibility,
            createdAt = now,
            updatedAt = now,
            version = 1,
        )
        routes[id] = record
        points[id] = storedPoints.toMutableList()
        return record.copy(points = storedPoints)
    }

    override suspend fun findActiveById(id: Long): RouteRecord? {
        if (id in deleted) return null
        val record = routes[id] ?: return null
        return record.copy(points = points[id].orEmpty().toList())
    }

    override suspend fun findVisibleById(id: Long, viewerId: Long): RouteRecord? {
        val route = findActiveById(id) ?: return null
        return if (route.visibility == "PUBLIC" || route.creatorId == viewerId) route else null
    }

    override suspend fun list(filter: RouteFilter): List<RouteRecord> = activeRecords()
        .filter { record -> filter.viewerId == null || record.visibility == "PUBLIC" || record.creatorId == filter.viewerId }
        .filter { record -> filter.city == null || record.city == filter.city }
        .filter { record -> filter.type == null || record.type == filter.type }
        .filter { record -> filter.difficulty == null || record.difficulty == filter.difficulty }
        .sortedWith(
            compareBy(
                { it.startsAt?.toInstant()?.toEpochMilli() ?: Long.MAX_VALUE },
                { it.id },
            ),
        )
        .drop(filter.offset)
        .take(filter.limit)

    override suspend fun count(filter: RouteFilter): Long = activeRecords()
        .filter { record -> filter.viewerId == null || record.visibility == "PUBLIC" || record.creatorId == filter.viewerId }
        .filter { record -> filter.city == null || record.city == filter.city }
        .filter { record -> filter.type == null || record.type == filter.type }
        .filter { record -> filter.difficulty == null || record.difficulty == filter.difficulty }
        .size
        .toLong()

    override suspend fun update(route: RouteRecord): RouteRecord? {
        if (route.id in deleted || !routes.containsKey(route.id)) return null
        routes[route.id] = route
        return route.copy(points = points[route.id].orEmpty().toList())
    }

    override suspend fun replacePoints(routeId: Long, points: List<NewRoutePoint>): RouteRecord? {
        if (routeId in deleted) return null
        val record = routes[routeId] ?: return null
        val storedPoints = points.map { it.toRecord() }
        this.points[routeId] = storedPoints.toMutableList()
        val updated = record.copy(
            version = record.version + 1,
            updatedAt = OffsetDateTime.now(ZoneOffset.UTC),
        )
        routes[routeId] = updated
        return updated.copy(points = storedPoints)
    }

    override suspend fun softDelete(id: Long): Boolean {
        if (id in deleted || !routes.containsKey(id)) return false
        deleted += id
        return true
    }

    fun isDeleted(id: Long): Boolean = id in deleted

    private fun activeRecords(): List<RouteRecord> =
        routes.values.filter { it.id !in deleted }

    private fun NewRoutePoint.toRecord(): RoutePointRecord =
        RoutePointRecord(
            id = nextPointId++,
            seq = seq,
            latitude = latitude,
            longitude = longitude,
            kind = kind,
        )

    private fun usernameOf(userId: Long): String = usernames[userId] ?: "user$userId"
}
