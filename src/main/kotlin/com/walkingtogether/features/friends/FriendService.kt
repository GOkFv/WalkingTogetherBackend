package com.walkingtogether.features.friends

import com.walkingtogether.core.http.ConflictException
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.features.profile.ExposedProfileRepository
import com.walkingtogether.features.profile.ProfileRepository
import com.walkingtogether.features.profile.StoredProfile
import com.walkingtogether.features.profile.Zodiac
import com.walkingtogether.features.push.ChatPushNotifier
import com.walkingtogether.features.social.Audience
import com.walkingtogether.features.social.SocialService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.Period
import java.time.ZoneOffset

class FriendService(
    private val repository: FriendRepository = ExposedFriendRepository(),
    private val profileRepository: ProfileRepository = ExposedProfileRepository(),
    private val clock: Clock = Clock.systemUTC(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val chatPushNotifier: ChatPushNotifier? = null,
    private val socialService: SocialService = SocialService(),
) {
    suspend fun overview(userId: Long): FriendsOverviewResponse = withContext(ioDispatcher) {
        repository.overview(userId)
    }

    suspend fun searchUsers(userId: Long, rawQuery: String): UserSearchResponse =
        withContext(ioDispatcher) {
            val query = UserSearchQuery.normalize(rawQuery)
            if (!UserSearchQuery.isSearchable(query)) {
                return@withContext UserSearchResponse(query = query)
            }
            UserSearchResponse(
                query = query,
                results = repository.searchUsers(userId, query, UserSearchQuery.LIMIT),
            )
        }

    suspend fun sendRequest(userId: Long, rawCode: String): FriendsOverviewResponse =
        withContext(ioDispatcher) {
            val code = FriendCode.normalize(rawCode)
            if (code.isEmpty()) throw ValidationException("Введите код дружбы")
            val targetId = repository.findUserIdByFriendCode(code)
                ?: throw NotFoundException("Пользователь с таким кодом не найден")
            submitRequest(userId, targetId, "Пользователь с таким кодом не найден")
            repository.overview(userId)
        }

    /** Sends a friend request to a user discovered through global search. */
    suspend fun sendRequestToUser(userId: Long, targetId: Long): FriendsOverviewResponse =
        withContext(ioDispatcher) {
            if (userId == targetId) throw ValidationException("Нельзя добавить себя в друзья")
            if (!repository.userExists(targetId) || repository.isBlockedBetween(userId, targetId)) {
                throw NotFoundException("Пользователь не найден")
            }
            submitRequest(userId, targetId, "Пользователь не найден")
            repository.overview(userId)
        }

    private suspend fun submitRequest(userId: Long, targetId: Long, missingMessage: String) {
        if (targetId == userId) throw ValidationException("Нельзя добавить себя в друзья")
        if (repository.isBlockedBetween(userId, targetId)) {
            throw NotFoundException(missingMessage)
        }
        val existing = repository.findRelationship(userId, targetId)
        when {
            existing == null -> {
                repository.createRequest(userId, targetId, now())
                chatPushNotifier?.dispatchFriendRequest(targetId, usernameOf(userId), actorId = userId)
            }
            existing.status == "ACCEPTED" -> throw ConflictException(
                "Пользователь уже у вас в друзьях",
                "already_friends",
            )
            existing.requesterId == userId -> throw ConflictException(
                "Заявка уже отправлена",
                "friend_request_pending",
            )
            else -> {
                // The other user already sent us a request: adding them accepts it.
                if (!repository.acceptRequest(existing.id, userId, now())) {
                    throw NotFoundException("Заявка не найдена")
                }
                chatPushNotifier?.dispatchFriendAccepted(
                    existing.requesterId,
                    usernameOf(userId),
                    actorId = userId,
                )
            }
        }
    }

    suspend fun acceptRequest(userId: Long, requestId: Long): FriendsOverviewResponse =
        withContext(ioDispatcher) {
            val pending = repository.findRequestById(requestId)
            if (!repository.acceptRequest(requestId, userId, now())) {
                throw NotFoundException("Заявка не найдена")
            }
            if (pending != null) {
                chatPushNotifier?.dispatchFriendAccepted(
                    pending.requesterId,
                    usernameOf(userId),
                    actorId = userId,
                )
            }
            repository.overview(userId)
        }

    suspend fun declineRequest(userId: Long, requestId: Long): FriendsOverviewResponse =
        withContext(ioDispatcher) {
            if (!repository.declineRequest(requestId, userId)) {
                throw NotFoundException("Заявка не найдена")
            }
            repository.overview(userId)
        }

    suspend fun removeFriend(userId: Long, friendId: Long): FriendsOverviewResponse =
        withContext(ioDispatcher) {
            repository.removeFriend(userId, friendId)
            repository.overview(userId)
        }

    suspend fun publicProfile(viewerId: Long, targetId: Long): PublicProfileResponse =
        withContext(ioDispatcher) {
            val profile = profileRepository.getProfile(targetId)
                ?: throw NotFoundException("Профиль не найден")
            val isSelf = viewerId == targetId
            val isFriend = isSelf || repository.areFriends(viewerId, targetId)
            val viewerFollows = socialService.isFollowing(viewerId, targetId)
            val privacy = socialService.privacy(targetId)
            val (followers, following) = socialService.countsFor(targetId)
            profile.toPublicProfile(privacy, isSelf, isFriend, viewerFollows, followers, following)
        }

    suspend fun canViewAvatar(viewerId: Long, targetId: Long): Boolean =
        withContext(ioDispatcher) {
            val privacy = socialService.privacy(targetId)
            Audience.allows(
                privacy.avatar, viewerId == targetId,
                repository.areFriends(viewerId, targetId),
                socialService.isFollowing(viewerId, targetId),
            )
        }

    suspend fun areFriends(a: Long, b: Long): Boolean =
        withContext(ioDispatcher) { repository.areFriends(a, b) }

    private fun now(): OffsetDateTime = OffsetDateTime.now(clock.withZone(ZoneOffset.UTC))

    private suspend fun usernameOf(userId: Long): String? =
        profileRepository.getProfile(userId)?.username

    private fun StoredProfile.toPublicProfile(
        privacy: com.walkingtogether.features.social.PrivacySettingsDto,
        isSelf: Boolean,
        isFriend: Boolean,
        viewerFollows: Boolean,
        followersCount: Int,
        followingCount: Int,
    ): PublicProfileResponse {
        val day = birthDay
        val month = birthMonth
        val year = birthYear
        val age = if (day != null && month != null && year != null) {
            runCatching {
                Period.between(
                    LocalDate.of(year, month, day),
                    LocalDate.now(clock),
                ).years
            }.getOrNull()
        } else null
        return PublicProfileResponse(
            id = id,
            username = username,
            bio = if (Audience.allows(privacy.bio, isSelf, isFriend, viewerFollows)) bio else null,
            gender = if (Audience.allows(privacy.gender, isSelf, isFriend, viewerFollows)) gender else null,
            age = if (Audience.allows(privacy.age, isSelf, isFriend, viewerFollows)) age else null,
            zodiac = if (Audience.allows(privacy.zodiac, isSelf, isFriend, viewerFollows) && month != null && day != null) {
                Zodiac.sign(month, day)
            } else null,
            interests = if (Audience.allows(privacy.interests, isSelf, isFriend, viewerFollows)) interests else emptyList(),
            avatarUpdatedAt = if (Audience.allows(privacy.avatar, isSelf, isFriend, viewerFollows)) avatarUpdatedAt?.toString() else null,
            status = if (Audience.allows(privacy.status, isSelf, isFriend, viewerFollows)) status else "HIDDEN",
            isFriend = isSelf || isFriend,
            isFollowing = viewerFollows,
            followersCount = if (Audience.allows(privacy.followersList, isSelf, isFriend, viewerFollows)) followersCount else null,
            followingCount = if (Audience.allows(privacy.followingList, isSelf, isFriend, viewerFollows)) followingCount else null,
        )
    }
}
