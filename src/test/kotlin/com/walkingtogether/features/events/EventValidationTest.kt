package com.walkingtogether.features.events

import com.walkingtogether.core.http.ValidationException
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class EventValidationTest {
    private val now = OffsetDateTime.parse("2027-01-01T10:00:00Z")

    private fun request(
        startsAt: String = "2027-01-15T19:00:00+03:00",
        recurrence: String = "NONE",
        until: String? = null,
    ) = CreateEventRequest(
        title = "  Настольные игры  ",
        description = " Приходите играть ",
        locationName = " Кафе в центре ",
        startsAt = startsAt,
        recurrence = recurrence,
        recurrenceUntil = until,
    )

    @Test
    fun `one-off event is trimmed and accepted in the future`() {
        val event = EventValidation.validate(request(), now)
        assertEquals("Настольные игры", event.title)
        assertEquals("Приходите играть", event.description)
        assertEquals("Кафе в центре", event.locationName)
        assertEquals("NONE", event.recurrence)
        assertEquals(120, event.durationMinutes)
        assertEquals(10_000, event.maxParticipants)
    }

    @Test
    fun `max participants defaults to 10000 and is validated between 1 and 10000`() {
        assertEquals(10_000, EventValidation.DEFAULT_MAX_PARTICIPANTS)
        assertEquals(
            10_000,
            EventValidation.validate(request().copy(maxParticipants = 10_000), now).maxParticipants,
        )
        assertEquals(1, EventValidation.validate(request().copy(maxParticipants = 1), now).maxParticipants)
        listOf(0, -1, 10_001).forEach { invalid ->
            assertFailsWith<ValidationException> {
                EventValidation.validate(request().copy(maxParticipants = invalid), now)
            }
        }
    }

    @Test
    fun `one-off event in the past is rejected`() {
        assertFailsWith<ValidationException> {
            EventValidation.validate(request(startsAt = "2026-12-31T19:00:00+03:00"), now)
        }
    }

    @Test
    fun `title, recurrence and coordinates are validated`() {
        assertFailsWith<ValidationException> {
            EventValidation.validate(request().copy(title = "ab"), now)
        }
        assertFailsWith<ValidationException> {
            EventValidation.validate(request(recurrence = "MONTHLY"), now)
        }
        assertFailsWith<ValidationException> {
            EventValidation.validate(request().copy(latitude = 59.9), now)
        }
        assertFailsWith<ValidationException> {
            EventValidation.validate(request().copy(latitude = 91.0, longitude = 30.0), now)
        }
    }

    @Test
    fun `weekly event accepts a start in the recent past and an end date`() {
        val event = EventValidation.validate(
            request(
                startsAt = "2026-12-31T19:00:00+03:00",
                recurrence = "WEEKLY",
                until = "2027-02-01T00:00:00+03:00",
            ),
            now,
        )
        assertEquals("WEEKLY", event.recurrence)
        assertEquals("2026-12-31T19:00+03:00", event.startsAt.toString())
        assertFailsWith<ValidationException> {
            EventValidation.validate(
                request(
                    startsAt = "2027-01-15T19:00:00+03:00",
                    recurrence = "WEEKLY",
                    until = "2027-01-01T00:00:00+03:00",
                ),
                now,
            )
        }
    }

    @Test
    fun `one-off occurrence disappears after its duration and recurring advances weekly`() {
        val start = OffsetDateTime.parse("2026-12-25T19:00:00+03:00")
        assertEquals(
            start,
            EventRecurrence.nextOccurrence(
                start, "NONE", null, 120,
                OffsetDateTime.parse("2026-12-25T20:00:00+03:00"),
            ),
        )
        assertNull(
            EventRecurrence.nextOccurrence(
                start, "NONE", null, 120,
                OffsetDateTime.parse("2026-12-26T10:00:00+03:00"),
            ),
        )
        assertEquals(
            start.plusWeeks(1),
            EventRecurrence.nextOccurrence(
                start, "WEEKLY", null, 120,
                now,
            ),
        )
        assertNull(
            EventRecurrence.nextOccurrence(
                start, "WEEKLY", start.plusWeeks(1), 120,
                OffsetDateTime.parse("2027-01-08T10:00:00+03:00"),
            ),
        )
    }
}
