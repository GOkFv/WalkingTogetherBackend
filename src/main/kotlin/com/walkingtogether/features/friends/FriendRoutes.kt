package com.walkingtogether.features.friends

import com.walkingtogether.core.http.receiveJson
import com.walkingtogether.core.http.requirePathId
import com.walkingtogether.core.http.requireUserId
import com.walkingtogether.features.profile.ProfileService
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route

/** Friends, friend requests and the safe public profile of an accepted friend. */
fun Route.friendRoutes(friendService: FriendService, profileService: ProfileService) {
    route("/friends") {
        get {
            call.respond(friendService.overview(call.requireUserId()))
        }
        post("/requests") {
            val request = call.receiveJson<AddFriendRequest>()
            call.respond(friendService.sendRequest(call.requireUserId(), request.code))
        }
        post("/requests/{id}/accept") {
            val id = call.requirePathId()
            call.respond(friendService.acceptRequest(call.requireUserId(), id))
        }
        post("/requests/{id}/decline") {
            val id = call.requirePathId()
            call.respond(friendService.declineRequest(call.requireUserId(), id))
        }
        delete("/{id}") {
            val id = call.requirePathId()
            call.respond(friendService.removeFriend(call.requireUserId(), id))
        }
    }

    route("/users/{id}") {
        get("/profile") {
            val targetId = call.requirePathId()
            call.respond(friendService.publicProfile(call.requireUserId(), targetId))
        }
        get("/avatar") {
            val viewerId = call.requireUserId()
            val targetId = call.requirePathId()
            if (!friendService.canViewAvatar(viewerId, targetId)) {
                call.respond(HttpStatusCode.NotFound)
                return@get
            }
            val avatar = profileService.getAvatar(targetId)
            if (avatar == null) {
                call.respond(HttpStatusCode.NotFound)
            } else {
                call.respondBytes(avatar.data, ContentType.parse(avatar.mimeType))
            }
        }
    }
}
