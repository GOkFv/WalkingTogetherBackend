package com.walkingtogether.features.walks

import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.features.walks.models.CreateWalkRequest
import com.walkingtogether.features.walks.models.FinishWalkRequest
import com.walkingtogether.features.walks.models.TrackPointInput
import com.walkingtogether.features.walks.models.UpdateWalkRequest
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class WalkValidationTest {

    private val now = Instant.parse("2026-05-01T09:00:00Z").atOffset(java.time.ZoneOffset.UTC)

    @Test
    fun `create applies defaults and normalizes mode`() {
        val walk = WalkValidation.validateCreate(CreateWalkRequest(), startedAt = now)

        assertEquals("WALK", walk.mode)
        assertNull(walk.title)
        assertNull(walk.routeId)
        assertNull(walk.clientId)
        assertEquals(now, walk.startedAt)
        assertEquals("RUN", WalkValidation.validateCreate(CreateWalkRequest(mode = "run"), now).mode)
    }

    @Test
    fun `create rejects invalid route id and blank mode`() {
        assertFailsWith<ValidationException> { WalkValidation.validateCreate(CreateWalkRequest(routeId = 0), now) }
        assertFailsWith<ValidationException> { WalkValidation.validateCreate(CreateWalkRequest(mode = "   "), now) }
        assertFailsWith<ValidationException> {
            WalkValidation.validateCreate(CreateWalkRequest(title = "x".repeat(121)), now)
        }
    }

    @Test
    fun `batch size is capped at 500`() {
        val max = (0 until WalkValidation.MAX_BATCH).map {
            TrackPointInput(seq = it, latitude = 55.7, longitude = 37.6)
        }
        assertEquals(WalkValidation.MAX_BATCH, WalkValidation.validateBatch(max, now).size)

        assertFailsWith<ValidationException> {
            WalkValidation.validateBatch(max + TrackPointInput(seq = 500, latitude = 55.7, longitude = 37.6), now)
        }
    }

    @Test
    fun `batch validates coordinates, seq and timestamp`() {
        assertFailsWith<ValidationException> {
            WalkValidation.validateBatch(listOf(TrackPointInput(seq = 0, latitude = -90.5, longitude = 0.0)), now)
        }
        assertFailsWith<ValidationException> {
            WalkValidation.validateBatch(listOf(TrackPointInput(seq = -1, latitude = 0.0, longitude = 0.0)), now)
        }
        assertFailsWith<ValidationException> {
            WalkValidation.validateBatch(
                listOf(TrackPointInput(seq = 0, latitude = 0.0, longitude = 0.0, recordedAt = "nope")),
                now,
            )
        }

        val points = WalkValidation.validateBatch(
            listOf(
                TrackPointInput(seq = 0, latitude = 0.0, longitude = 0.0),
                TrackPointInput(seq = 1, latitude = 0.0, longitude = 0.0, recordedAt = "2026-05-01T10:00:00Z"),
            ),
            now,
        )
        // recordedAt defaults to server "now"
        assertEquals(now, points[0].recordedAt)
        assertEquals(Instant.parse("2026-05-01T10:00:00Z").atOffset(java.time.ZoneOffset.UTC), points[1].recordedAt)
    }

    @Test
    fun `batch keeps explicit segment boundaries and defaults legacy points to false`() {
        val points = WalkValidation.validateBatch(
            listOf(
                // Legacy client payload: no startsNewSegment field.
                TrackPointInput(seq = 0, latitude = 0.0, longitude = 0.0),
                TrackPointInput(seq = 1, latitude = 0.0, longitude = 0.0, startsNewSegment = true),
                TrackPointInput(seq = 2, latitude = 0.0, longitude = 0.0, startsNewSegment = false),
                TrackPointInput(seq = 3, latitude = 0.0, longitude = 0.0, startsNewSegment = null),
            ),
            now,
        )

        assertEquals(listOf(false, true, false, false), points.map { it.startsNewSegment })
    }

    @Test
    fun `accuracy must be non negative and bounded`() {
        assertEquals(5.0, WalkValidation.validateBatch(
            listOf(TrackPointInput(seq = 0, latitude = 0.0, longitude = 0.0, accuracy = 5.0)),
            now,
        ).single().accuracy)

        assertFailsWith<ValidationException> {
            WalkValidation.validateBatch(
                listOf(TrackPointInput(seq = 0, latitude = 0.0, longitude = 0.0, accuracy = -1.0)),
                now,
            )
        }
        assertFailsWith<ValidationException> {
            WalkValidation.validateBatch(
                listOf(TrackPointInput(seq = 0, latitude = 0.0, longitude = 0.0, accuracy = 1e9)),
                now,
            )
        }
    }

    @Test
    fun `finish rejects negative distance and speed`() {
        val finish = WalkValidation.validateFinish(FinishWalkRequest(distanceKm = 2.5, avgSpeedKmh = 5.0))
        assertEquals(2.5, finish.distanceKm)
        assertEquals(5.0, finish.avgSpeedKmh)

        assertFailsWith<ValidationException> { WalkValidation.validateFinish(FinishWalkRequest(distanceKm = -1.0)) }
        assertFailsWith<ValidationException> { WalkValidation.validateFinish(FinishWalkRequest(avgSpeedKmh = -1.0)) }
        assertNull(WalkValidation.validateFinish(FinishWalkRequest()).distanceKm)
    }

    @Test
    fun `pagination is bounded`() {
        val page = WalkValidation.validatePage(limit = 50, offset = 10)
        assertEquals(50, page.limit)
        assertEquals(10, page.offset)

        assertFailsWith<ValidationException> { WalkValidation.validatePage(limit = 0, offset = 0) }
        assertFailsWith<ValidationException> { WalkValidation.validatePage(limit = 101, offset = 0) }
        assertFailsWith<ValidationException> { WalkValidation.validatePage(limit = 10, offset = -1) }
    }

    @Test
    fun `update title trims, clears blank and caps length`() {
        assertNull(WalkValidation.validateUpdate(UpdateWalkRequest()))
        assertNull(WalkValidation.validateUpdate(UpdateWalkRequest(title = null)))
        assertNull(WalkValidation.validateUpdate(UpdateWalkRequest(title = "   ")))
        assertEquals("Вечерняя", WalkValidation.validateUpdate(UpdateWalkRequest(title = "  Вечерняя  ")))
        assertEquals("x".repeat(120), WalkValidation.validateUpdate(UpdateWalkRequest(title = "x".repeat(120))))
        assertFailsWith<ValidationException> {
            WalkValidation.validateUpdate(UpdateWalkRequest(title = "x".repeat(121)))
        }
    }
}
