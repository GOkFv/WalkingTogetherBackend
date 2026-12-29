package com.walkingtogether.features.events

import com.walkingtogether.core.http.ConflictException
import com.walkingtogether.core.http.ForbiddenException
import com.walkingtogether.core.http.NotFoundException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.OffsetDateTime
import java.time.ZoneOffset

class EventService(
    private val repository: EventRepository = ExposedEventRepository(),
    private val clock: Clock = Clock.systemUTC(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun list(viewerId: Long, limit: Int): EventListResponse = withContext(ioDispatcher) {
        val now = now()
        val upcoming = repository.listActive(viewerId)
            .mapNotNull { details ->
                val next = nextOccurrence(details.record, now) ?: return@mapNotNull null
                details to next
            }
            .sortedBy { it.second }
        EventListResponse(
            items = upcoming.take(limit).map { (details, next) -> details.toDto(next, viewerId) },
            total = upcoming.size,
        )
    }

    suspend fun get(viewerId: Long, eventId: Long): EventDto = withContext(ioDispatcher) {
        detailOrThrow(eventId, viewerId)
    }

    suspend fun create(creatorId: Long, request: CreateEventRequest): EventDto =
        withContext(ioDispatcher) {
            val now = now()
            val event = EventValidation.validate(request, now)
            if (repository.countActiveByCreator(creatorId, now) >= EventValidation.MAX_ACTIVE_PER_USER) {
                throw ConflictException(
                    "Можно вести не более ${EventValidation.MAX_ACTIVE_PER_USER} активных событий. " +
                        "Отмените старое событие, чтобы создать новое.",
                    "event_limit_reached",
                )
            }
            val id = repository.create(creatorId, event, now)
            detailOrThrow(id, creatorId)
        }

    suspend fun join(userId: Long, eventId: Long): EventDto = withContext(ioDispatcher) {
        val details = repository.get(eventId, userId)
            ?: throw NotFoundException("Событие не найдено")
        if (nextOccurrence(details.record, now()) == null) {
            throw NotFoundException("Событие уже завершилось")
        }
        when (repository.join(eventId, userId, now())) {
            is EventJoinResult.Joined -> detailOrThrow(eventId, userId)
            EventJoinResult.Full -> throw ConflictException(
                "Событие заполнено: максимум ${details.record.maxParticipants} участников",
                "event_full",
            )
            EventJoinResult.NotFound -> throw NotFoundException("Событие не найдено")
        }
    }

    suspend fun leave(userId: Long, eventId: Long): EventDto = withContext(ioDispatcher) {
        val details = repository.get(eventId, userId)
            ?: throw NotFoundException("Событие не найдено")
        if (details.record.creatorId == userId) {
            throw ConflictException(
                "Организатор не может покинуть своё событие — отмените его",
                "event_creator_cannot_leave",
            )
        }
        repository.leave(eventId, userId)
        detailOrThrow(eventId, userId)
    }

    suspend fun cancel(userId: Long, eventId: Long) = withContext(ioDispatcher) {
        val details = repository.get(eventId, userId)
            ?: throw NotFoundException("Событие не найдено")
        if (details.record.creatorId != userId) {
            throw ForbiddenException("Отменить событие может только организатор")
        }
        repository.cancel(eventId, userId, now())
        Unit
    }

    private suspend fun detailOrThrow(eventId: Long, viewerId: Long): EventDto {
        val details = repository.get(eventId, viewerId)
            ?: throw NotFoundException("Событие не найдено")
        val next = nextOccurrence(details.record, now())
            ?: throw NotFoundException("Событие уже завершилось")
        return details.toDto(next, viewerId)
    }

    private fun nextOccurrence(record: EventRecord, now: OffsetDateTime): OffsetDateTime? =
        EventRecurrence.nextOccurrence(
            startsAt = record.startsAt,
            recurrence = record.recurrence,
            recurrenceUntil = record.recurrenceUntil,
            durationMinutes = record.durationMinutes,
            now = now,
        )

    private fun now(): OffsetDateTime = OffsetDateTime.now(clock.withZone(ZoneOffset.UTC))

    private fun EventDetails.toDto(next: OffsetDateTime, viewerId: Long) = EventDto(
        id = record.id,
        creatorId = record.creatorId,
        creatorName = creatorName,
        title = record.title,
        description = record.description,
        locationName = record.locationName,
        latitude = record.latitude,
        longitude = record.longitude,
        startsAt = next.toString(),
        seriesStartsAt = record.startsAt.toString(),
        durationMinutes = record.durationMinutes,
        recurrence = record.recurrence,
        recurrenceUntil = record.recurrenceUntil?.toString(),
        maxParticipants = record.maxParticipants,
        participantsCount = participantsCount,
        joined = joined,
        isCreator = record.creatorId == viewerId,
    )
}
