package com.walkingtogether.features.events

import com.walkingtogether.core.http.intQuery
import com.walkingtogether.core.http.receiveJson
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

/** User-created events: one-off and weekly, open to every authenticated user. */
fun Route.eventRoutes(eventService: EventService) {
    route("/events") {
        get {
            val limit = call.intQuery("limit", 50, 1, 100)
            call.respond(eventService.list(call.requireUserId(), limit))
        }
        post {
            val request = call.receiveJson<CreateEventRequest>()
            call.respond(HttpStatusCode.Created, eventService.create(call.requireUserId(), request))
        }
        get("/{id}") {
            val id = call.requirePathId()
            call.respond(eventService.get(call.requireUserId(), id))
        }
        post("/{id}/join") {
            val id = call.requirePathId()
            call.respond(eventService.join(call.requireUserId(), id))
        }
        post("/{id}/leave") {
            val id = call.requirePathId()
            call.respond(eventService.leave(call.requireUserId(), id))
        }
        delete("/{id}") {
            val id = call.requirePathId()
            eventService.cancel(call.requireUserId(), id)
            call.respond(HttpStatusCode.NoContent)
        }
    }
}
