package com.walkingtogether.features.walks

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class OsrmFootMapMatcherTest {

    private val matcher = OsrmFootMapMatcher("http://osrm:5000/")

    private fun input(
        latitude: Double,
        longitude: Double,
        timeMillis: Long,
        accuracy: Double? = null,
    ) = MapMatchInputPoint(latitude, longitude, timeMillis, accuracy)

    @Test
    fun `url uses lon lat order foot profile geojson and radiuses`() {
        val url = matcher.buildUrl(
            listOf(
                input(59.9, 30.3, 0, accuracy = 5.0),
                input(59.91, 30.31, 1_000, accuracy = null),
            )
        )

        assertTrue(
            url.startsWith(
                "http://osrm:5000/match/v1/foot/30.300000,59.900000;30.310000,59.910000?"
            ),
            url,
        )
        assertTrue(url.contains("geometries=geojson"), url)
        assertTrue(url.contains("overview=full"), url)
        assertTrue(url.contains("gaps=ignore"), url)
        assertTrue(url.contains("tidy=false"), url)
        // accuracy=5 -> 10 m (minimum), null -> default 15 m.
        assertTrue(url.endsWith("radiuses=10.0;15.0"), url)
    }

    @Test
    fun `radius heuristic widens for noisy points and is bounded`() {
        assertEquals(10.0, matcher.radiusMeters(5.0))
        assertEquals(20.0, matcher.radiusMeters(20.0))
        assertEquals(20.0, matcher.radiusMeters(30.0))
        assertEquals(20.0, matcher.radiusMeters(500.0))
        assertEquals(15.0, matcher.radiusMeters(null))
        assertEquals(15.0, matcher.radiusMeters(-1.0))
        assertEquals(15.0, matcher.radiusMeters(Double.NaN))
    }

    @Test
    fun `response geometry is resampled to road vertices and timestamps interpolate by distance`() {
        val points = listOf(
            input(59.9, 30.3, 0),
            input(59.9, 30.3002, 10_000),
            input(59.9, 30.3004, 25_000),
        )
        val body = """
            {
              "code":"Ok",
              "matchings":[{
                "confidence":0.97,
                "geometry":{"coordinates":[[30.3,59.9],[30.3001,59.9],[30.3002,59.9],[30.3004,59.9]]}
              }],
              "tracepoints":[
                {"location":[30.3,59.9],"matchings_index":0,"waypoint_index":0},
                {"location":[30.3002,59.9],"matchings_index":0,"waypoint_index":1},
                {"location":[30.3004,59.9],"matchings_index":0,"waypoint_index":2}
              ]
            }
        """.trimIndent()

        val runs = matcher.parseResponse(body, points)

        assertEquals(1, runs.size)
        val run = runs.single()
        assertEquals(0.97, run.confidence, 1e-9)
        assertEquals(4, run.samples.size)
        assertEquals(listOf(30.3, 30.3001, 30.3002, 30.3004), run.samples.map { it.longitude })
        assertEquals(0L, run.samples[0].timeMillis)
        assertEquals(10_000L, run.samples[2].timeMillis)
        assertEquals(25_000L, run.samples[3].timeMillis)
        // One intermediate road vertex is halfway to the second tracepoint by distance.
        assertTrue(run.samples[1].timeMillis in 4_500L..5_500L, "${run.samples[1].timeMillis}")
        assertTrue(run.samples.zipWithNext().all { (a, b) -> a.timeMillis <= b.timeMillis })
    }

    @Test
    fun `null tracepoints are ignored and the surrounding segment is interpolated`() {
        val points = listOf(
            input(59.9, 30.3, 0),
            input(59.9, 30.3002, 10_000),
            input(59.9, 30.3004, 25_000),
        )
        val body = """
            {
              "code":"Ok",
              "matchings":[{"confidence":0.8,"geometry":{"coordinates":[[30.3,59.9],[30.3001,59.9],[30.3002,59.9],[30.3004,59.9]]}}],
              "tracepoints":[
                {"location":[30.3,59.9],"matchings_index":0,"waypoint_index":0},
                null,
                {"location":[30.3004,59.9],"matchings_index":0,"waypoint_index":1}
              ]
            }
        """.trimIndent()

        val run = matcher.parseResponse(body, points).single()

        assertEquals(0L, run.samples.first().timeMillis)
        assertEquals(25_000L, run.samples.last().timeMillis)
        assertTrue(run.samples[1].timeMillis in 6_000L..6_500L)
        assertTrue(run.samples[2].timeMillis in 12_000L..13_000L)
    }

    @Test
    fun `multiple matchings are returned with their own tracepoint groups`() {
        val points = listOf(
            input(59.9, 30.3, 0),
            input(59.9, 30.3002, 10_000),
            input(59.9, 30.3004, 25_000),
        )
        val body = """
            {
              "code":"Ok",
              "matchings":[
                {"confidence":0.9,"geometry":{"coordinates":[[30.3,59.9],[30.3001,59.9],[30.3002,59.9]]}},
                {"confidence":0.7,"geometry":{"coordinates":[[30.3002,59.9],[30.3004,59.9]]}}
              ],
              "tracepoints":[
                {"location":[30.3,59.9],"matchings_index":0,"waypoint_index":0},
                {"location":[30.3002,59.9],"matchings_index":0,"waypoint_index":1},
                {"location":[30.3004,59.9],"matchings_index":1,"waypoint_index":0}
              ]
            }
        """.trimIndent()

        val runs = matcher.parseResponse(body, points)

        assertEquals(2, runs.size)
        assertEquals(0.9, runs[0].confidence, 1e-9)
        assertEquals(0.7, runs[1].confidence, 1e-9)
        assertEquals(3, runs[0].samples.size)
        assertEquals(2, runs[1].samples.size)
    }

    @Test
    fun `no match is an empty result and malformed response is an error`() {
        assertTrue(
            matcher.parseResponse(
                """{"code":"NoMatch","matchings":[],"tracepoints":[]}""",
                listOf(input(59.9, 30.3, 0), input(59.9, 30.3001, 1_000)),
            ).isEmpty()
        )
        // A 400 NoSegment body has the same shape (message + code, no matchings).
        assertTrue(
            matcher.parseResponse(
                """{"message":"Could not find a matching segment for any coordinate.","code":"NoSegment"}""",
                listOf(input(59.9, 30.3, 0), input(59.9, 30.3001, 1_000)),
            ).isEmpty()
        )
        assertFailsWith<MapMatchingException> {
            matcher.parseResponse("not json", listOf(input(59.9, 30.3, 0), input(59.9, 30.3001, 1_000)))
        }
        assertFailsWith<MapMatchingException> {
            matcher.parseResponse(
                """{"code":"InvalidOptions"}""",
                listOf(input(59.9, 30.3, 0), input(59.9, 30.3001, 1_000)),
            )
        }
    }
}
