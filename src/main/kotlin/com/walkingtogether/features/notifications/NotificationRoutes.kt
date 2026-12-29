package com.walkingtogether.features.notifications

import com.walkingtogether.core.http.intQuery
import com.walkingtogether.core.http.longQuery
import com.walkingtogether.core.http.receiveJson
import com.walkingtogether.core.http.requireUserId
import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route

/**
 * Server notification inbox endpoints. The caller (`configureRouting`) wraps
 * them in `authenticate("auth-jwt")`.
 *
 * `GET /notifications?afterId=0&limit=100`
 *  - `afterId` absent/0: latest `limit` rows, returned ascending by id.
 *  - `afterId > 0`: rows with `id > afterId`, ascending (polling cursor).
 * `POST /notifications/read` with `{"ids":[1,2,3]}` marks only the current
 * user's rows read; an empty list marks nothing.
 */
fun Route.notificationRoutes(service: ServerNotificationService) {
    route("/notifications") {
        get {
            val userId = call.requireUserId()
            val afterId = call.longQuery("afterId", min = 0)
            val limit = call.intQuery(
                "limit",
                ServerNotificationService.DEFAULT_LIMIT,
                1,
                ServerNotificationService.MAX_LIMIT,
            )
            call.respond(service.list(userId, afterId, limit))
        }
        post("/read") {
            val userId = call.requireUserId()
            val request = call.receiveJson<MarkNotificationsReadRequest>()
            call.respond(service.markRead(userId, request.ids))
        }
    }
}
