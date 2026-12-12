package com.walkingtogether.features.participants

import com.walkingtogether.core.http.ConflictException
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.features.participants.models.JoinRouteResponse
import com.walkingtogether.features.participants.models.LeaveRouteResponse
import com.walkingtogether.features.participants.models.RouteParticipantDto
import com.walkingtogether.features.participants.models.RouteParticipantsResponse
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Join result plus the HTTP distinction: a fresh join is `201`, a repeated one is `200`. */
data class JoinRouteOutcome(
    val created: Boolean,
    val response: JoinRouteResponse,
)

/**
 * Route participants business logic. All blocking work (JDBC) runs on an IO
 * dispatcher so Ktor handlers never block an event-loop thread.
 */
class ParticipantService(
    private val repository: ParticipantRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    /** Idempotent: joining twice never creates a duplicate and returns the current state. */
    suspend fun join(userId: Long, routeId: Long): JoinRouteOutcome = withContext(ioDispatcher) {
        when (val result = repository.join(routeId, userId)) {
            is JoinResult.Joined -> JoinRouteOutcome(
                created = result.created,
                response = JoinRouteResponse(
                    routeId = routeId,
                    userId = result.participant.userId,
                    userName = result.participant.userName,
                    joinedAt = result.participant.joinedAt.toString(),
                    currentParticipants = result.state.currentParticipants,
                    maxParticipants = result.state.maxParticipants,
                ),
            )

            is JoinResult.RouteFull -> throw ConflictException(
                "Route is full: maximum ${result.state.maxParticipants} participants",
                "route_full",
            )

            JoinResult.RouteNotFound -> throw notFound()
        }
    }

    /** Idempotent: leaving a route the user has not joined is a no-op `200`. */
    suspend fun leave(userId: Long, routeId: Long): LeaveRouteResponse = withContext(ioDispatcher) {
        when (val result = repository.leave(routeId, userId)) {
            is LeaveResult.Left -> LeaveRouteResponse(
                routeId = routeId,
                userId = userId,
                currentParticipants = result.state.currentParticipants,
                maxParticipants = result.state.maxParticipants,
            )

            LeaveResult.RouteNotFound -> throw notFound()
        }
    }

    suspend fun participants(routeId: Long): RouteParticipantsResponse = withContext(ioDispatcher) {
        val state = repository.findRouteState(routeId) ?: throw notFound()
        val items = repository.listParticipants(routeId)
        RouteParticipantsResponse(
            items = items.map { RouteParticipantDto(it.userId, it.userName, it.joinedAt.toString()) },
            total = items.size.toLong(),
            currentParticipants = state.currentParticipants,
            maxParticipants = state.maxParticipants,
        )
    }

    private fun notFound() = NotFoundException("Route not found")
}
