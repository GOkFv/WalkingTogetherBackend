package com.walkingtogether.features.routes

import com.walkingtogether.core.database.isUniqueViolation
import com.walkingtogether.core.http.ConflictException
import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.routes.table.RoutePointsTable
import com.walkingtogether.features.routes.table.RoutesTable
import com.walkingtogether.features.participants.table.WalkParticipantsTable
import com.walkingtogether.features.safety.UserBlocksTable
import com.walkingtogether.features.friends.FriendshipsTable
import com.walkingtogether.features.social.UserFollowsTable
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.exceptions.ExposedSQLException
import org.jetbrains.exposed.sql.Op
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.batchInsert
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import org.jetbrains.exposed.sql.or
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

// ---------------------------------------------------------------------------
// Internal domain records (not serializable: API shapes live in models/)
// ---------------------------------------------------------------------------

data class RoutePointRecord(
    val id: Long,
    val seq: Int,
    val latitude: Double,
    val longitude: Double,
    val kind: String,
)

data class RouteRecord(
    val id: Long,
    val clientId: UUID?,
    val creatorId: Long,
    val creatorName: String,
    val title: String,
    val description: String?,
    val city: String?,
    val type: String,
    val difficulty: String,
    val startsAt: OffsetDateTime?,
    val maxParticipants: Int,
    val currentParticipants: Int,
    val status: String,
    val interests: String?,
    val visibility: String = "PUBLIC",
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
    val version: Int,
    val points: List<RoutePointRecord> = emptyList(),
    val regionId: String? = null,
)

/**
 * Persistence boundary for routes. Implementations may perform blocking JDBC calls:
 * callers (see [RouteService]) run them on an IO dispatcher.
 *
 * Only non-deleted routes are visible: every method filters `deleted_at IS NULL`.
 */
interface RouteRepository {

    suspend fun create(ownerId: Long, route: NewRoute): RouteRecord

    suspend fun findActiveById(id: Long): RouteRecord?

    /** Visible to [viewerId]: PUBLIC, owner, or a participant of an unlisted route. */
    suspend fun findVisibleById(id: Long, viewerId: Long): RouteRecord?

    /** Feed listing: non-deleted routes ordered by `starts_at ASC NULLS LAST, id`. */
    suspend fun list(filter: RouteFilter): List<RouteRecord>

    suspend fun count(filter: RouteFilter): Long

    /** Writes all mutable columns of [route] and returns the persisted state. */
    suspend fun update(route: RouteRecord): RouteRecord?

    /** Full replacement of a route's points; bumps the parent `version`/`updated_at`. */
    suspend fun replacePoints(routeId: Long, points: List<NewRoutePoint>): RouteRecord?

    /** Soft delete (`deleted_at = now()`); `true` when an active row was updated. */
    suspend fun softDelete(id: Long): Boolean
}

class ExposedRouteRepository : RouteRepository {

    override suspend fun create(ownerId: Long, route: NewRoute): RouteRecord = transaction {
        val routeId = try {
            RoutesTable.insertAndGetId {
                it[RoutesTable.clientId] = route.clientId
                it[RoutesTable.creatorId] = EntityID(ownerId, Users)
                it[RoutesTable.title] = route.title
                it[RoutesTable.description] = route.description
                it[RoutesTable.city] = route.city
                it[RoutesTable.regionId] = route.regionId
                it[RoutesTable.type] = route.type
                it[RoutesTable.difficulty] = route.difficulty
                it[RoutesTable.startsAt] = route.startsAt
                it[RoutesTable.maxParticipants] = route.maxParticipants
                it[RoutesTable.interests] = route.interests
                it[RoutesTable.visibility] = route.visibility
            }.value
        } catch (e: ExposedSQLException) {
            if (e.isUniqueViolation()) {
                throw ConflictException("Route with this clientId already exists", "client_id_conflict")
            }
            throw e
        }

        insertPoints(routeId, route.points)
        requireNotNull(load(routeId)) { "Route $routeId was not found right after insertion" }
    }

    override suspend fun findActiveById(id: Long): RouteRecord? = transaction { load(id) }

    override suspend fun findVisibleById(id: Long, viewerId: Long): RouteRecord? = transaction {
        val route = load(id) ?: return@transaction null
        val blocked = UserBlocksTable.selectAll()
            .where {
                ((UserBlocksTable.blockerId eq viewerId) and (UserBlocksTable.blockedId eq route.creatorId)) or
                    ((UserBlocksTable.blockerId eq route.creatorId) and (UserBlocksTable.blockedId eq viewerId))
            }
            .any()
        if (blocked) return@transaction null
        if (canViewRoute(route, viewerId)) return@transaction route
        return@transaction null
    }

