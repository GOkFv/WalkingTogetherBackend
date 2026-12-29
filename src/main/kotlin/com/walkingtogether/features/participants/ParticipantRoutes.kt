package com.walkingtogether.features.participants

import com.walkingtogether.core.http.requirePathId
import com.walkingtogether.core.http.requireUserId
import com.walkingtogether.features.notifications.NotificationType
import com.walkingtogether.features.push.ChatPushNotifier
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route

/**
 * Participant endpoints nested under `/api/v1/routes/{id}`. The caller
 * (`configureRouting`) wraps them in `authenticate("auth-jwt")`, so every handler
 * has a [com.walkingtogether.core.http.requireUserId].
 */
fun Route.participantRoutes(
    participantService: ParticipantService,
    chatPushNotifier: ChatPushNotifier? = null,
) {
    route("/routes/{id}/join") {

        // Fresh join -> 201, repeated join -> 200 with the current state.
        post {
            val userId = call.requireUserId()
            val id = call.requirePathId()
            val outcome = participantService.join(userId, id)
            if (outcome.created) {
                chatPushNotifier?.dispatchRouteEvent(
                    routeId = id,
                    actorId = userId,
                    title = "Новый участник",
                    body = "${outcome.response.userName} присоединился к маршруту",
                    type = NotificationType.USER_JOINED,
                    actorName = outcome.response.userName,
                )
            }
            call.respond(
                if (outcome.created) HttpStatusCode.Created else HttpStatusCode.OK,
                outcome.response,
            )
        }

        delete {
            val userId = call.requireUserId()
            val id = call.requirePathId()
            val member = participantService.participants(id).items.firstOrNull { it.userId == userId }
            val response = participantService.leave(userId, id)
            if (member != null) {
                chatPushNotifier?.dispatchRouteEvent(
                    routeId = id,
                    actorId = userId,
                    title = "Участник вышел",
                    body = "${member.userName} покинул маршрут",
                    type = NotificationType.USER_LEFT,
                    actorName = member.userName,
                )
            }
            call.respond(response)
        }
    }

    get("/routes/{id}/participants") {
        call.respond(participantService.participants(call.requirePathId()))
    }
}
