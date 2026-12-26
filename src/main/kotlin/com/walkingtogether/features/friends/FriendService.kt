package com.walkingtogether.features.friends

import com.walkingtogether.core.http.ConflictException
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.features.profile.ExposedProfileRepository
import com.walkingtogether.features.profile.ProfileRepository
import com.walkingtogether.features.profile.StoredProfile
import com.walkingtogether.features.profile.Zodiac
import com.walkingtogether.features.push.ChatPushNotifier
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
) {
    suspend fun overview(userId: Long): FriendsOverviewResponse = withContext(ioDispatcher) {
        repository.overview(userId)
    }

    suspend fun sendRequest(userId: Long, rawCode: String): FriendsOverviewResponse =
        withContext(ioDispatcher) {
            val code = FriendCode.normalize(rawCode)
            if (code.isEmpty()) throw ValidationException("Введите код дружбы")
            val targetId = repository.findUserIdByFriendCode(code)
                ?: throw NotFoundException("Пользователь с таким кодом не найден")
            if (targetId == userId) throw ValidationException("Нельзя добавить себя в друзья")
            if (repository.isBlockedBetween(userId, targetId)) {
                throw NotFoundException("Пользователь с таким кодом не найден")
            }
            val existing = repository.findRelationship(userId, targetId)
            when {
                existing == null -> {
                    repository.createRequest(userId, targetId, now())
                    chatPushNotifier?.dispatchFriendRequest(targetId, usernameOf(userId))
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
                    // The other user already sent us a request: this code entry accepts it.
                    if (!repository.acceptRequest(existing.id, userId, now())) {
                        throw NotFoundException("Заявка не найдена")
                    }
                    chatPushNotifier?.dispatchFriendAccepted(existing.requesterId, usernameOf(userId))
                }
            }
            repository.overview(userId)
        }

    suspend fun acceptRequest(userId: Long, requestId: Long): FriendsOverviewResponse =
        withContext(ioDispatcher) {
            val pending = repository.findRequestById(requestId)
            if (!repository.acceptRequest(requestId, userId, now())) {
                throw NotFoundException("Заявка не найдена")
            }
            if (pending != null) {
                chatPushNotifier?.dispatchFriendAccepted(pending.requesterId, usernameOf(userId))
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
            if (viewerId != targetId && !repository.areFriends(viewerId, targetId)) {
                throw NotFoundException("Профиль не найден")
            }
            val profile = profileRepository.getProfile(targetId)
                ?: throw NotFoundException("Профиль не найден")
            profile.toPublicProfile()
        }

    suspend fun canViewAvatar(viewerId: Long, targetId: Long): Boolean =
        withContext(ioDispatcher) {
            viewerId == targetId || repository.hasRelationship(viewerId, targetId)
        }

    suspend fun areFriends(a: Long, b: Long): Boolean =
        withContext(ioDispatcher) { repository.areFriends(a, b) }

    private fun now(): OffsetDateTime = OffsetDateTime.now(clock.withZone(ZoneOffset.UTC))

    private suspend fun usernameOf(userId: Long): String? =
        profileRepository.getProfile(userId)?.username

    private fun StoredProfile.toPublicProfile(): PublicProfileResponse {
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
            bio = bio,
            gender = gender,
            age = age,
            zodiac = if (month != null && day != null) {
                Zodiac.sign(month, day)
            } else null,
            interests = interests,
            avatarUpdatedAt = avatarUpdatedAt?.toString(),
            status = status,
        )
    }
}
