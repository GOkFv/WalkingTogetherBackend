package com.walkingtogether.features.invites

import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.core.http.requirePathId
import com.walkingtogether.core.http.requireUserId
import com.walkingtogether.features.invites.models.CreateInviteRequest
import com.walkingtogether.features.notifications.NotificationType
import com.walkingtogether.features.push.ChatPushNotifier
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Invite endpoints: owner-side creation under a route, public preview and accept
 * by code. The caller (`configureRouting`) wraps them in `authenticate("auth-jwt")`,
 * so every handler has a [com.walkingtogether.core.http.requireUserId].
 */
fun Route.inviteRoutes(inviteService: InviteService, chatPushNotifier: ChatPushNotifier? = null) {

    // Fresh invite -> 201, existing active invite -> 200 (idempotent).
    post("/routes/{id}/invites") {
        val userId = call.requireUserId()
        val routeId = call.requirePathId()
        val request = call.receiveInviteRequest()
        val outcome = inviteService.create(userId, routeId, request)
        call.respond(
            if (outcome.created) HttpStatusCode.Created else HttpStatusCode.OK,
            outcome.invite,
        )
    }

    get("/invites/{code}") {
        call.respond(inviteService.preview(call.parameters["code"]))
    }

    // Fresh accept -> 201, already a participant -> 200.
    post("/invites/{code}/accept") {
        val userId = call.requireUserId()
        val outcome = inviteService.accept(userId, call.parameters["code"])
        if (outcome.created) {
            chatPushNotifier?.dispatchRouteEvent(
                routeId = outcome.response.routeId,
                actorId = userId,
                title = "Новый участник",
                body = "${outcome.response.userName} присоединился по приглашению",
                type = NotificationType.USER_JOINED,
                actorName = outcome.response.userName,
            )
        }
        call.respond(
            if (outcome.created) HttpStatusCode.Created else HttpStatusCode.OK,
            outcome.response,
        )
    }
}

/**
 * All `CreateInviteRequest` fields are optional, so an omitted/blank body means
 * "use defaults"; any non-blank body must still be valid JSON (otherwise 400).
 */
private suspend fun ApplicationCall.receiveInviteRequest(): CreateInviteRequest {
    val body = receiveText().trim()
    if (body.isEmpty()) return CreateInviteRequest()

    return try {
        Json { ignoreUnknownKeys = true }.decodeFromString<CreateInviteRequest>(body)
    } catch (_: SerializationException) {
        throw ValidationException("Malformed or invalid JSON body")
    }
}
