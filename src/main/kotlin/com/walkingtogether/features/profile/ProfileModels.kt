package com.walkingtogether.features.profile

import kotlinx.serialization.Serializable
import java.time.OffsetDateTime

/** The profile settings accepted by `PUT /api/v1/profile` (full replacement of optional fields). */
@Serializable
data class UpdateProfileRequest(
    val username: String,
    val gender: String? = null,
    val birthDay: Int? = null,
    val birthMonth: Int? = null,
    val birthYear: Int? = null,
    val bio: String? = null,
    val interests: List<String> = emptyList(),
    /** Optional in the full update; omit/null to leave the current status untouched. */
    val status: String? = null,
)

@Serializable
data class UpdateAvatarRequest(
    /** Base64 JPEG produced by the Android avatar cropper (≤ 512×512). */
    val imageBase64: String,
)

@Serializable
data class DeleteAccountRequest(val password: String)

@Serializable
data class UpdateStatusRequest(val status: String)

@Serializable
data class UpdateRegionRequest(val regionId: String = "")

@Serializable
data class SavedPlacesResponse(val placeIds: List<String>)

@Serializable
data class SavedRoutesResponse(val routeIds: List<Long> = emptyList())

/**
 * `username` is the editable public display name (it historically lived in
 * `users.username`). `email` is intentionally read-only here: changing or
 * verifying it is a separate flow that needs mail delivery. `age` and `zodiac`
 * are derived from the optional day/month/year and are never stored twice.
 */
@Serializable
data class ProfileResponse(
    val id: Long,
    val email: String,
    val emailVerified: Boolean,
    val username: String,
    val gender: String? = null,
    val birthDay: Int? = null,
    val birthMonth: Int? = null,
    val birthYear: Int? = null,
    val age: Int? = null,
    val zodiac: String? = null,
    val bio: String? = null,
    val interests: List<String> = emptyList(),
    val availableInterests: List<String> = ProfileCatalog.INTERESTS,
    val avatarUpdatedAt: String? = null,
    val status: String = "HIDDEN",
    val friendCode: String = "",
    val regionId: String? = null,
)

/** Internal persistence record; never returned to clients directly. */
data class StoredProfile(
    val id: Long,
    val email: String,
    val emailVerified: Boolean,
    val username: String,
    val gender: String?,
    val birthDay: Int?,
    val birthMonth: Int?,
    val birthYear: Int?,
    val bio: String?,
    val interests: List<String>,
    val avatarUpdatedAt: OffsetDateTime? = null,
    val status: String = "HIDDEN",
    val friendCode: String = "",
    val regionId: String? = null,
)

data class StoredAvatar(
    val data: ByteArray,
    val mimeType: String,
    val updatedAt: OffsetDateTime,
)

/** Canonical values used by validation, so client and server speak the same language. */
object ProfileCatalog {
    const val USERNAME_MIN_LENGTH = 3
    const val USERNAME_MAX_LENGTH = 50
    const val BIO_MAX_LENGTH = 300
    const val MAX_INTERESTS = 20
    const val INTEREST_MAX_LENGTH = 64

    val GENDERS = listOf("MALE", "FEMALE", "OTHER")
    val STATUSES = listOf("HIDDEN", "READY", "WALKING")

    val INTERESTS = listOf(
        "Архитектура",
        "История",
        "Кофе",
        "Музеи",
        "Парки",
        "Фотопрогулки",
        "Набережные",
        "Мосты",
        "Урбанистика",
        "Спорт",
        "Арт",
        "Бары",
        "Прогулка",
        "Велопрогулка",
        "Велопутешествие",
        "Стрипбар",
        "Настольные игры",
        "Уличная музыка",
        "Музыка",
        "Природа",
        "Закаты",
        "Пикники",
        "Гастрономия",
        "Экскурсии",
        "Театр",
        "Кино",
        "Книги",
        "Танцы",
        "Путешествия",
    )
}
