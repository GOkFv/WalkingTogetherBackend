package com.walkingtogether.features.participants

import com.walkingtogether.core.database.isForeignKeyViolation
import com.walkingtogether.core.database.isUniqueViolation
import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.participants.table.WalkParticipantsTable
import com.walkingtogether.features.routes.table.RoutesTable
import com.walkingtogether.features.safety.UserBlocksTable
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.exceptions.ExposedSQLException
import org.jetbrains.exposed.sql.Op
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.or
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insertIgnore
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import java.time.OffsetDateTime
import java.time.ZoneOffset

// ---------------------------------------------------------------------------
// Internal domain records (not serializable: API shapes live in models/)
// ---------------------------------------------------------------------------

data class ParticipantRecord(
    val userId: Long,
    val userName: String,
    val joinedAt: OffsetDateTime,
)

/** Route counters as stored in `routes`; `currentParticipants` is maintained by DB triggers. */
data class RouteParticipantState(
    val routeId: Long,
    val currentParticipants: Int,
    val maxParticipants: Int,
)

/** Outcome of [ParticipantRepository.join]. */
sealed interface JoinResult {

    /** Participant row exists after the call; [created] is `false` for a repeated join. */
    data class Joined(
        val participant: ParticipantRecord,
        val state: RouteParticipantState,
        val created: Boolean,
    ) : JoinResult

    data class RouteFull(val state: RouteParticipantState) : JoinResult

    data object RouteNotFound : JoinResult
}

/** Outcome of [ParticipantRepository.leave]. */
sealed interface LeaveResult {

    /** [removed] is `false` when the user was not a participant (idempotent leave). */
    data class Left(val state: RouteParticipantState, val removed: Boolean) : LeaveResult

    data object RouteNotFound : LeaveResult
}

/**
 * Persistence boundary for route participants. Implementations may perform blocking
 * JDBC calls: callers (see [ParticipantService]) run them on an IO dispatcher.
 *
 * Only non-deleted routes are visible: every method filters `deleted_at IS NULL`.
 */
interface ParticipantRepository {

    /** Route existence and counters; `null` when the route is missing or soft-deleted. */
    suspend fun findRouteState(routeId: Long): RouteParticipantState?

    /** Participants ordered by `joined_at ASC, user_id ASC`. */
    suspend fun listParticipants(routeId: Long): List<ParticipantRecord>

    /** Idempotent join: a repeated call returns the current state with `created = false`. */
    suspend fun join(routeId: Long, userId: Long): JoinResult

    /** Idempotent leave: leaving a route the user has not joined is not an error. */
    suspend fun leave(routeId: Long, userId: Long): LeaveResult
}

class ExposedParticipantRepository : ParticipantRepository {

    override suspend fun findRouteState(routeId: Long): RouteParticipantState? = transaction {
        routeState(routeId)
    }

    override suspend fun listParticipants(routeId: Long): List<ParticipantRecord> = transaction {
        participantsWithUser()
            .selectAll()
            .where { WalkParticipantsTable.routeId eq EntityID(routeId, RoutesTable) }
            .orderBy(WalkParticipantsTable.joinedAt to SortOrder.ASC, WalkParticipantsTable.userId to SortOrder.ASC)
            .map { it.toRecord() }
    }

    override suspend fun join(routeId: Long, userId: Long): JoinResult = transaction {
        // Lock the route row so two concurrent joins cannot both pass the capacity check.
        val locked = routeState(routeId, lock = true) ?: return@transaction JoinResult.RouteNotFound

        findParticipant(routeId, userId)?.let { existing ->
            val state = routeState(routeId) ?: locked
            return@transaction JoinResult.Joined(existing, state, created = false)
        }

        // Hidden routes are reachable via an invite code; a guessed id cannot join directly.
        val access = RoutesTable.select(RoutesTable.visibility, RoutesTable.creatorId)
            .where { RoutesTable.id eq EntityID(routeId, RoutesTable) }
            .singleOrNull()
        if (access != null) {
            val creatorId = access[RoutesTable.creatorId].value
            if (access[RoutesTable.visibility] != "PUBLIC" && creatorId != userId) {
                return@transaction JoinResult.RouteNotFound
            }
            val blocked = UserBlocksTable.selectAll().where {
                ((UserBlocksTable.blockerId eq userId) and (UserBlocksTable.blockedId eq creatorId)) or
                    ((UserBlocksTable.blockerId eq creatorId) and (UserBlocksTable.blockedId eq userId))
            }.any()
            if (blocked) return@transaction JoinResult.RouteNotFound
        }

        if (locked.currentParticipants >= locked.maxParticipants) {
            return@transaction JoinResult.RouteFull(locked)
        }

        val inserted = try {
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            WalkParticipantsTable.insertIgnore {
                it[WalkParticipantsTable.routeId] = EntityID(routeId, RoutesTable)
                it[WalkParticipantsTable.userId] = EntityID(userId, Users)
                it[WalkParticipantsTable.joinedAt] = now
                it[WalkParticipantsTable.createdAt] = now
                it[WalkParticipantsTable.updatedAt] = now
            }.insertedCount > 0
        } catch (e: ExposedSQLException) {
            when {
                e.isForeignKeyViolation() -> return@transaction JoinResult.RouteNotFound
                // Lost the race against a concurrent join of the same user: read back below.
                e.isUniqueViolation() -> false
                else -> throw e
            }
        }

        // Re-read after the insert: the AFTER INSERT trigger has already recomputed
        // `routes.current_participants`, so the state returned to the client is fresh.
        val participant = findParticipant(routeId, userId)
            ?: return@transaction JoinResult.RouteNotFound
        JoinResult.Joined(participant, routeState(routeId) ?: locked, created = inserted)
    }

    override suspend fun leave(routeId: Long, userId: Long): LeaveResult = transaction {
        val locked = routeState(routeId, lock = true) ?: return@transaction LeaveResult.RouteNotFound

        val removed = WalkParticipantsTable.deleteWhere { participantPredicate(routeId, userId) } > 0

        // Re-read after the delete: the AFTER DELETE trigger has already recomputed the count.
        LeaveResult.Left(routeState(routeId) ?: locked, removed)
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private fun participantsWithUser() = WalkParticipantsTable innerJoin Users

    private fun participantPredicate(routeId: Long, userId: Long): Op<Boolean> = Op.build {
        (WalkParticipantsTable.routeId eq EntityID(routeId, RoutesTable)) and
            (WalkParticipantsTable.userId eq EntityID(userId, Users))
    }

    private fun routeState(routeId: Long, lock: Boolean = false): RouteParticipantState? {
        val query = RoutesTable
            .select(RoutesTable.currentParticipants, RoutesTable.maxParticipants)
            .where { (RoutesTable.id eq EntityID(routeId, RoutesTable)) and RoutesTable.deletedAt.isNull() }
            .limit(1)
        val row = (if (lock) query.forUpdate() else query).singleOrNull() ?: return null

        return RouteParticipantState(
            routeId = routeId,
            currentParticipants = row[RoutesTable.currentParticipants],
            maxParticipants = row[RoutesTable.maxParticipants],
        )
    }

    private fun findParticipant(routeId: Long, userId: Long): ParticipantRecord? =
        participantsWithUser()
            .selectAll()
            .where { participantPredicate(routeId, userId) }
            .limit(1)
            .singleOrNull()
            ?.toRecord()

    private fun ResultRow.toRecord(): ParticipantRecord = ParticipantRecord(
        userId = this[WalkParticipantsTable.userId].value,
        userName = this[Users.username],
        joinedAt = this[WalkParticipantsTable.joinedAt],
    )
}
