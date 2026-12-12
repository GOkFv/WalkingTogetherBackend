package com.walkingtogether.features.invites

import com.walkingtogether.core.database.isForeignKeyViolation
import com.walkingtogether.core.database.isUniqueViolation
import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.invites.table.InvitesTable
import com.walkingtogether.features.participants.ParticipantRecord
import com.walkingtogether.features.participants.RouteParticipantState
import com.walkingtogether.features.participants.table.WalkParticipantsTable
import com.walkingtogether.features.routes.ExposedRouteRepository
import com.walkingtogether.features.routes.RouteRecord
import com.walkingtogether.features.routes.RouteRepository
import com.walkingtogether.features.routes.table.RoutesTable
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.exceptions.ExposedSQLException
import org.jetbrains.exposed.sql.Op
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.insertIgnore
import org.jetbrains.exposed.sql.or
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.time.OffsetDateTime
import java.time.ZoneOffset

// ---------------------------------------------------------------------------
// Internal domain records (not serializable: API shapes live in models/)
// ---------------------------------------------------------------------------

data class InviteRecord(
    val id: Long,
    val code: String,
    val routeId: Long,
    val createdBy: Long,
    val expiresAt: OffsetDateTime?,
    val maxUses: Int,
    val uses: Int,
    val createdAt: OffsetDateTime,
) {
    /** An invite without `expires_at` never expires. */
    fun isExpired(now: OffsetDateTime): Boolean =
        expiresAt?.let { !it.isAfter(now) } ?: false

    val isExhausted: Boolean get() = uses >= maxUses
}

/** Invite plus its (non-deleted) route, used by the preview and accept flows. */
data class InviteDetails(
    val invite: InviteRecord,
    val route: RouteRecord,
)

/** Validated invite about to be persisted. */
data class NewInviteRecord(
    val routeId: Long,
    val createdBy: Long,
    val code: String,
    val expiresAt: OffsetDateTime,
    val maxUses: Int,
)

/** Outcome of [InviteRepository.create]. */
sealed interface InviteCreateResult {

    data class Created(val invite: InviteRecord) : InviteCreateResult

    /** `invites.code` is globally unique: the caller must retry with a new code. */
    data object CodeTaken : InviteCreateResult
}

/** Outcome of [InviteRepository.accept]. */
sealed interface AcceptInviteResult {

    /** [created] is `false` when the user was already a participant (idempotent accept). */
    data class Accepted(
        val invite: InviteRecord,
        val state: RouteParticipantState,
        val participant: ParticipantRecord,
        val created: Boolean,
    ) : AcceptInviteResult

    data object NotFound : AcceptInviteResult

    data object Expired : AcceptInviteResult

    data object Exhausted : AcceptInviteResult

    data class RouteFull(val state: RouteParticipantState) : AcceptInviteResult
}

/**
 * Persistence boundary for invites. Implementations may perform blocking JDBC
 * calls: callers (see [InviteService]) run them on an IO dispatcher.
 *
 * Only invites of non-deleted routes are visible.
 */
interface InviteRepository {

    /** Newest invite for [routeId] that is neither expired nor exhausted; `null` if none. */
    suspend fun findActiveByRoute(routeId: Long, now: OffsetDateTime): InviteRecord?

    suspend fun create(invite: NewInviteRecord): InviteCreateResult

    /** Invite by code joined with its active route; `null` when either is missing. */
    suspend fun findDetails(code: String): InviteDetails?

    /** Atomically checks the invite and adds the user to `walk_participants`. */
    suspend fun accept(code: String, userId: Long, now: OffsetDateTime): AcceptInviteResult
}

