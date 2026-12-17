package com.walkingtogether.features.profile

import com.walkingtogether.core.http.ValidationException
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

data class ValidatedProfileUpdate(
    val username: String,
    val gender: String?,
    val birthDay: Int?,
    val birthMonth: Int?,
    val birthYear: Int?,
    val bio: String?,
    val interests: List<String>,
    val status: String? = null,
)

object ProfileValidation {

    /**
     * `birthDay`/`birthMonth` are a pair; `birthYear` is optional. There is no
     * age cutoff: any real past date is accepted, and a day/month without a
     * year is valid (age is then simply unknown).
     */
    fun validate(request: UpdateProfileRequest, today: LocalDate): ValidatedProfileUpdate {
        val username = request.username.trim()
        if (username.length !in ProfileCatalog.USERNAME_MIN_LENGTH..ProfileCatalog.USERNAME_MAX_LENGTH) {
            throw ValidationException(
                "Username must be between ${ProfileCatalog.USERNAME_MIN_LENGTH} and " +
                    "${ProfileCatalog.USERNAME_MAX_LENGTH} characters long"
            )
        }

        val gender = request.gender?.trim()?.takeIf { it.isNotEmpty() }?.uppercase(Locale.ROOT)
        if (gender != null && gender !in ProfileCatalog.GENDERS) {
            throw ValidationException("Gender must be one of ${ProfileCatalog.GENDERS.joinToString()}")
        }

        val day = request.birthDay
        val month = request.birthMonth
        if ((day == null) != (month == null)) {
            throw ValidationException("birthDay and birthMonth must be provided together")
        }
        if (request.birthYear != null && month == null) {
            throw ValidationException("birthYear requires birthDay and birthMonth")
        }
        if (day != null && month != null) {
            validateBirthDate(day = day, month = month, year = request.birthYear, today = today)
        }

        val bio = request.bio?.trim()?.takeIf { it.isNotEmpty() }
        if (bio != null && bio.length > ProfileCatalog.BIO_MAX_LENGTH) {
            throw ValidationException("bio must be at most ${ProfileCatalog.BIO_MAX_LENGTH} characters long")
        }

        val interests = request.interests
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (interests.size > ProfileCatalog.MAX_INTERESTS) {
            throw ValidationException("At most ${ProfileCatalog.MAX_INTERESTS} interests are allowed")
        }
        val unknown = interests.firstOrNull { it !in ProfileCatalog.INTERESTS }
        if (unknown != null) {
            throw ValidationException("Unknown interest: $unknown")
        }
        val status = request.status?.trim()?.takeIf { it.isNotEmpty() }?.uppercase(Locale.ROOT)
        if (status != null && status !in ProfileCatalog.STATUSES) {
            throw ValidationException("status must be one of ${ProfileCatalog.STATUSES.joinToString()}")
        }

        return ValidatedProfileUpdate(
            username = username,
            gender = gender,
            birthDay = day,
            birthMonth = month,
            birthYear = request.birthYear,
            bio = bio,
            interests = interests,
            status = status,
        )
    }

    fun validateStatus(raw: String): String {
        val status = raw.trim().uppercase(Locale.ROOT)
        if (status !in ProfileCatalog.STATUSES) {
            throw ValidationException("status must be one of ${ProfileCatalog.STATUSES.joinToString()}")
        }
        return status
    }

    private fun validateBirthDate(day: Int, month: Int, year: Int?, today: LocalDate) {
        if (month !in 1..12) throw ValidationException("birthMonth must be between 1 and 12")
        // Without a year use a leap year so February 29 remains a valid birthday.
        val calendarYear = year ?: 2000
        val maxDay = YearMonth.of(calendarYear, month).lengthOfMonth()
        if (day !in 1..maxDay) {
            throw ValidationException("birthDay is invalid for the selected month")
        }
        if (year != null && LocalDate.of(year, month, day).isAfter(today)) {
            throw ValidationException("birth date cannot be in the future")
        }
    }
}

/** Russian names of the tropical zodiac signs, derived from day/month only. */
object Zodiac {
    fun sign(month: Int, day: Int): String? = when {
        (month == 1 && day >= 20) || (month == 2 && day <= 18) -> "Водолей"
        (month == 2 && day >= 19) || (month == 3 && day <= 20) -> "Рыбы"
        (month == 3 && day >= 21) || (month == 4 && day <= 19) -> "Овен"
        (month == 4 && day >= 20) || (month == 5 && day <= 20) -> "Телец"
        (month == 5 && day >= 21) || (month == 6 && day <= 20) -> "Близнецы"
        (month == 6 && day >= 21) || (month == 7 && day <= 22) -> "Рак"
        (month == 7 && day >= 23) || (month == 8 && day <= 22) -> "Лев"
        (month == 8 && day >= 23) || (month == 9 && day <= 22) -> "Дева"
        (month == 9 && day >= 23) || (month == 10 && day <= 22) -> "Весы"
        (month == 10 && day >= 23) || (month == 11 && day <= 21) -> "Скорпион"
        (month == 11 && day >= 22) || (month == 12 && day <= 21) -> "Стрелец"
        (month == 12 && day >= 22) || (month == 1 && day <= 19) -> "Козерог"
        else -> null
    }
}
