package com.walkingtogether.features.invites

import com.walkingtogether.core.http.ConflictException
import com.walkingtogether.core.http.ForbiddenException
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.features.invites.models.AcceptInviteResponse
import com.walkingtogether.features.invites.models.CreateInviteRequest
import com.walkingtogether.features.invites.models.InviteDto
import com.walkingtogether.features.invites.models.InvitePreviewResponse
import com.walkingtogether.features.routes.RouteRepository
import com.walkingtogether.features.routes.toDto
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** Create result plus the HTTP distinction: a fresh invite is `201`, an existing one is `200`. */
data class CreateInviteOutcome(
    val created: Boolean,
    val invite: InviteDto,
)

/** Accept result plus the HTTP distinction: a fresh join is `201`, a repeated one is `200`. */
data class AcceptInviteOutcome(
    val created: Boolean,
    val response: AcceptInviteResponse,
)

/**
 * Invites business logic. Validation is pure; all blocking work (JDBC) runs on
 * an IO dispatcher so Ktor handlers never block an event-loop thread.
 */
class InviteService(
    private val routeRepository: RouteRepository,
    private val inviteRepository: InviteRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> OffsetDateTime = { OffsetDateTime.now(ZoneOffset.UTC) },
    private val codeGenerator: () -> String = { InviteCodeGenerator.generate() },
) {

    /**
     * Creates an invite for the caller's own route. Idempotent per route: when an
     * active (not expired, not exhausted) code already exists it is returned as is,
     * so repeated taps never invalidate a code the owner already shared.
     */
    suspend fun create(
        userId: Long,
        routeId: Long,
        request: CreateInviteRequest,
    ): CreateInviteOutcome = withContext(ioDispatcher) {
        val params = InviteValidation.validateCreate(request)

        val route = routeRepository.findActiveById(routeId) ?: throw notFound()
        if (route.creatorId != userId) {
            throw ForbiddenException("Only the route creator can create invites")
        }

        val now = clock()
        inviteRepository.findActiveByRoute(routeId, now)?.let { active ->
            return@withContext CreateInviteOutcome(created = false, invite = active.toDto())
        }

        val expiresAt = now.plusHours(params.expiresInHours.toLong())
        repeat(CODE_GENERATION_ATTEMPTS) {
            val candidate = NewInviteRecord(
                routeId = routeId,
                createdBy = userId,
                code = codeGenerator(),
                expiresAt = expiresAt,
                maxUses = params.maxUses,
            )
            when (val result = inviteRepository.create(candidate)) {
                is InviteCreateResult.Created ->
                    return@withContext CreateInviteOutcome(created = true, invite = result.invite.toDto())

                InviteCreateResult.CodeTaken -> Unit // collision: try the next code
            }
        }

        throw ConflictException("Could not allocate a unique invite code", "invite_code_conflict")
    }

    /** Public preview; missing, expired, exhausted or soft-deleted routes are all `404`. */
    suspend fun preview(rawCode: String?): InvitePreviewResponse = withContext(ioDispatcher) {
        val invite = activeInvite(rawCode) ?: throw notFound()
        invite.toPreview()
    }

    /** Idempotent: a repeated accept by a participant returns `200` without consuming a use. */
    suspend fun accept(userId: Long, rawCode: String?): AcceptInviteOutcome =
        withContext(ioDispatcher) {
            val code = InviteValidation.normalizeCode(rawCode) ?: throw notFound()
            when (val result = inviteRepository.accept(code, userId, clock())) {
                is AcceptInviteResult.Accepted -> AcceptInviteOutcome(
                    created = result.created,
                    response = AcceptInviteResponse(
                        code = result.invite.code,
                        routeId = result.invite.routeId,
                        userId = result.participant.userId,
                        userName = result.participant.userName,
                        joinedAt = result.participant.joinedAt.toString(),
                        uses = result.invite.uses,
                        maxUses = result.invite.maxUses,
                        currentParticipants = result.state.currentParticipants,
                        maxParticipants = result.state.maxParticipants,
                        alreadyParticipant = !result.created,
                    ),
                )

                AcceptInviteResult.NotFound -> throw notFound()
                AcceptInviteResult.Expired -> throw ConflictException(
                    "Invite has expired",
                    "invite_expired",
                )

                AcceptInviteResult.Exhausted -> throw ConflictException(
                    "Invite has reached its maximum number of uses",
                    "invite_exhausted",
                )

                is AcceptInviteResult.RouteFull -> throw ConflictException(
                    "Route is full: maximum ${result.state.maxParticipants} participants",
                    "route_full",
                )
            }
        }

    private suspend fun activeInvite(rawCode: String?): InviteDetails? {
        val code = InviteValidation.normalizeCode(rawCode) ?: return null
        val now = clock()
        val details = inviteRepository.findDetails(code) ?: return null
        if (details.invite.isExpired(now) || details.invite.isExhausted) return null
        return details
    }

    private fun notFound() = NotFoundException("Invite not found")

    private companion object {
        /** Retries for the (extremely unlikely) `invites.code` unique collision. */
        const val CODE_GENERATION_ATTEMPTS = 10
    }
}

// ---------------------------------------------------------------------------
// Domain record -> API DTO mapping
// ---------------------------------------------------------------------------

internal fun InviteRecord.toDto(): InviteDto = InviteDto(
    code = code,
    routeId = routeId,
    expiresAt = expiresAt?.toString(),
    maxUses = maxUses,
    uses = uses,
)

internal fun InviteDetails.toPreview(): InvitePreviewResponse = InvitePreviewResponse(
    code = invite.code,
    routeId = invite.routeId,
    routeTitle = route.title,
    creatorName = route.creatorName,
    expiresAt = invite.expiresAt?.toString(),
    maxUses = invite.maxUses,
    uses = invite.uses,
    route = route.toDto(),
)