class ExposedInviteRepository(
    private val routes: RouteRepository = ExposedRouteRepository(),
) : InviteRepository {

    override suspend fun findActiveByRoute(routeId: Long, now: OffsetDateTime): InviteRecord? = transaction {
        InvitesTable.selectAll()
            .where {
                (InvitesTable.routeId eq EntityID(routeId, RoutesTable)) and
                    (InvitesTable.expiresAt.isNull() or (InvitesTable.expiresAt greater now)) and
                    (InvitesTable.uses less InvitesTable.maxUses)
            }
            .orderBy(InvitesTable.createdAt to SortOrder.DESC, InvitesTable.id to SortOrder.DESC)
            .limit(1)
            .singleOrNull()
            ?.toRecord()
    }

    override suspend fun create(invite: NewInviteRecord): InviteCreateResult = transaction {
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        try {
            val id = InvitesTable.insertAndGetId {
                it[code] = invite.code
                it[routeId] = EntityID(invite.routeId, RoutesTable)
                it[createdBy] = EntityID(invite.createdBy, Users)
                it[expiresAt] = invite.expiresAt
                it[maxUses] = invite.maxUses
                it[uses] = 0
                it[createdAt] = now
            }.value

            InviteCreateResult.Created(
                InviteRecord(
                    id = id,
                    code = invite.code,
                    routeId = invite.routeId,
                    createdBy = invite.createdBy,
                    expiresAt = invite.expiresAt,
                    maxUses = invite.maxUses,
                    uses = 0,
                    createdAt = now,
                ),
            )
        } catch (e: ExposedSQLException) {
            if (e.isUniqueViolation()) InviteCreateResult.CodeTaken else throw e
        }
    }

    override suspend fun findDetails(code: String): InviteDetails? {
        val invite = transaction { findInvite(code) } ?: return null
        val route = routes.findActiveById(invite.routeId) ?: return null
        return InviteDetails(invite, route)
    }

    override suspend fun accept(code: String, userId: Long, now: OffsetDateTime): AcceptInviteResult =
        transaction {
            // Lock the invite row first: concurrent accepts then serialize on `uses`.
            val invite = findInvite(code, lock = true) ?: return@transaction AcceptInviteResult.NotFound
            val route = routeState(invite.routeId, lock = true)
                ?: return@transaction AcceptInviteResult.NotFound

            // Checked before expiry/exhaustion so a repeated accept by an existing
            // participant stays an idempotent 200 (and never consumes another use).
            val existing = findParticipant(invite.routeId, userId)
            if (existing != null) {
                return@transaction AcceptInviteResult.Accepted(
                    invite = invite,
                    state = route,
                    participant = existing,
                    created = false,
                )
            }

            if (invite.isExpired(now)) return@transaction AcceptInviteResult.Expired
            if (invite.isExhausted) return@transaction AcceptInviteResult.Exhausted
            if (route.currentParticipants >= route.maxParticipants) {
                return@transaction AcceptInviteResult.RouteFull(route)
            }

            val inserted = try {
                WalkParticipantsTable.insertIgnore {
                    it[WalkParticipantsTable.routeId] = EntityID(invite.routeId, RoutesTable)
                    it[WalkParticipantsTable.userId] = EntityID(userId, Users)
                    it[WalkParticipantsTable.joinedAt] = now
                    it[WalkParticipantsTable.createdAt] = now
                    it[WalkParticipantsTable.updatedAt] = now
                }.insertedCount > 0
            } catch (e: ExposedSQLException) {
                when {
                    e.isForeignKeyViolation() -> return@transaction AcceptInviteResult.NotFound
                    // Lost a race against a concurrent accept of the same user: idempotent.
                    e.isUniqueViolation() -> false
                    else -> throw e
                }
            }

            // Re-read after the insert: the trigger has already recomputed
            // `routes.current_participants`.
            val participant = findParticipant(invite.routeId, userId)
                ?: return@transaction AcceptInviteResult.NotFound
            val state = routeState(invite.routeId) ?: route

            if (!inserted) {
                return@transaction AcceptInviteResult.Accepted(
                    invite = invite,
                    state = state,
                    participant = participant,
                    created = false,
                )
            }

            val updatedUses = invite.uses + 1
            InvitesTable.update({ InvitesTable.id eq invite.id }) {
                it[uses] = updatedUses
            }
            AcceptInviteResult.Accepted(
                invite = invite.copy(uses = updatedUses),
                state = state,
                participant = participant,
                created = true,
            )
        }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private fun findInvite(code: String, lock: Boolean = false): InviteRecord? {
        val query = InvitesTable.selectAll()
            .where { InvitesTable.code eq code }
            .limit(1)
        return (if (lock) query.forUpdate() else query).singleOrNull()?.toRecord()
    }

    private fun routeState(routeId: Long, lock: Boolean = false): RouteParticipantState? {
        val query = RoutesTable
            .select(RoutesTable.currentParticipants, RoutesTable.maxParticipants)
            .where {
                (RoutesTable.id eq EntityID(routeId, RoutesTable)) and
                    RoutesTable.deletedAt.isNull()
            }
            .limit(1)
        val row = (if (lock) query.forUpdate() else query).singleOrNull() ?: return null

        return RouteParticipantState(
            routeId = routeId,
            currentParticipants = row[RoutesTable.currentParticipants],
            maxParticipants = row[RoutesTable.maxParticipants],
        )
    }

    private fun findParticipant(routeId: Long, userId: Long): ParticipantRecord? =
        (WalkParticipantsTable innerJoin Users)
            .selectAll()
            .where { participantPredicate(routeId, userId) }
            .limit(1)
            .singleOrNull()
            ?.let { row ->
                ParticipantRecord(
                    userId = row[WalkParticipantsTable.userId].value,
                    userName = row[Users.username],
                    joinedAt = row[WalkParticipantsTable.joinedAt],
                )
            }

    private fun participantPredicate(routeId: Long, userId: Long): Op<Boolean> = Op.build {
        (WalkParticipantsTable.routeId eq EntityID(routeId, RoutesTable)) and
            (WalkParticipantsTable.userId eq EntityID(userId, Users))
    }

    private fun ResultRow.toRecord(): InviteRecord = InviteRecord(
        id = this[InvitesTable.id].value,
        code = this[InvitesTable.code],
        routeId = this[InvitesTable.routeId].value,
        createdBy = this[InvitesTable.createdBy].value,
        expiresAt = this[InvitesTable.expiresAt],
        maxUses = this[InvitesTable.maxUses],
        uses = this[InvitesTable.uses],
        createdAt = this[InvitesTable.createdAt],
    )
}
