package com.walkingtogether.features.events

import kotlinx.serialization.Serializable

@Serializable
data class CreateEventRequest(
    val title: String = "",
    val description: String? = null,
    val locationName: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    /** ISO-8601 date-time with an explicit offset, e.g. 2027-01-15T19:00:00+03:00. */
    val startsAt: String = "",
    val durationMinutes: Int = 120,
    /** NONE (one-off) or WEEKLY. */
    val recurrence: String = "NONE",
    val recurrenceUntil: String? = null,
    /** Capacity 1..10000; omitted/null means the 10000 default. */
    val maxParticipants: Int? = null,
)

@Serializable
data class EventDto(
    val id: Long,
    val creatorId: Long,
    val creatorName: String,
    val title: String,
    val description: String? = null,
    val locationName: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    /** Next upcoming occurrence of the event (equal to startsAt for one-off events). */
    val startsAt: String,
    /** Original first occurrence chosen by the creator. */
    val seriesStartsAt: String,
    val durationMinutes: Int,
    val recurrence: String,
    val recurrenceUntil: String? = null,
    val maxParticipants: Int,
    val participantsCount: Int,
    val joined: Boolean,
    val isCreator: Boolean,
)

@Serializable
data class EventListResponse(
    val items: List<EventDto> = emptyList(),
    val total: Int = items.size,
)
