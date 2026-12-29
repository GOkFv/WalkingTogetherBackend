package com.walkingtogether.features.routes

import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.features.routes.models.CreateRouteRequest
import com.walkingtogether.features.routes.models.RoutePointInput
import com.walkingtogether.features.routes.models.UpdateRouteRequest
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RouteValidationTest {

    @Test
    fun `create applies defaults and assigns sequential point seq`() {
        val route = RouteValidation.validateCreate(
            CreateRouteRequest(
                title = "  Прогулка  ",
                startsAt = "2026-05-01T09:00:00+03:00",
                points = listOf(
                    RoutePointInput(seq = 10, latitude = 55.70, longitude = 37.60, kind = "START"),
                    RoutePointInput(seq = 20, latitude = 55.71, longitude = 37.61),
                ),
            ),
        )

        assertEquals("Прогулка", route.title)
        assertEquals("walking", route.type)
        assertEquals("easy", route.difficulty)
        assertEquals(10_000, route.maxParticipants)
        assertEquals(ZoneOffset.ofHours(3), route.startsAt?.offset)
        assertEquals(listOf(0, 1), route.points.map { it.seq })
        assertEquals(listOf("start", "mid"), route.points.map { it.kind })
    }

    @Test
    fun `title is required and bounded`() {
        assertFailsWith<ValidationException> { RouteValidation.validateCreate(CreateRouteRequest(title = "   ")) }
        assertFailsWith<ValidationException> {
            RouteValidation.validateCreate(CreateRouteRequest(title = "x".repeat(121)))
        }
        assertEquals("x".repeat(120), RouteValidation.validateCreate(CreateRouteRequest(title = "x".repeat(120))).title)
    }

    @Test
    fun `max participants must be between 1 and 10000`() {
        assertFailsWith<ValidationException> {
            RouteValidation.validateCreate(CreateRouteRequest(title = "ok", maxParticipants = 0))
        }
        assertFailsWith<ValidationException> {
            RouteValidation.validateCreate(CreateRouteRequest(title = "ok", maxParticipants = 10_001))
        }
        assertEquals(
            10_000,
            RouteValidation.validateCreate(CreateRouteRequest(title = "ok", maxParticipants = 10_000)).maxParticipants,
        )
        assertEquals(RouteValidation.MAX_PARTICIPANTS, 10_000)
        assertEquals(RouteValidation.DEFAULT_MAX_PARTICIPANTS, 10_000)
    }

    @Test
    fun `coordinates must be within valid ranges`() {
        val route = RouteValidation.validateCreate(
            CreateRouteRequest(
                title = "ok",
                points = listOf(
                    RoutePointInput(latitude = -90.0, longitude = -180.0),
                    RoutePointInput(latitude = 90.0, longitude = 180.0),
                ),
            ),
        )
        assertEquals(2, route.points.size)

        assertFailsWith<ValidationException> {
            RouteValidation.validateCreate(
                CreateRouteRequest(title = "ok", points = listOf(RoutePointInput(latitude = 90.1, longitude = 0.0))),
            )
        }
        assertFailsWith<ValidationException> {
            RouteValidation.validateCreate(
                CreateRouteRequest(title = "ok", points = listOf(RoutePointInput(latitude = 0.0, longitude = -180.1))),
            )
        }
    }

    @Test
    fun `seq must be non negative and kind must be known`() {
        assertFailsWith<ValidationException> {
            RouteValidation.validateCreate(
                CreateRouteRequest(
                    title = "ok",
                    points = listOf(RoutePointInput(seq = -1, latitude = 0.0, longitude = 0.0)),
                ),
            )
        }
        assertFailsWith<ValidationException> {
            RouteValidation.validateCreate(
                CreateRouteRequest(
                    title = "ok",
                    points = listOf(RoutePointInput(latitude = 0.0, longitude = 0.0, kind = "startt")),
                ),
            )
        }
        assertEquals("mid", RouteValidation.normalizeKind(null))
        assertEquals("start", RouteValidation.normalizeKind("START"))
    }

    @Test
    fun `starts at accepts iso offsets and rejects garbage`() {
        val utc = RouteValidation.validateCreate(CreateRouteRequest(title = "ok", startsAt = "2026-05-01T09:00:00Z"))
        assertEquals(OffsetDateTime.of(2026, 5, 1, 9, 0, 0, 0, ZoneOffset.UTC), utc.startsAt)

        val local = RouteValidation.validateCreate(CreateRouteRequest(title = "ok", startsAt = "2026-05-01T09:00:00"))
        assertEquals(ZoneOffset.UTC, local.startsAt?.offset)

        assertFailsWith<ValidationException> {
            RouteValidation.validateCreate(CreateRouteRequest(title = "ok", startsAt = "01.05.2026"))
        }
    }

    @Test
    fun `points are capped at 500`() {
        val max = (0 until RouteValidation.MAX_POINTS).map { RoutePointInput(latitude = 0.0, longitude = 0.0) }
        assertEquals(RouteValidation.MAX_POINTS, RouteValidation.validatePoints(max).size)

        assertFailsWith<ValidationException> {
            RouteValidation.validatePoints(max + RoutePointInput(latitude = 0.0, longitude = 0.0))
        }
    }

    @Test
    fun `client id must be a uuid`() {
        assertFailsWith<ValidationException> { RouteValidation.validateCreate(CreateRouteRequest(title = "ok", clientId = "nope")) }
        val uuid = UUID.fromString("3f0d1c2a-1111-4a2b-9c3d-000000000001")
        assertEquals(
            uuid,
            RouteValidation.validateCreate(CreateRouteRequest(title = "ok", clientId = uuid.toString())).clientId,
        )
    }

    @Test
    fun `update keeps absent fields and clears blank optional text`() {
        val patch = RouteValidation.validateUpdate(
            UpdateRouteRequest(
                title = "Новое имя",
                description = "   ",
                city = " Казань ",
                status = "active",
                difficulty = "HARD",
            ),
        )

        assertTrue(patch.title.present)
        assertEquals("Новое имя", patch.title.value)

        assertTrue(patch.description.present)
        assertNull(patch.description.value)

        assertEquals("Казань", patch.city.value)

        assertEquals("ACTIVE", patch.status.value)
        assertEquals("hard", patch.difficulty.value)
        assertEquals(5, patch.maxParticipants.update(5))
    }

    @Test
    fun `update rejects invalid values`() {
        assertFailsWith<ValidationException> { RouteValidation.validateUpdate(UpdateRouteRequest(title = "  ")) }
        assertFailsWith<ValidationException> { RouteValidation.validateUpdate(UpdateRouteRequest(maxParticipants = 0)) }
        assertFailsWith<ValidationException> { RouteValidation.validateUpdate(UpdateRouteRequest(startsAt = "tomorrow")) }
        assertFailsWith<ValidationException> { RouteValidation.validateUpdate(UpdateRouteRequest(status = "bad status")) }
    }

    @Test
    fun `update can clear starts at with a blank value`() {
        val patch = RouteValidation.validateUpdate(UpdateRouteRequest(startsAt = " "))
        assertTrue(patch.startsAt.present)
        assertNull(patch.startsAt.value)
    }

    @Test
    fun `filter is normalized and bounded`() {
        val filter = RouteValidation.validateFilter(
            RouteFilter(limit = 10, offset = 5, city = " Москва ", type = "WALKING", difficulty = "EASY"),
        )
        assertEquals("Москва", filter.city)
        assertEquals("walking", filter.type)
        assertEquals("easy", filter.difficulty)

        assertFailsWith<ValidationException> { RouteValidation.validateFilter(RouteFilter(limit = 0, offset = 0)) }
        assertFailsWith<ValidationException> { RouteValidation.validateFilter(RouteFilter(limit = 101, offset = 0)) }
        assertFailsWith<ValidationException> { RouteValidation.validateFilter(RouteFilter(limit = 10, offset = -1)) }
    }

    @Test
    fun `patch helpers distinguish unchanged from cleared`() {
        val unchanged = Patch.unchanged<String>()
        assertFalse(unchanged.present)
        assertEquals("old", unchanged.update("old"))
        assertEquals("old", unchanged.updateOrNull("old"))

        val cleared = Patch.set<String>(null)
        assertTrue(cleared.present)
        assertEquals("old", cleared.update("old"))
        assertNull(cleared.updateOrNull("old"))
    }
}
