package com.walkingtogether.features.participants

import com.walkingtogether.features.routes.RouteRepository
import com.walkingtogether.features.routes.RouteRecord
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * In-memory [ParticipantRepository] for unit and Ktor tests (no database required).
 *
 * Route existence, capacity and soft-delete state come from [routeRepository], so the
 * participant store always sees the same routes as the routes API. `currentParticipants`
 * is derived from the stored rows, mirroring what the PostgreSQL triggers do.
 */
class InMemoryParticipantRepository(
    private val routeRepository: RouteRepository,
    usernames: Map<Long, String> = emptyMap(),
) : ParticipantRepository {

    private data class StoredParticipant(
        val userId: Long,
        val userName: String,
        val joinedAt: OffsetDateTime,
    )

    private val usernames = usernames.toMutableMap()
    private val byRoute = mutableMapOf<Long, MutableList<StoredParticipant>>()
    private var joinedCounter = 0L

    override suspend fun findRouteState(routeId: Long): RouteParticipantState? {
        val route = routeRepository.findActiveById(routeId) ?: return null
        return route.toState(participantsOf(routeId).size)
    }

    override suspend fun listParticipants(routeId: Long): List<ParticipantRecord> =
        participantsOf(routeId)
            .sortedWith(compareBy<StoredParticipant>({ it.joinedAt }, { it.userId }))
            .map { it.toRecord() }

    override suspend fun join(routeId: Long, userId: Long): JoinResult {
        val route = routeRepository.findActiveById(routeId) ?: return JoinResult.RouteNotFound
        val participants = byRoute.getOrPut(routeId) { mutableListOf() }

        participants.firstOrNull { it.userId == userId }?.let { existing ->
            return JoinResult.Joined(existing.toRecord(), route.toState(participants.size), created = false)
        }
        if (participants.size >= route.maxParticipants) {
            return JoinResult.RouteFull(route.toState(participants.size))
        }

        val stored = StoredParticipant(userId, usernameOf(userId), nextJoinedAt())
        participants += stored
        syncRouteCount(routeId, participants.size)
        return JoinResult.Joined(stored.toRecord(), route.toState(participants.size), created = true)
    }

    override suspend fun leave(routeId: Long, userId: Long): LeaveResult {
        val route = routeRepository.findActiveById(routeId) ?: return LeaveResult.RouteNotFound
        val participants = byRoute.getOrPut(routeId) { mutableListOf() }

        val removed = participants.removeAll { it.userId == userId }
        if (removed) syncRouteCount(routeId, participants.size)
        return LeaveResult.Left(route.toState(participants.size), removed)
    }

    /** Test helper: raw participant state, unaffected by API-level validation. */
    fun isParticipant(routeId: Long, userId: Long): Boolean =
        participantsOf(routeId).any { it.userId == userId }

    private fun participantsOf(routeId: Long): List<StoredParticipant> = byRoute[routeId].orEmpty()

    /**
     * Emulates the PostgreSQL triggers `walk_participants_count_ins/del`:
     * `routes.current_participants` is recomputed on every insert/delete.
     */
    private suspend fun syncRouteCount(routeId: Long, count: Int) {
        val route = routeRepository.findActiveById(routeId) ?: return
        if (route.currentParticipants != count) {
            routeRepository.update(route.copy(currentParticipants = count))
        }
    }

    private fun RouteRecord.toState(current: Int): RouteParticipantState =
        RouteParticipantState(routeId = id, currentParticipants = current, maxParticipants = maxParticipants)

    // Deterministic, strictly increasing timestamps keep the ordering assertions stable.
    private fun nextJoinedAt(): OffsetDateTime =
        OffsetDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC).plusSeconds(joinedCounter++)

    private fun StoredParticipant.toRecord(): ParticipantRecord =
        ParticipantRecord(userId = userId, userName = userName, joinedAt = joinedAt)

    private fun usernameOf(userId: Long): String = usernames[userId] ?: "user$userId"
}
