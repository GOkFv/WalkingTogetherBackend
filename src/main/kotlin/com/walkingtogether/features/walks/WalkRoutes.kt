package com.walkingtogether.features.walks

import com.walkingtogether.core.http.Pagination
import com.walkingtogether.core.http.intQuery
import com.walkingtogether.core.http.receiveJson
import com.walkingtogether.core.http.requirePathId
import com.walkingtogether.core.http.requireUserId
import com.walkingtogether.features.walks.models.CreateWalkRequest
import com.walkingtogether.features.walks.models.FinishWalkRequest
import com.walkingtogether.features.walks.models.TrackPointsBatchRequest
import com.walkingtogether.features.walks.models.UpdateWalkRequest
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.route

/**
 * `/api/v1/walks` endpoints. The caller (`configureRouting`) wraps them in
 * `authenticate("auth-jwt")`, so every handler has a [com.walkingtogether.core.http.requireUserId].
 */
fun Route.walkRoutes(walkService: WalkService) {
    route("/walks") {

        post {
            val userId = call.requireUserId()
            val request = call.receiveJson<CreateWalkRequest>()
            call.respond(HttpStatusCode.Created, walkService.create(userId, request))
        }

        get {
            val userId = call.requireUserId()
            val limit = call.intQuery("limit", Pagination.DEFAULT_LIMIT, 1, Pagination.MAX_LIMIT)
            val offset = call.intQuery("offset", 0, 0, Pagination.MAX_OFFSET)
            call.respond(walkService.history(userId, limit, offset))
        }

        patch("/{id}") {
            val userId = call.requireUserId()
            val id = call.requirePathId()
            val request = call.receiveJson<UpdateWalkRequest>()
            call.respond(walkService.updateTitle(userId, id, request))
        }

        delete("/{id}") {
            val userId = call.requireUserId()
            val id = call.requirePathId()
            walkService.delete(userId, id)
            call.respond(HttpStatusCode.NoContent)
        }

        get("/{id}/track-points") {
            val userId = call.requireUserId()
            val id = call.requirePathId()
            call.respond(walkService.trackPoints(userId, id))
        }

        get("/{id}/quality") {
            val userId = call.requireUserId()
            val id = call.requirePathId()
            call.respond(walkService.quality(userId, id))
        }

        get("/{id}/matched-track") {
            val userId = call.requireUserId()
            val id = call.requirePathId()
            call.respond(walkService.matchedTrack(userId, id))
        }

        patch("/{id}/finish") {
            val userId = call.requireUserId()
            val id = call.requirePathId()
            val request = call.receiveJson<FinishWalkRequest>()
            call.respond(walkService.finish(userId, id, request))
        }

        // Offline-friendly GPS upload: `track-points:batch` (colon is part of the literal path).
        post("/{id}/track-points:batch") {
            val userId = call.requireUserId()
            val id = call.requirePathId()
            val request = call.receiveJson<TrackPointsBatchRequest>()
            call.respond(walkService.addTrackPoints(userId, id, request))
        }
    }
}
