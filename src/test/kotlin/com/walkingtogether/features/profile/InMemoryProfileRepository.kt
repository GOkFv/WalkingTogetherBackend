package com.walkingtogether.features.profile

import java.time.OffsetDateTime
import java.time.ZoneOffset

/** In-memory profile store for API/service tests; mirrors the Exposed repository's semantics. */
class InMemoryProfileRepository : ProfileRepository {
    override suspend fun updateRegion(userId: Long, regionId: String): Boolean {
        val current = profiles[userId] ?: return false
        profiles[userId] = current.copy(regionId = regionId)
        return true
    }
    private val profiles = linkedMapOf<Long, StoredProfile>()
    private val avatars = linkedMapOf<Long, StoredAvatar>()
    private val savedPlaces = linkedMapOf<Long, MutableList<String>>()
    private val savedRoutes = linkedMapOf<Long, MutableList<Long>>()

    fun seed(profile: StoredProfile) {
        profiles[profile.id] = profile
    }

    override suspend fun getProfile(userId: Long): StoredProfile? = profiles[userId]

    override suspend fun updateProfile(
        userId: Long,
        value: ValidatedProfileUpdate
    ): StoredProfile? {
        val current = profiles[userId] ?: return null
        val updated = current.copy(
            username = value.username,
            gender = value.gender,
            birthDay = value.birthDay,
            birthMonth = value.birthMonth,
            birthYear = value.birthYear,
            bio = value.bio,
            interests = value.interests.sorted(),
            avatarUpdatedAt = avatars[userId]?.updatedAt,
            status = value.status ?: current.status,
        )
        profiles[userId] = updated
        return updated
    }

    override suspend fun getAvatar(userId: Long): StoredAvatar? = avatars[userId]

    override suspend fun saveAvatar(
        userId: Long,
        data: ByteArray,
        mimeType: String
    ): OffsetDateTime? {
        if (!profiles.containsKey(userId)) return null
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        avatars[userId] = StoredAvatar(data.copyOf(), mimeType, now)
        val current = profiles.getValue(userId)
        profiles[userId] = current.copy(avatarUpdatedAt = now)
        return now
    }

    override suspend fun updateEmail(
        userId: Long,
        email: String,
        emailVerified: Boolean
    ): StoredProfile? {
        val current = profiles[userId] ?: return null
        val updated = current.copy(email = email, emailVerified = emailVerified)
        profiles[userId] = updated
        return updated
    }

    override suspend fun updateStatus(userId: Long, status: String): Boolean {
        val current = profiles[userId] ?: return false
        profiles[userId] = current.copy(status = status)
        return true
    }

    override suspend fun savedPlaceIds(userId: Long): List<String> =
        savedPlaces[userId]?.toList().orEmpty()

    override suspend fun addSavedPlace(userId: Long, placeId: String): Boolean {
        val list = savedPlaces.getOrPut(userId) { mutableListOf() }
        if (placeId !in list) list.add(0, placeId)
        return true
    }

    override suspend fun removeSavedPlace(userId: Long, placeId: String): Boolean =
        savedPlaces[userId]?.remove(placeId) ?: false

    override suspend fun savedRouteIds(userId: Long): List<Long> =
        savedRoutes[userId]?.toList().orEmpty()

    override suspend fun addSavedRoute(userId: Long, routeId: Long): Boolean {
        val list = savedRoutes.getOrPut(userId) { mutableListOf() }
        if (routeId !in list) list.add(0, routeId)
        return true
    }

    override suspend fun removeSavedRoute(userId: Long, routeId: Long): Boolean =
        savedRoutes[userId]?.remove(routeId) ?: false
}
