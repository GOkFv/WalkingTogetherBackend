package com.walkingtogether.features.profile

import com.walkingtogether.core.http.receiveJson
import com.walkingtogether.core.http.requirePathId
import com.walkingtogether.core.http.requireUserId
import com.walkingtogether.features.auth.AuthService
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.delete
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

/** Authenticated owner profile: `GET /api/v1/profile`, `PUT /api/v1/profile`. */
fun Route.profileRoutes(
    profileService: ProfileService,
    emailService: EmailVerificationService,
    authService: AuthService,
    statsService: ProfileStatsService = ProfileStatsService(),
) {
    route("/profile") {
        get("/stats") {
            call.respond(statsService.getStats(call.requireUserId()))
        }

        get {
            call.respond(profileService.getProfile(call.requireUserId()))
        }

        put {
            val request = call.receiveJson<UpdateProfileRequest>()
            call.respond(profileService.updateProfile(call.requireUserId(), request))
        }

        delete("/account") {
            val request = call.receiveJson<DeleteAccountRequest>()
            authService.deleteAccount(call.requireUserId(), request.password)
            call.respond(HttpStatusCode.NoContent)
        }

        put("/status") {
            val request = call.receiveJson<UpdateStatusRequest>()
            call.respond(profileService.updateStatus(call.requireUserId(), request))
        }

        put("/region") {
            val request = call.receiveJson<UpdateRegionRequest>()
            call.respond(profileService.updateRegion(call.requireUserId(), request.regionId))
        }

        route("/saved-places") {
            get {
                call.respond(profileService.savedPlaceIds(call.requireUserId()))
            }
            put("/{placeId}") {
                val placeId = call.parameters["placeId"].orEmpty()
                call.respond(profileService.addSavedPlace(call.requireUserId(), placeId))
            }
            delete("/{placeId}") {
                val placeId = call.parameters["placeId"].orEmpty()
                call.respond(profileService.removeSavedPlace(call.requireUserId(), placeId))
            }
        }

        route("/saved-routes") {
            get {
                call.respond(profileService.savedRouteIds(call.requireUserId()))
            }
            put("/{routeId}") {
                call.respond(
                    profileService.addSavedRoute(
                        call.requireUserId(),
                        call.requirePathId("routeId")
                    )
                )
            }
            delete("/{routeId}") {
                call.respond(
                    profileService.removeSavedRoute(
                        call.requireUserId(),
                        call.requirePathId("routeId")
                    )
                )
            }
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

        route("/email") {
            post("/verify/request") {
                val userId = call.requireUserId()
                call.respond(emailService.requestVerifyCurrent(userId))
            }

            post("/verify/confirm") {
                val userId = call.requireUserId()
                val request = call.receiveJson<ConfirmEmailCodeRequest>()
                emailService.confirmVerifyCurrent(userId, request)
                call.respond(profileService.getProfile(userId))
            }

            post("/change/request") {
                val userId = call.requireUserId()
                val request = call.receiveJson<ChangeEmailRequest>()
                call.respond(emailService.requestChangeEmail(userId, request))
            }

            post("/change/confirm") {
                val userId = call.requireUserId()
                val request = call.receiveJson<ConfirmEmailCodeRequest>()
                emailService.confirmChangeEmail(userId, request)
                call.respond(profileService.getProfile(userId))
            }
        }
    }
}
