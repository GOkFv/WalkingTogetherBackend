package com.walkingtogether.features.safety

import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.core.http.receiveJson
import com.walkingtogether.core.http.requireUserId
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

/** `/api/v1/blocks` и `/api/v1/reports` (за JWT, вызывается из configureRouting). */
fun Route.safetyRoutes(safetyService: SafetyService) {
    route("/blocks") {
        get {
            call.respond(safetyService.blockedUserIds(call.requireUserId()))
        }
        put("/{userId}") {
            val blockedId = call.parameters["userId"]?.toLongOrNull()
                ?: throw ValidationException("userId must be a number")
            safetyService.block(call.requireUserId(), blockedId)
            call.respond(HttpStatusCode.NoContent)
        }
        delete("/{userId}") {
            val blockedId = call.parameters["userId"]?.toLongOrNull()
                ?: throw ValidationException("userId must be a number")
            safetyService.unblock(call.requireUserId(), blockedId)
            call.respond(HttpStatusCode.NoContent)
        }
    }

    route("/reports") {
        post {
            val request = call.receiveJson<ReportRequest>()
            call.respond(HttpStatusCode.Created, safetyService.report(call.requireUserId(), request))
        }
    }
}
