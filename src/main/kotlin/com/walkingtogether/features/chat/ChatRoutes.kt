package com.walkingtogether.features.chat

import com.walkingtogether.core.http.intQuery
import com.walkingtogether.core.http.longQuery
import com.walkingtogether.core.http.receiveJson
import com.walkingtogether.core.http.requirePathId
import com.walkingtogether.core.http.requireUserId
import com.walkingtogether.features.chat.models.ChatSocketEvent
import com.walkingtogether.features.chat.models.MarkRouteReadRequest
import com.walkingtogether.features.chat.models.SendChatMessageRequest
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
 * Route chat endpoints nested under `/api/v1/routes/{id}/messages`. The caller
 * (`configureRouting`) wraps them in `authenticate("auth-jwt")`, so every handler
 * has a [com.walkingtogether.core.http.requireUserId].
 */
fun Route.chatRoutes(
    chatService: ChatService,
    chatHub: ChatHub,
    chatPushNotifier: ChatPushNotifier,
) {
    // Unread counters across all routes of the current user (JWT only).
    get("/chat/unread") {
        val userId = call.requireUserId()
        call.respond(chatService.unread(userId))
    }

    // Idempotent read marker for one route; the stored cursor never decreases.
    post("/routes/{id}/read") {
        val userId = call.requireUserId()
        val routeId = call.requirePathId()
        val request = call.receiveJson<MarkRouteReadRequest>()
        call.respond(HttpStatusCode.OK, chatService.markRead(userId, routeId, request))
    }

    route("/routes/{id}/messages") {

        // `afterId` is the polling cursor (exclusive); ids are ascending, so clients
        // simply pass the last id they have already displayed.
        get {
            val userId = call.requireUserId()
            val routeId = call.requirePathId()
            val afterId = call.longQuery("afterId", min = 0)
            val limit = call.intQuery(
                "limit",
                ChatService.DEFAULT_LIMIT,
                1,
                ChatService.MAX_LIMIT,
            )
            call.respond(chatService.list(userId, routeId, afterId, limit))
        }

        // Fresh message -> 201; idempotent clientId replay -> 200 with the same message.
        post {
            val userId = call.requireUserId()
            val routeId = call.requirePathId()
            val request = call.receiveJson<SendChatMessageRequest>()
            val outcome = chatService.send(userId, routeId, request)
            // Only a freshly stored message is fanned out: an idempotent clientId
            // replay would otherwise produce a duplicate event for the same id.
            if (outcome.created) {
                // Fire-and-forget: route + user sessions are notified in the hub's
                // own scope, so a slow socket can never delay (or fail) this 201.
                chatHub.dispatch(routeId, ChatSocketEvent.NewMessage(outcome.message))

                // Same best-effort, off-request push to the other route members'
                // devices (RuStore). Skipped for an idempotent replay below and
                // never sent for deletes; failures are logged inside the notifier.
                chatPushNotifier.dispatch(
                    routeId = routeId,
                    senderId = userId,
                    senderName = outcome.message.senderName,
                    message = outcome.message.message,
                )
            }
            call.respond(
                if (outcome.created) HttpStatusCode.Created else HttpStatusCode.OK,
                outcome.message,
            )
        }

        // Soft delete by the sender or the route owner.
        delete("/{messageId}") {
            val userId = call.requireUserId()
            val routeId = call.requirePathId()
            val messageId = call.requirePathId("messageId")
            chatService.delete(userId, routeId, messageId)
            chatHub.dispatch(routeId, ChatSocketEvent.MessageDeleted(routeId, messageId))
            call.respond(HttpStatusCode.NoContent)
        }
    }
}
