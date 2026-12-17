package com.walkingtogether.features.walks

import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrackQualityCalculatorTest {

    private val t0 = OffsetDateTime.parse("2026-05-01T09:00:00Z")

    private fun point(
        seq: Int,
        seconds: Long,
        latitude: Double,
        longitude: Double,
        accuracy: Double? = null,
    ) = WalkTrackPointRecord(
        seq = seq,
        latitude = latitude,
        longitude = longitude,
        recordedAt = t0.plusSeconds(seconds),
        accuracy = accuracy,
    )

    @Test
    fun `empty track has zero metrics and no accuracy stats`() {
        val quality = TrackQualityCalculator.calculate(walkId = 42, points = emptyList())

        assertEquals(42L, quality.walkId)
        assertEquals(0, quality.pointCount)
        assertEquals(0.0, quality.durationSeconds)
        assertEquals(0.0, quality.distanceMeters)
        assertEquals(0.0, quality.straightLineMeters)
        assertNull(quality.zigzagRatio)
        assertEquals(0.0, quality.maxGapSeconds)
        assertEquals(0, quality.gapsOver60s)
        assertEquals(0, quality.jumpCount)
        assertNull(quality.maxSpeedKmh)
        assertNull(quality.avgSpeedKmh)
        assertNull(quality.accuracy)
        assertEquals(0, quality.pointsOver20m)
        assertEquals(0, quality.pointsOver30m)
        assertEquals(0, quality.pointsWithoutAccuracy)
    }

    @Test
    fun `straight track has ratio one speed in kmh and accuracy stats`() {
        val quality = TrackQualityCalculator.calculate(
            walkId = 7,
            points = listOf(
                point(0, 0, 59.9, 30.3, accuracy = 4.0),
                point(1, 10, 59.9001, 30.3, accuracy = 8.0),
                point(2, 20, 59.9002, 30.3, accuracy = 12.0),
            ),
        )

        assertEquals(3, quality.pointCount)
        assertEquals(20.0, quality.durationSeconds, 1e-6)
        assertTrue(quality.distanceMeters in 22.0..22.6, "distance=${quality.distanceMeters}")
        assertEquals(quality.distanceMeters, quality.straightLineMeters, 1e-3)
        assertEquals(1.0, quality.zigzagRatio!!, 1e-9)
        assertEquals(4.0028, quality.maxSpeedKmh!!, 0.01)
        assertEquals(4.0028, quality.avgSpeedKmh!!, 0.01)
        assertEquals(0, quality.gapsOver60s)
        assertEquals(10.0, quality.maxGapSeconds, 1e-6)
        assertEquals(0, quality.jumpCount)

        val accuracy = assertNotNull(quality.accuracy)
        assertEquals(3, accuracy.count)
        assertEquals(8.0, accuracy.avgMeters, 1e-9)
        assertEquals(12.0, accuracy.p95Meters, 1e-9)
        assertEquals(12.0, accuracy.maxMeters, 1e-9)
        assertEquals(0, quality.pointsOver20m)
        assertEquals(0, quality.pointsOver30m)
        assertEquals(0, quality.pointsWithoutAccuracy)
    }

    @Test
    fun `jump and gap segments are counted independently`() {
        val quality = TrackQualityCalculator.calculate(
            walkId = 1,
            points = listOf(
                point(0, 0, 59.9, 30.3),
                point(1, 10, 59.9, 30.3001),
                // 0.0199 degrees of longitude at 59.9N is about 1.1 km in 10 s: ~400 km/h.
                point(2, 20, 59.9, 30.32),
                // Then a 90-second pause followed by a short normal segment.
                point(3, 110, 59.9, 30.3201),
            ),
        )

        assertEquals(4, quality.pointCount)
        assertEquals(110.0, quality.durationSeconds, 1e-6)
        assertEquals(1, quality.jumpCount)
        assertEquals(1, quality.gapsOver60s)
        assertEquals(90.0, quality.maxGapSeconds, 1e-6)
        assertTrue(quality.maxSpeedKmh!! > 200.0, "maxSpeed=${quality.maxSpeedKmh}")
        assertTrue(quality.zigzagRatio != null && quality.zigzagRatio!! > 1.0)
        assertNull(quality.accuracy)
        assertEquals(4, quality.pointsWithoutAccuracy)
        assertEquals(0, quality.pointsOver20m)
        assertEquals(0, quality.pointsOver30m)
    }

    @Test
    fun `accuracy stats use non-null values and nearest-rank p95`() {
        val points = (0..20).map { index ->
            point(
                seq = index,
                seconds = index * 10L,
                latitude = 59.9 + index * 0.00001,
                longitude = 30.3,
                // 20 sorted accuracies 2..21 plus one point with no accuracy at all.
                accuracy = if (index < 20) index + 2.0 else null,
            )
        }

        val quality = TrackQualityCalculator.calculate(walkId = 2, points = points)
        val accuracy = assertNotNull(quality.accuracy)

        assertEquals(21, quality.pointCount)
        assertEquals(1, quality.pointsWithoutAccuracy)
        assertEquals(20, accuracy.count)
        assertEquals(11.5, accuracy.avgMeters, 1e-9)
        // nearest-rank p95 for 20 values is the 19th sorted value: 2..21 -> 20.
        assertEquals(20.0, accuracy.p95Meters, 1e-9)
        assertEquals(21.0, accuracy.maxMeters, 1e-9)
        assertEquals(1, quality.pointsOver20m)
        assertEquals(0, quality.pointsOver30m)
    }

    @Test
    fun `single point has no speed or zigzag ratio`() {
        val quality = TrackQualityCalculator.calculate(
            walkId = 3,
            points = listOf(point(0, 0, 59.9, 30.3, accuracy = 35.0)),
        )

        assertEquals(1, quality.pointCount)
        assertEquals(0.0, quality.durationSeconds)
        assertEquals(0.0, quality.distanceMeters)
        assertEquals(0.0, quality.straightLineMeters)
        assertNull(quality.zigzagRatio)
        assertNull(quality.maxSpeedKmh)
        assertNull(quality.avgSpeedKmh)
        assertEquals(1, quality.pointsOver30m)
        assertEquals(1, quality.pointsOver20m)
        assertEquals(0, quality.pointsWithoutAccuracy)
        assertEquals(35.0, quality.accuracy!!.p95Meters, 1e-9)
    }
}