    private fun canViewRoute(route: RouteRecord, viewerId: Long): Boolean {
        if (route.creatorId == viewerId) return true
        val viewerEntity = EntityID(viewerId, Users)
        val participant = WalkParticipantsTable.selectAll()
            .where {
                (WalkParticipantsTable.routeId eq EntityID(route.id, RoutesTable)) and
                    (WalkParticipantsTable.userId eq viewerEntity)
            }
            .any()
        if (participant && route.visibility != "ONLY_ME") return true
        val friend = FriendshipsTable.selectAll()
            .where {
                (FriendshipsTable.status eq "ACCEPTED") and
                    (((FriendshipsTable.requesterId eq viewerEntity) and
                        (FriendshipsTable.addresseeId eq EntityID(route.creatorId, Users))) or
                        ((FriendshipsTable.requesterId eq EntityID(route.creatorId, Users)) and
                            (FriendshipsTable.addresseeId eq viewerEntity)))
            }
            .any()
        val follows = UserFollowsTable.selectAll()
            .where {
                (UserFollowsTable.followerId eq viewerId) and
                    (UserFollowsTable.followeeId eq route.creatorId)
            }
            .any()
        return when (route.visibility) {
            "PUBLIC" -> true
            "FRIENDS" -> friend
            "FOLLOWERS" -> follows
            "CLOSE" -> friend || follows
            "UNLISTED" -> participant
            else -> false
        }
    }

    override suspend fun list(filter: RouteFilter): List<RouteRecord> = transaction {
        filteredRecords(filter).drop(filter.offset).take(filter.limit)
    }

    override suspend fun count(filter: RouteFilter): Long = transaction {
        filteredRecords(filter).size.toLong()
    }

