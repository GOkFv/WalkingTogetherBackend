package com.walkingtogether.features.events

import java.time.OffsetDateTime

/**
 * In-memory [EventRepository] for Ktor tests. Mirrors the PostgreSQL semantics:
 * the creator is inserted as a participant, a repeated join by an existing
 * participant is idempotent even when full, and a new participant is rejected
 * once `participantsCount >= maxParticipants`.
 */
class InMemoryEventRepository(
    usernames: Map<Long, String> = emptyMap(),
) : EventRepository {

    private val usernames = usernames.toMutableMap()
    private val events = linkedMapOf<Long, EventRecord>()
    private val canceled = mutableSetOf<Long>()
    private val participants = mutableMapOf<Long, MutableSet<Long>>()
    private var nextId = 1L

    override suspend fun create(
        creatorId: Long,
        event: ValidatedEvent,
        now: OffsetDateTime,
    ): Long {
        val id = nextId++
        events[id] = EventRecord(
            id = id,
            creatorId = creatorId,
            title = event.title,
            description = event.description,
            locationName = event.locationName,
            latitude = event.latitude,
            longitude = event.longitude,
            startsAt = event.startsAt,
            durationMinutes = event.durationMinutes,
            recurrence = event.recurrence,
            recurrenceUntil = event.recurrenceUntil,
            maxParticipants = event.maxParticipants,
        )
        participants[id] = linkedSetOf(creatorId)
        return id
    }

    override suspend fun listActive(viewerId: Long): List<EventDetails> =
        events.values
            .filter { it.id !in canceled }
            .sortedBy { it.startsAt }
            .map { details(it, viewerId) }

    override suspend fun get(eventId: Long, viewerId: Long): EventDetails? {
        if (eventId in canceled) return null
        val record = events[eventId] ?: return null
        return details(record, viewerId)
    }

    override suspend fun join(eventId: Long, userId: Long, now: OffsetDateTime): EventJoinResult {
        if (eventId in canceled) return EventJoinResult.NotFound
        val record = events[eventId] ?: return EventJoinResult.NotFound
        val members = participants.getOrPut(eventId) { linkedSetOf() }
        if (userId in members) return EventJoinResult.Joined(created = false)
        if (members.size >= record.maxParticipants) return EventJoinResult.Full
        members += userId
        return EventJoinResult.Joined(created = true)
    }

    override suspend fun leave(eventId: Long, userId: Long): Boolean =
        participants[eventId]?.remove(userId) ?: false

    override suspend fun cancel(eventId: Long, creatorId: Long, now: OffsetDateTime): Boolean {
        val record = events[eventId] ?: return false
        if (record.creatorId != creatorId || eventId in canceled) return false
        canceled += eventId
        return true
    }

    override suspend fun countActiveByCreator(creatorId: Long, now: OffsetDateTime): Int {
        val recent = now.minusDays(1)
        return events.values.count { record ->
            record.creatorId == creatorId && record.id !in canceled &&
                (record.recurrence == EventValidation.RECURRENCE_WEEKLY || !record.startsAt.isBefore(recent))
        }
    }

    /** Test helper: current participant ids of an event. */
    fun participantIds(eventId: Long): Set<Long> = participants[eventId].orEmpty().toSet()

    private fun details(record: EventRecord, viewerId: Long): EventDetails {
        val members = participants[record.id].orEmpty()
        return EventDetails(
            record = record,
            creatorName = usernames[record.creatorId] ?: "Пользователь #${record.creatorId}",
            participantsCount = members.size,
            joined = viewerId in members,
        )
    }
}
