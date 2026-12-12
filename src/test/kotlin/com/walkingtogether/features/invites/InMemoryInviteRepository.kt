package com.walkingtogether.features.invites

import com.walkingtogether.features.participants.JoinResult
import com.walkingtogether.features.participants.ParticipantRepository
import com.walkingtogether.features.routes.RouteRepository
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * In-memory [InviteRepository] for unit and Ktor tests (no database required).
 *
 * Route existence/soft-delete state and participants come from the shared
 * repositories, so accept behaves like the PostgreSQL transaction: the same
 * `walk_participants` rows are used by the participants API.
 */
class InMemoryInviteRepository(
    private val routeRepository: RouteRepository,
    private val participantRepository: ParticipantRepository,
) : InviteRepository {

    private val byCode = linkedMapOf<String, InviteRecord>()
    private var nextId = 1L

    override suspend fun findActiveByRoute(routeId: Long, now: OffsetDateTime): InviteRecord? =
        byCode.values
            .filter { it.routeId == routeId && !it.isExpired(now) && !it.isExhausted }
            .maxByOrNull { it.id }

    override suspend fun create(invite: NewInviteRecord): InviteCreateResult {
        if (byCode.containsKey(invite.code)) return InviteCreateResult.CodeTaken

        val record = InviteRecord(
            id = nextId++,
            code = invite.code,
            routeId = invite.routeId,
            createdBy = invite.createdBy,
            expiresAt = invite.expiresAt,
            maxUses = invite.maxUses,
            uses = 0,
            createdAt = OffsetDateTime.now(ZoneOffset.UTC),
        )
        byCode[record.code] = record
        return InviteCreateResult.Created(record)
    }

    override suspend fun findDetails(code: String): InviteDetails? {
        val invite = byCode[code] ?: return null
        val route = routeRepository.findActiveById(invite.routeId) ?: return null
        return InviteDetails(invite, route)
    }

    override suspend fun accept(
        code: String,
        userId: Long,
        now: OffsetDateTime,
    ): AcceptInviteResult {
        val invite = byCode[code] ?: return AcceptInviteResult.NotFound
        if (routeRepository.findActiveById(invite.routeId) == null) {
            return AcceptInviteResult.NotFound
        }

        // Idempotent first: an existing participant never consumes another use.
        val existing = participantRepository.listParticipants(invite.routeId)
            .firstOrNull { it.userId == userId }
        if (existing != null) {
            val state = participantRepository.findRouteState(invite.routeId)
                ?: return AcceptInviteResult.NotFound
            return AcceptInviteResult.Accepted(invite, state, existing, created = false)
        }

        if (invite.isExpired(now)) return AcceptInviteResult.Expired
        if (invite.isExhausted) return AcceptInviteResult.Exhausted

        return when (val join = participantRepository.join(invite.routeId, userId)) {
            is JoinResult.Joined -> {
                if (!join.created) {
                    AcceptInviteResult.Accepted(invite, join.state, join.participant, created = false)
                } else {
                    val updated = invite.copy(uses = invite.uses + 1)
                    byCode[code] = updated
                    AcceptInviteResult.Accepted(updated, join.state, join.participant, created = true)
                }
            }

            is JoinResult.RouteFull -> AcceptInviteResult.RouteFull(join.state)
            JoinResult.RouteNotFound -> AcceptInviteResult.NotFound
        }
    }

    // -----------------------------------------------------------------------
    // Test helpers
    // -----------------------------------------------------------------------

    /** Test helper: forces the code into the past without going through the API. */
    fun forceExpire(code: String, at: OffsetDateTime = OffsetDateTime.now(ZoneOffset.UTC).minusHours(1)) {
        byCode[code]?.let { byCode[code] = it.copy(expiresAt = at) }
    }

    /** Test helper: persisted invites (idempotent create must not add rows). */
    fun storedInvites(): List<InviteRecord> = byCode.values.toList()
}