    /** Query/date/distance work on the already visibility-filtered small result set. */
    private fun filteredRecords(filter: RouteFilter): List<RouteRecord> {
        var records = routesWithCreator.selectAll()
            .where(activePredicate(filter))
            .orderBy(RoutesTable.startsAt to SortOrder.ASC_NULLS_LAST, RoutesTable.id to SortOrder.ASC)
            .map { it.toRouteRecord() }
        filter.viewerId?.let { viewer ->
            records = records.filter { canViewRoute(it, viewer) }
        }

        filter.query?.let { query ->
            records = records.filter { route ->
                route.title.contains(query, ignoreCase = true) ||
                    route.description?.contains(query, ignoreCase = true) == true
            }
        }
        filter.startsFrom?.let { from ->
            records = records.filter { route -> route.startsAt?.let { !it.isBefore(from) } == true }
        }
        filter.startsBefore?.let { before ->
            records = records.filter { route -> route.startsAt?.let { !it.isAfter(before) } == true }
        }
        val lat = filter.nearLat
        val lng = filter.nearLng
        if (lat != null && lng != null) {
            val radius = filter.radiusKm ?: 10.0
            return records.mapNotNull { route ->
                val point = RoutePointsTable
                    .select(RoutePointsTable.latitude, RoutePointsTable.longitude)
                    .where { RoutePointsTable.routeId eq EntityID(route.id, RoutesTable) }
                    .orderBy(RoutePointsTable.seq to SortOrder.ASC)
                    .limit(1)
                    .singleOrNull()
                    ?: return@mapNotNull null
                val distance = haversineKm(
                    lat, lng,
                    point[RoutePointsTable.latitude], point[RoutePointsTable.longitude],
                )
                if (distance <= radius) route to distance else null
            }.sortedBy { it.second }.map { it.first }
        }
        return records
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

    override suspend fun update(route: RouteRecord): RouteRecord? = transaction {
        val updated = RoutesTable.update({ RoutesTable.id eq EntityID(route.id, RoutesTable) }) {
            it[RoutesTable.title] = route.title
            it[RoutesTable.description] = route.description
            it[RoutesTable.city] = route.city
            it[RoutesTable.regionId] = route.regionId
            it[RoutesTable.type] = route.type
            it[RoutesTable.difficulty] = route.difficulty
            it[RoutesTable.startsAt] = route.startsAt
            it[RoutesTable.maxParticipants] = route.maxParticipants
            it[RoutesTable.interests] = route.interests
            it[RoutesTable.visibility] = route.visibility
            it[RoutesTable.status] = route.status
            it[RoutesTable.version] = route.version
            it[RoutesTable.updatedAt] = route.updatedAt
        }
        if (updated == 0) null else load(route.id)
    }

    override suspend fun replacePoints(routeId: Long, points: List<NewRoutePoint>): RouteRecord? = transaction {
        val current = RoutesTable.select(RoutesTable.version)
            .where { (RoutesTable.id eq EntityID(routeId, RoutesTable)) and RoutesTable.deletedAt.isNull() }
            .limit(1)
            .singleOrNull() ?: return@transaction null

        // Unique (route_id, seq) makes a full replacement a delete-then-insert inside one transaction.
        RoutePointsTable.deleteWhere { pointsOfRoutePredicate(routeId) }
        insertPoints(routeId, points)

        RoutesTable.update({ RoutesTable.id eq EntityID(routeId, RoutesTable) }) {
            it[version] = current[RoutesTable.version] + 1
            it[updatedAt] = OffsetDateTime.now(ZoneOffset.UTC)
        }

        load(routeId)
    }

    override suspend fun softDelete(id: Long): Boolean = transaction {
        val current = RoutesTable.select(RoutesTable.version)
            .where { (RoutesTable.id eq EntityID(id, RoutesTable)) and RoutesTable.deletedAt.isNull() }
            .limit(1)
            .singleOrNull() ?: return@transaction false

        RoutesTable.update({ RoutesTable.id eq EntityID(id, RoutesTable) }) {
            it[deletedAt] = OffsetDateTime.now(ZoneOffset.UTC)
            it[version] = current[RoutesTable.version] + 1
        } > 0
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private val routesWithCreator = RoutesTable innerJoin Users

    private fun load(routeId: Long): RouteRecord? {
        val row = routesWithCreator.selectAll()
            .where { (RoutesTable.id eq EntityID(routeId, RoutesTable)) and RoutesTable.deletedAt.isNull() }
            .limit(1)
            .singleOrNull() ?: return null

        return row.toRouteRecord().copy(points = loadPoints(routeId))
    }

    private fun loadPoints(routeId: Long): List<RoutePointRecord> =
        RoutePointsTable.selectAll()
            .where { RoutePointsTable.routeId eq EntityID(routeId, RoutesTable) }
            .orderBy(RoutePointsTable.seq to SortOrder.ASC)
            .map { it.toPointRecord() }

    private fun insertPoints(routeId: Long, points: List<NewRoutePoint>) {
        if (points.isEmpty()) return
        // Exposed batchInsert cannot rely on DB defaults (created_at/updated_at are NOT NULL
        // with DEFAULT now() in Flyway), so timestamps are provided explicitly.
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        RoutePointsTable.batchInsert(points) { point ->
            this[RoutePointsTable.routeId] = EntityID(routeId, RoutesTable)
            this[RoutePointsTable.seq] = point.seq
            this[RoutePointsTable.latitude] = point.latitude
            this[RoutePointsTable.longitude] = point.longitude
            this[RoutePointsTable.kind] = point.kind
            this[RoutePointsTable.createdAt] = now
            this[RoutePointsTable.updatedAt] = now
        }
    }

    private fun pointsOfRoutePredicate(routeId: Long): Op<Boolean> =
        Op.build { RoutePointsTable.routeId eq EntityID(routeId, RoutesTable) }

    private fun activePredicate(filter: RouteFilter): Op<Boolean> = Op.build {
        var predicate: Op<Boolean> = RoutesTable.deletedAt.isNull()
        filter.viewerId?.let { viewer ->
            val blockedCreators = (
                UserBlocksTable.select(UserBlocksTable.blockedId)
                    .where { UserBlocksTable.blockerId eq viewer }
                    .map { it[UserBlocksTable.blockedId] } +
                    UserBlocksTable.select(UserBlocksTable.blockerId)
                        .where { UserBlocksTable.blockedId eq viewer }
                        .map { it[UserBlocksTable.blockerId] }
                ).distinct()
            if (blockedCreators.isNotEmpty()) {
                predicate = predicate and
                    (RoutesTable.creatorId notInList blockedCreators.map { EntityID(it, Users) })
            }
        }
        filter.city?.let { predicate = predicate and (RoutesTable.city eq it) }
        filter.type?.let { predicate = predicate and (RoutesTable.type eq it) }
        filter.difficulty?.let { predicate = predicate and (RoutesTable.difficulty eq it) }
        predicate
    }

    private fun ResultRow.toRouteRecord(): RouteRecord = RouteRecord(
        id = this[RoutesTable.id].value,
        clientId = this[RoutesTable.clientId],
        creatorId = this[RoutesTable.creatorId].value,
        creatorName = this[Users.username],
        title = this[RoutesTable.title],
        description = this[RoutesTable.description],
        city = this[RoutesTable.city],
        type = this[RoutesTable.type],
        difficulty = this[RoutesTable.difficulty],
        startsAt = this[RoutesTable.startsAt],
        maxParticipants = this[RoutesTable.maxParticipants],
        currentParticipants = this[RoutesTable.currentParticipants],
        status = this[RoutesTable.status],
        interests = this[RoutesTable.interests],
        visibility = this[RoutesTable.visibility],
        createdAt = this[RoutesTable.createdAt],
        updatedAt = this[RoutesTable.updatedAt],
        version = this[RoutesTable.version],
        regionId = this[RoutesTable.regionId],
    )

    private fun ResultRow.toPointRecord(): RoutePointRecord = RoutePointRecord(
        id = this[RoutePointsTable.id].value,
        seq = this[RoutePointsTable.seq],
        latitude = this[RoutePointsTable.latitude],
        longitude = this[RoutePointsTable.longitude],
        kind = this[RoutePointsTable.kind],
    )
}
