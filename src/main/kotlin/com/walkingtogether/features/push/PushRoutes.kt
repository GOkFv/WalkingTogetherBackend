package com.walkingtogether.features.push

import com.walkingtogether.core.http.receiveJson
import com.walkingtogether.core.http.requireUserId
import com.walkingtogether.features.push.models.PushTokenRegisterResponse
import com.walkingtogether.features.push.models.RegisterPushTokenRequest
import com.walkingtogether.features.push.models.RemovePushTokenRequest
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route

/**
 * `/api/v1/push/tokens` endpoints. The caller (`configureRouting`) wraps them in
 * `authenticate("auth-jwt")`, so every handler has a
 * [com.walkingtogether.core.http.requireUserId].
 *
 * * `POST`   `{token, platform?}` -> `201` new / `200` updated or reassigned, `{ok:true}`
 * * `DELETE` `{token}` -> `204` (idempotent; only the caller's own token is removed)
 * * `GET`    -> `{count, items}` with the caller's own tokens only
 */
fun Route.pushRoutes(pushTokenService: PushTokenService) {
    route("/push/tokens") {

        post {
            val userId = call.requireUserId()
            val request = call.receiveJson<RegisterPushTokenRequest>()
            val created = pushTokenService.register(userId, request)
            call.respond(
                if (created) HttpStatusCode.Created else HttpStatusCode.OK,
                PushTokenRegisterResponse(ok = true),
            )
        }

        // Token travels in the body (never in the URL/query, so it is not logged).
        delete {
            val userId = call.requireUserId()
            val request = call.receiveJson<RemovePushTokenRequest>()
            pushTokenService.remove(userId, request)
            call.respond(HttpStatusCode.NoContent)
        }

        get {
            val userId = call.requireUserId()
            call.respond(pushTokenService.list(userId))
        }
    }
}
