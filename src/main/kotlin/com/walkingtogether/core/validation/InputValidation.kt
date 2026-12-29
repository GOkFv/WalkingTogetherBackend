package com.walkingtogether.core.validation

import com.walkingtogether.core.http.ValidationException
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.UUID

/**
 * Shared validation/normalization primitives for the domain API.
 *
 * Every failure is a [ValidationException] -> HTTP 400 with a uniform JSON body.
 * These functions are pure and unit-testable without Ktor or a database.
 */
object InputValidation {

    const val MAX_TITLE_LENGTH = 120
    const val MAX_CITY_LENGTH = 120
    const val MAX_DESCRIPTION_LENGTH = 4000
    const val MAX_INTERESTS_LENGTH = 1000
    const val MAX_TYPE_LENGTH = 32
    const val MAX_DIFFICULTY_LENGTH = 16
    const val MAX_STATUS_LENGTH = 16
    const val MAX_MODE_LENGTH = 16
    const val MAX_ACCURACY_METERS = 100_000.0
    const val MAX_PARTICIPANTS = 10_000

    private val LOWER_TOKEN = Regex("^[a-z0-9][a-z0-9_-]*$")
    private val UPPER_TOKEN = Regex("^[A-Z0-9][A-Z0-9_-]*$")

    /** Required, trimmed title: 1..120 characters. */
    fun title(raw: String?): String {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) throw ValidationException("title must not be blank")
        if (value.length > MAX_TITLE_LENGTH) {
            throw ValidationException("title must be at most $MAX_TITLE_LENGTH characters long")
        }
        return value
    }

    /** Optional trimmed title: blank input becomes `null`; otherwise 1..120 characters. */
    fun optionalTitle(raw: String?): String? {
        val value = raw?.trim() ?: return null
        if (value.isEmpty()) return null
        if (value.length > MAX_TITLE_LENGTH) {
            throw ValidationException("title must be at most $MAX_TITLE_LENGTH characters long")
        }
        return value
    }

    /** Optional free text: trimmed, blank becomes `null`, length is bounded. */
    fun optionalText(raw: String?, field: String, maxLength: Int): String? {
        val value = raw?.trim() ?: return null
        if (value.isEmpty()) return null
        if (value.length > maxLength) {
            throw ValidationException("$field must be at most $maxLength characters long")
        }
        return value
    }

    fun clientId(raw: String?): UUID? {
        val value = raw?.trim() ?: return null
        if (value.isEmpty()) return null
        return try {
            UUID.fromString(value)
        } catch (_: IllegalArgumentException) {
            throw ValidationException("clientId must be a valid UUID")
        }
    }

    /**
     * Parses ISO-8601 date-times: offset date-times (`2026-01-01T10:00:00+03:00`),
     * instants (`2026-01-01T07:00:00Z`) and local date-times (interpreted as UTC).
     */
    fun dateTime(raw: String, field: String): OffsetDateTime {
        val value = raw.trim()
        if (value.isEmpty()) throw ValidationException("$field must be an ISO-8601 date-time")
        try {
            return OffsetDateTime.parse(value)
        } catch (_: DateTimeParseException) {
            // fall through
        }
        try {
            return Instant.parse(value).atOffset(ZoneOffset.UTC)
        } catch (_: DateTimeParseException) {
            // fall through
        }
        try {
            return LocalDateTime.parse(value).atOffset(ZoneOffset.UTC)
        } catch (_: DateTimeParseException) {
            throw ValidationException("$field must be an ISO-8601 date-time")
        }
    }

    fun latitude(value: Double): Double {
        if (value.isNaN() || value < -90.0 || value > 90.0) {
            throw ValidationException("latitude must be between -90 and 90")
        }
        return value
    }

    fun longitude(value: Double): Double {
        if (value.isNaN() || value < -180.0 || value > 180.0) {
            throw ValidationException("longitude must be between -180 and 180")
        }
        return value
    }

    fun seq(value: Int): Int {
        if (value < 0) throw ValidationException("seq must be greater than or equal to 0")
        return value
    }

    fun maxParticipants(value: Int): Int {
        if (value < 1 || value > MAX_PARTICIPANTS) {
            throw ValidationException("maxParticipants must be between 1 and $MAX_PARTICIPANTS")
        }
        return value
    }

    fun nonNegative(value: Double, field: String): Double {
        if (value.isNaN() || value.isInfinite() || value < 0.0) {
            throw ValidationException("$field must be a non-negative number")
        }
        return value
    }

    fun accuracy(value: Double?): Double? {
        if (value == null) return null
        if (value.isNaN() || value < 0.0 || value > MAX_ACCURACY_METERS) {
            throw ValidationException("accuracy must be between 0 and $MAX_ACCURACY_METERS meters")
        }
        return value
    }

    /** Lower-case enum-like value such as route `type` / `difficulty`. */
    fun lowerToken(raw: String, field: String, maxLength: Int): String {
        val value = raw.trim().lowercase()
        if (value.isEmpty()) throw ValidationException("$field must not be blank")
        if (value.length > maxLength) throw ValidationException("$field must be at most $maxLength characters long")
        if (!LOWER_TOKEN.matches(value)) {
            throw ValidationException("$field may contain only letters, digits, '_' and '-'")
        }
        return value
    }

    /** Upper-case enum-like value such as route `status` or walk `mode`. */
    fun upperToken(raw: String, field: String, maxLength: Int): String {
        val value = raw.trim().uppercase()
        if (value.isEmpty()) throw ValidationException("$field must not be blank")
        if (value.length > maxLength) throw ValidationException("$field must be at most $maxLength characters long")
        if (!UPPER_TOKEN.matches(value)) {
            throw ValidationException("$field may contain only letters, digits, '_' and '-'")
        }
        return value
    }
}
