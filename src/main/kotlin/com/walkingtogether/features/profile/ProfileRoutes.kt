package com.walkingtogether.features.profile

import com.walkingtogether.core.http.receiveJson
import com.walkingtogether.core.http.requireUserId
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.route

/** Authenticated owner profile: `GET /api/v1/profile`, `PUT /api/v1/profile`. */
fun Route.profileRoutes(profileService: ProfileService) {
    route("/profile") {
        get {
            call.respond(profileService.getProfile(call.requireUserId()))
        }

        put {
            val request = call.receiveJson<UpdateProfileRequest>()
            call.respond(profileService.updateProfile(call.requireUserId(), request))
        }

        get("/avatar") {
            val avatar = profileService.getAvatar(call.requireUserId())
            if (avatar == null) {
                call.respond(HttpStatusCode.NotFound)
            } else {
                call.respondBytes(avatar.data, ContentType.parse(avatar.mimeType))
            }
        }

        put("/avatar") {
            val request = call.receiveJson<UpdateAvatarRequest>()
            call.respond(profileService.updateAvatar(call.requireUserId(), request))
        }
    }
}
