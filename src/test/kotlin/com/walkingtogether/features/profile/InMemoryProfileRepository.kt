package com.walkingtogether.features.profile

import java.time.OffsetDateTime
import java.time.ZoneOffset

/** In-memory profile store for API/service tests; mirrors the Exposed repository's semantics. */
class InMemoryProfileRepository : ProfileRepository {
    private val profiles = linkedMapOf<Long, StoredProfile>()
    private val avatars = linkedMapOf<Long, StoredAvatar>()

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
}
