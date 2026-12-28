package com.walkingtogether.features.profile

import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.features.places.PlacesContent
import com.walkingtogether.features.routes.ExposedRouteRepository
import com.walkingtogether.features.routes.RouteRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.LocalDate
import java.time.Period
import java.util.Base64

class ProfileService(
    private val repository: ProfileRepository,
    private val clock: Clock = Clock.systemUTC(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val routeRepository: RouteRepository = ExposedRouteRepository(),
) {

    suspend fun getProfile(userId: Long): ProfileResponse = withContext(ioDispatcher) {
        val profile = repository.getProfile(userId) ?: throw NotFoundException("Profile not found")
        profile.toResponse(LocalDate.now(clock))
    }

    suspend fun updateProfile(userId: Long, request: UpdateProfileRequest): ProfileResponse =
        withContext(ioDispatcher) {
            val today = LocalDate.now(clock)
            val validated = ProfileValidation.validate(request, today)
            val profile = repository.updateProfile(userId, validated)
                ?: throw NotFoundException("Profile not found")
            profile.toResponse(today)
        }

    suspend fun getAvatar(userId: Long): StoredAvatar? = withContext(ioDispatcher) {
        repository.getAvatar(userId)
    }

    /**
     * Stores the JPEG produced by the avatar cropper. Base64 JSON keeps the
     * profile API uniform and avoids adding another multipart contract.
     */
    suspend fun updateAvatar(userId: Long, request: UpdateAvatarRequest): ProfileResponse =
        withContext(ioDispatcher) {
            val bytes = decodeJpeg(request.imageBase64)
            repository.saveAvatar(userId, bytes, "image/jpeg")
                ?: throw NotFoundException("Profile not found")
            val profile = repository.getProfile(userId)
                ?: throw NotFoundException("Profile not found")
            profile.toResponse(LocalDate.now(clock))
        }

    suspend fun updateStatus(userId: Long, request: UpdateStatusRequest): ProfileResponse =
        withContext(ioDispatcher) {
            val status = ProfileValidation.validateStatus(request.status)
            if (!repository.updateStatus(userId, status)) throw NotFoundException("Profile not found")
            val profile = repository.getProfile(userId) ?: throw NotFoundException("Profile not found")
            profile.toResponse(LocalDate.now(clock))
        }

    suspend fun updateRegion(userId: Long, regionId: String): ProfileResponse =
        withContext(ioDispatcher) {
            val clean = regionId.trim().uppercase()
            if (!Regex("^[A-Z0-9_-]{2,24}$").matches(clean)) {
                throw ValidationException("regionId contains unsupported characters")
            }
            if (!repository.updateRegion(userId, clean)) throw NotFoundException("Profile not found")
            val profile = repository.getProfile(userId) ?: throw NotFoundException("Profile not found")
            profile.toResponse(LocalDate.now(clock))
        }

    suspend fun savedPlaceIds(userId: Long): SavedPlacesResponse = withContext(ioDispatcher) {
        if (repository.getProfile(userId) == null) throw NotFoundException("Profile not found")
        SavedPlacesResponse(repository.savedPlaceIds(userId))
    }

    suspend fun addSavedPlace(userId: Long, placeId: String): SavedPlacesResponse =
        withContext(ioDispatcher) {
            requireKnownPlace(placeId)
            if (repository.getProfile(userId) == null) throw NotFoundException("Profile not found")
            repository.addSavedPlace(userId, placeId)
            SavedPlacesResponse(repository.savedPlaceIds(userId))
        }

    suspend fun removeSavedPlace(userId: Long, placeId: String): SavedPlacesResponse =
        withContext(ioDispatcher) {
            requireKnownPlace(placeId)
            if (repository.getProfile(userId) == null) throw NotFoundException("Profile not found")
            repository.removeSavedPlace(userId, placeId)
            SavedPlacesResponse(repository.savedPlaceIds(userId))
        }

    suspend fun savedRouteIds(userId: Long): SavedRoutesResponse = withContext(ioDispatcher) {
        if (repository.getProfile(userId) == null) throw NotFoundException("Profile not found")
        SavedRoutesResponse(repository.savedRouteIds(userId))
    }

    suspend fun addSavedRoute(userId: Long, routeId: Long): SavedRoutesResponse =
        withContext(ioDispatcher) {
            if (repository.getProfile(userId) == null) throw NotFoundException("Profile not found")
            routeRepository.findVisibleById(routeId, userId) ?: throw NotFoundException("Route not found")
            repository.addSavedRoute(userId, routeId)
            SavedRoutesResponse(repository.savedRouteIds(userId))
        }

    suspend fun removeSavedRoute(userId: Long, routeId: Long): SavedRoutesResponse =
        withContext(ioDispatcher) {
            if (repository.getProfile(userId) == null) throw NotFoundException("Profile not found")
            repository.removeSavedRoute(userId, routeId)
            SavedRoutesResponse(repository.savedRouteIds(userId))
        }

    private fun requireKnownPlace(placeId: String) {
        if (PlacesContent.feed.places.none { it.id == placeId }) {
            throw ValidationException("Unknown place id")
        }
    }

    private fun decodeJpeg(encoded: String): ByteArray {
        val text = encoded.trim()
        if (text.isEmpty()) throw ValidationException("imageBase64 is required")
        if (text.length > MAX_AVATAR_BASE64_CHARS) {
            throw ValidationException("Avatar is too large")
        }
        val bytes = try {
            Base64.getDecoder().decode(text)
        } catch (_: IllegalArgumentException) {
            throw ValidationException("imageBase64 must be valid base64")
        }
        if (bytes.isEmpty() || bytes.size > MAX_AVATAR_BYTES) {
            throw ValidationException("Avatar must be at most $MAX_AVATAR_BYTES bytes")
        }
        if (bytes.size < 3 ||
            bytes[0] != 0xFF.toByte() ||
            bytes[1] != 0xD8.toByte() ||
            bytes[2] != 0xFF.toByte()
        ) {
            throw ValidationException("Avatar must be a JPEG image")
        }
        return bytes
    }

    private fun StoredProfile.toResponse(today: LocalDate): ProfileResponse {
        val day = birthDay
        val month = birthMonth
        val year = birthYear
        val age = if (day != null && month != null && year != null) {
            runCatching {
                Period.between(LocalDate.of(year, month, day), today).years
            }.getOrNull()
        } else {
            null
        }
        return ProfileResponse(
            id = id,
            email = email,
            emailVerified = emailVerified,
            username = username,
            gender = gender,
            birthDay = birthDay,
            birthMonth = birthMonth,
            birthYear = birthYear,
            age = age,
            zodiac = if (day != null && month != null) Zodiac.sign(month, day) else null,
            bio = bio,
            interests = interests,
            availableInterests = ProfileCatalog.INTERESTS,
            avatarUpdatedAt = avatarUpdatedAt?.toString(),
            status = status,
            friendCode = friendCode,
            regionId = regionId,
        )
    }

    private companion object {
        const val MAX_AVATAR_BYTES = 1_000_000
        const val MAX_AVATAR_BASE64_CHARS = 1_500_000
    }
}
