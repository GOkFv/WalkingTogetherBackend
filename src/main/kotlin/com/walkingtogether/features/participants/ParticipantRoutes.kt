package com.walkingtogether.features.participants

import com.walkingtogether.core.http.requirePathId
import com.walkingtogether.core.http.requireUserId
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
fun Route.participantRoutes(participantService: ParticipantService) {
    route("/routes/{id}/join") {

        // Fresh join -> 201, repeated join -> 200 with the current state.
        post {
            val userId = call.requireUserId()
            val id = call.requirePathId()
            val outcome = participantService.join(userId, id)
            call.respond(
                if (outcome.created) HttpStatusCode.Created else HttpStatusCode.OK,
                outcome.response,
            )
        }

        delete {
            val userId = call.requireUserId()
            call.respond(participantService.leave(userId, call.requirePathId()))
        }
    }

    get("/routes/{id}/participants") {
        call.respond(participantService.participants(call.requirePathId()))
    }
}
