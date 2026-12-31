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
        startsNewSegment: Boolean = false,
    ) = WalkTrackPointRecord(
        seq = seq,
        latitude = latitude,
        longitude = longitude,
        recordedAt = t0.plusSeconds(seconds),
        accuracy = accuracy,
        startsNewSegment = startsNewSegment,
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
    fun `explicit segment boundary splits the track before the marked point`() {
        val runs = WalkMapMatchingPlanner.plan(
            listOf(
                point(0, 0),
                point(1, 10, latitude = 59.9001),
                point(2, 20, latitude = 59.9002, startsNewSegment = true),
                point(3, 30, latitude = 59.9003),
            )
        )

        assertEquals(2, runs.size)
        assertEquals(listOf(0, 1), runs[0].map { it.seq })
        assertEquals(listOf(2, 3), runs[1].map { it.seq })
    }

    @Test
    fun `legacy points with startsNewSegment false keep a single run`() {
        val runs = WalkMapMatchingPlanner.plan(
            listOf(
                point(0, 0, startsNewSegment = false),
                point(1, 10, latitude = 59.9001, startsNewSegment = false),
                point(2, 20, latitude = 59.9002, startsNewSegment = false),
            )
        )

        assertEquals(1, runs.size)
        assertEquals(listOf(0, 1, 2), runs.single().map { it.seq })
    }

    @Test
    fun `first point marked as a segment start does not create an empty leading run`() {
        val runs = WalkMapMatchingPlanner.plan(
            listOf(
                point(0, 0, startsNewSegment = true),
                point(1, 10, latitude = 59.9001),
                point(2, 20, latitude = 59.9002),
            )
        )

        assertEquals(1, runs.size)
        assertEquals(listOf(0, 1, 2), runs.single().map { it.seq })
    }

    @Test
    fun `boundary on the second point drops the isolated first run`() {
        val runs = WalkMapMatchingPlanner.plan(
            listOf(
                point(0, 0),
                point(1, 10, latitude = 59.9001, startsNewSegment = true),
                point(2, 20, latitude = 59.9002),
            )
        )

        // A one-point run cannot be matched; the marked point starts the next run.
        assertEquals(1, runs.size)
        assertEquals(listOf(1, 2), runs.single().map { it.seq })
    }

    @Test
    fun `explicit boundary still combines with the pause and jump rules`() {
        val runs = WalkMapMatchingPlanner.plan(
            listOf(
                point(0, 0),
                point(1, 10, longitude = 30.3001),
                // Explicit boundary plus a moving 70 s gap: still a single split.
                point(2, 80, longitude = 30.3060, startsNewSegment = true),
                point(3, 90, longitude = 30.3061),
                // Stationary pause (>60 s, within 50 m) stays bridged by default.
                point(4, 160, longitude = 30.30611),
            )
        )

        assertEquals(2, runs.size)
        assertEquals(listOf(0, 1), runs[0].map { it.seq })
        assertEquals(listOf(2, 3, 4), runs[1].map { it.seq })
    }

    @Test
    fun `each explicit segment is sampled independently within the OSRM limit`() {
        val points = (0 until 240).map { index ->
            point(
                seq = index,
                seconds = index * 5L,
                latitude = 59.9 + index * 0.00001,
                startsNewSegment = index == 120,
            )
        }

        val runs = WalkMapMatchingPlanner.plan(points)

        assertEquals(2, runs.size)
        assertEquals(60, runs[0].size)
        assertEquals(60, runs[1].size)
        assertEquals(listOf(0, 119), listOf(runs[0].first().seq, runs[0].last().seq))
        assertEquals(listOf(120, 239), listOf(runs[1].first().seq, runs[1].last().seq))
        assertTrue(runs.all { it.size <= WalkMapMatchingPlanner.MAX_POINTS_PER_REQUEST })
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
