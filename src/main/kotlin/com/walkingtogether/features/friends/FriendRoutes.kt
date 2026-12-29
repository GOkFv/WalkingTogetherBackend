package com.walkingtogether.features.friends

import com.walkingtogether.core.http.receiveJson
import com.walkingtogether.core.http.requirePathId
import com.walkingtogether.core.http.requireUserId
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.features.invites.InviteService
import com.walkingtogether.features.invites.models.CreateInviteRequest
import com.walkingtogether.features.invites.models.InviteFriendsRequest
import com.walkingtogether.features.push.ChatPushNotifier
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
fun Route.friendRoutes(
    friendService: FriendService,
    profileService: ProfileService,
    inviteService: InviteService,
    chatPushNotifier: ChatPushNotifier? = null,
) {
    route("/friends") {
        get {
            call.respond(friendService.overview(call.requireUserId()))
        }
        get("/search") {
            val query = call.request.queryParameters["q"].orEmpty()
            call.respond(friendService.searchUsers(call.requireUserId(), query))
        }
        post("/requests") {
            val request = call.receiveJson<AddFriendRequest>()
            call.respond(friendService.sendRequest(call.requireUserId(), request.code))
        }
        post("/requests/by-user/{id}") {
            val targetId = call.requirePathId()
            call.respond(friendService.sendRequestToUser(call.requireUserId(), targetId))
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

    post("/routes/{id}/invite-friends") {
        val userId = call.requireUserId()
        val routeId = call.requirePathId()
        val request = call.receiveJson<InviteFriendsRequest>()
        val requested = request.userIds.filter { it > 0L }.distinct()
        val friends = requested.filter { friendService.areFriends(userId, it) }
        if (friends.isEmpty()) throw ValidationException("Выберите хотя бы одного друга")
        val outcome = inviteService.create(userId, routeId, CreateInviteRequest())
        val actorName = runCatching { profileService.getProfile(userId).username }.getOrNull()
        chatPushNotifier?.dispatchFriendInvite(
            routeId = routeId,
            recipientIds = friends.toSet(),
            actorName = actorName,
            code = outcome.invite.code,
            actorId = userId,
        )
        call.respond(outcome.invite)
    }
}
