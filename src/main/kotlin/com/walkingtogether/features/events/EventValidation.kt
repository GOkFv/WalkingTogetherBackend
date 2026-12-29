package com.walkingtogether.features.events

import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.core.validation.InputValidation
import java.time.Duration
import java.time.OffsetDateTime

data class ValidatedEvent(
    val title: String,
    val description: String?,
    val locationName: String?,
    val latitude: Double?,
    val longitude: Double?,
    val startsAt: OffsetDateTime,
    val durationMinutes: Int,
    val recurrence: String,
    val recurrenceUntil: OffsetDateTime?,
    val maxParticipants: Int,
)

/**
 * Pure validation of event creation, separated from Ktor and the database so it
 * is covered by fast JVM tests.
 */
object EventValidation {
    const val MAX_ACTIVE_PER_USER = 20
    const val RECURRENCE_NONE = "NONE"
    const val RECURRENCE_WEEKLY = "WEEKLY"
    const val DEFAULT_MAX_PARTICIPANTS = InputValidation.MAX_PARTICIPANTS

    fun validate(request: CreateEventRequest, now: OffsetDateTime): ValidatedEvent {
        val title = request.title.trim()
        if (title.length < 3) throw ValidationException("Название события должно быть не короче 3 символов")
        if (title.length > 120) throw ValidationException("Название события слишком длинное (до 120 символов)")

        val description = request.description?.trim()?.takeIf { it.isNotEmpty() }
        if (description != null && description.length > 1000) {
            throw ValidationException("Описание события слишком длинное (до 1000 символов)")
        }
        val locationName = request.locationName?.trim()?.takeIf { it.isNotEmpty() }
        if (locationName != null && locationName.length > 200) {
            throw ValidationException("Название места слишком длинное (до 200 символов)")
        }

        val lat = request.latitude
        val lon = request.longitude
        if ((lat == null) != (lon == null)) {
            throw ValidationException("Укажите и широту, и долготу места")
        }
        if (lat != null && lon != null) {
            if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
                throw ValidationException("Некорректные координаты места")
            }
        }

        val recurrence = request.recurrence.trim().uppercase().ifBlank { RECURRENCE_NONE }
        if (recurrence != RECURRENCE_NONE && recurrence != RECURRENCE_WEEKLY) {
            throw ValidationException("Поддерживаются разовые и еженедельные события")
        }
        val startsAt = parseDate(request.startsAt, "Начало события")
        val until = request.recurrenceUntil?.takeIf { it.isNotBlank() }
            ?.let { parseDate(it, "Дата окончания повторений") }
        if (recurrence == RECURRENCE_NONE) {
            if (until != null) throw ValidationException("Дата окончания нужна только повторяющимся событиям")
            if (!startsAt.isAfter(now)) throw ValidationException("Дата и время события должны быть в будущем")
        } else {
            if (startsAt.isBefore(now.minusDays(1))) {
                throw ValidationException("Начало повторяющегося события не может быть в далёком прошлом")
            }
            if (until != null && until.isBefore(startsAt)) {
                throw ValidationException("Дата окончания повторений не может быть раньше начала")
            }
        }
        if (request.durationMinutes !in 15..1440) {
            throw ValidationException("Длительность события должна быть от 15 минут до 24 часов")
        }
        val maxParticipants = InputValidation.maxParticipants(
            request.maxParticipants ?: DEFAULT_MAX_PARTICIPANTS,
        )
        if (EventRecurrence.nextOccurrence(startsAt, recurrence, until, request.durationMinutes, now) == null) {
            throw ValidationException("У события нет будущих повторений")
        }
        return ValidatedEvent(
            title = title,
            description = description,
            locationName = locationName,
            latitude = lat,
            longitude = lon,
            startsAt = startsAt,
            durationMinutes = request.durationMinutes,
            recurrence = recurrence,
            recurrenceUntil = until,
            maxParticipants = maxParticipants,
        )
    }

    private fun parseDate(raw: String, field: String): OffsetDateTime =
        runCatching { OffsetDateTime.parse(raw.trim()) }.getOrElse {
            throw ValidationException("$field: укажите дату и время с часовым поясом (ISO-8601)")
        }
}

/** Computes the next occurrence and decides whether an event is still relevant. */
object EventRecurrence {
    val WEEK: Duration = Duration.ofDays(7)

    fun nextOccurrence(
        startsAt: OffsetDateTime,
        recurrence: String,
        recurrenceUntil: OffsetDateTime?,
        durationMinutes: Int,
        now: OffsetDateTime,
    ): OffsetDateTime? {
        val duration = Duration.ofMinutes(durationMinutes.toLong())
        var next = startsAt
        if (recurrence != EventValidation.RECURRENCE_WEEKLY) {
            return if (next.plus(duration).isAfter(now)) next else null
        }
        while (true) {
            if (recurrenceUntil != null && next.isAfter(recurrenceUntil)) return null
            if (next.plus(duration).isAfter(now)) return next
            next = next.plus(WEEK)
        }
    }
}
