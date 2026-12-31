package com.walkingtogether.features.walks

import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WalkMapMatchingPlannerTest {

    private val t0 = OffsetDateTime.parse("2026-05-01T09:00:00Z")

    private fun point(
        seq: Int,
        seconds: Long,
        latitude: Double = 59.9,
        longitude: Double = 30.3,
        accuracy: Double? = null,
    ) = WalkTrackPointRecord(
        seq = seq,
        latitude = latitude,
        longitude = longitude,
        recordedAt = t0.plusSeconds(seconds),
        accuracy = accuracy,
    )

    @Test
    fun `empty and single-point tracks produce no matching runs`() {
        assertTrue(WalkMapMatchingPlanner.plan(emptyList()).isEmpty())
        assertTrue(WalkMapMatchingPlanner.plan(listOf(point(0, 0))).isEmpty())
    }

    @Test
    fun `a moving gap over 60 seconds splits the track into separate runs`() {
        val runs = WalkMapMatchingPlanner.plan(
            listOf(
                point(0, 0),
                point(1, 10, longitude = 30.3001),
                // 70 s later, ~0.0059 degrees east: clearly moved, not a pause.
                point(2, 80, longitude = 30.3060),
                point(3, 90, longitude = 30.3061),
            )
        )

        assertEquals(2, runs.size)
        assertEquals(listOf(0, 1), runs[0].map { it.seq })
        assertEquals(listOf(2, 3), runs[1].map { it.seq })
    }

    @Test
    fun `a stationary pause over 60 seconds does not split the track`() {
        val runs = WalkMapMatchingPlanner.plan(
            listOf(
                point(0, 0),
                point(1, 10, longitude = 30.3001),
                // Stood still for 70 s: both endpoints are within ~0.6 m.
                point(2, 80, longitude = 30.30011),
                point(3, 90, longitude = 30.3002),
            )
        )

        assertEquals(1, runs.size)
        assertEquals(listOf(0, 1, 2, 3), runs[0].map { it.seq })
    }

    @Test
    fun `an impossible speed jump splits the track`() {
        val runs = WalkMapMatchingPlanner.plan(
            listOf(
                point(0, 0, longitude = 30.3),
                // ~0.7 degrees of longitude in 10 s: far above 200 km/h.
                point(1, 10, longitude = 31.0),
                point(2, 20, longitude = 31.0001),
            )
        )

        // The isolated first point cannot be matched and is skipped.
        assertEquals(1, runs.size)
        assertEquals(listOf(1, 2), runs[0].map { it.seq })
    }

    @Test
    fun `long continuous run is sampled evenly to the OSRM limit including endpoints`() {
        val points = (0 until 250).map { index ->
            point(index, index * 5L, latitude = 59.9 + index * 0.00001)
        }

        val runs = WalkMapMatchingPlanner.plan(points)

        assertEquals(1, runs.size)
        val sampled = runs.single()
        assertEquals(WalkMapMatchingPlanner.MAX_POINTS_PER_REQUEST, sampled.size)
        assertEquals(0, sampled.first().seq)
        assertEquals(249, sampled.last().seq)
        assertEquals(sampled.size, sampled.map { it.seq }.distinct().size)
        assertTrue(sampled.zipWithNext().all { (a, b) -> a.seq < b.seq })
    }

    @Test
    fun `short run is passed to the matcher unchanged`() {
        val run = listOf(point(0, 0, accuracy = 5.0), point(1, 5, accuracy = 8.0))
        assertEquals(run, WalkMapMatchingPlanner.sample(run))
    }
}
