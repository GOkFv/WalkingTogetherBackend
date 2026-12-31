package com.walkingtogether.features.walks

import com.walkingtogether.features.array
import com.walkingtogether.features.bearer
import com.walkingtogether.features.bool
import com.walkingtogether.features.decimal
import com.walkingtogether.features.domainJwtService
import com.walkingtogether.features.installDomainApp
import com.walkingtogether.features.jsonOf
import com.walkingtogether.features.number
import com.walkingtogether.features.obj
import com.walkingtogether.features.text
import com.walkingtogether.features.routes.InMemoryRouteRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import java.time.Instant

class WalkApiTest {

    private val jwtService = domainJwtService()
    private val aliceToken = jwtService.generateToken(1L)
    private val bobToken = jwtService.generateToken(2L)

    private val routeRepository = InMemoryRouteRepository(usernames = mapOf(1L to "alice", 2L to "bob"))
    private val walkRepository = InMemoryWalkRepository()

    private fun ApplicationTestBuilder.installApp(walkMapMatcher: WalkMapMatcher? = null) =
        installDomainApp(jwtService, routeRepository, walkRepository, walkMapMatcher = walkMapMatcher)

    private suspend fun HttpClient.startWalk(
        token: String = aliceToken,
        body: String = """{"mode":"walk","title":"Вечерняя прогулка"}""",
    ): Long {
        val response = post("/api/v1/walks") {
            bearer(token)
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        return jsonOf(response.bodyAsText()).number("id")
    }

    @Test
    fun `start walk returns 201 in progress with server timestamp`() = testApplication {
        installApp()

        val response = client.post("/api/v1/walks") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{"mode":"walk","title":"Вечерняя прогулка"}""")
        }

        assertEquals(HttpStatusCode.Created, response.status)
        val json = jsonOf(response.bodyAsText())
        assertEquals(1L, json.number("id"))
        assertEquals(1L, json.number("userId"))
        assertEquals("WALK", json.text("mode"))
        assertEquals("IN_PROGRESS", json.text("status"))
        assertEquals("Вечерняя прогулка", json.text("title"))
        assertEquals(0.0, json.decimal("distanceKm"))
        assertTrue(json.text("startedAt").isNotEmpty())
        assertTrue(!json.containsKey("finishedAt"))
    }

    @Test
    fun `track point batch deduplicates by walk and seq`() = testApplication {
        installApp()
        val id = client.startWalk()

        val first = client.post("/api/v1/walks/$id/track-points:batch") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody(
                """
                {"points":[
                  {"seq":0,"latitude":55.750,"longitude":37.610,"recordedAt":"2026-05-01T09:00:00Z","accuracy":5.0},
                  {"seq":1,"latitude":55.751,"longitude":37.611},
                  {"seq":2,"latitude":55.752,"longitude":37.612}
                ]}
                """.trimIndent(),
            )
        }
        assertEquals(HttpStatusCode.OK, first.status)
        val firstJson = jsonOf(first.bodyAsText())
        assertEquals(3L, firstJson.number("inserted"))
        assertEquals(0L, firstJson.number("duplicates"))

        val second = client.post("/api/v1/walks/$id/track-points:batch") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody(
                """
                {"points":[
                  {"seq":0,"latitude":55.750,"longitude":37.610},
                  {"seq":1,"latitude":55.751,"longitude":37.611},
                  {"seq":2,"latitude":55.752,"longitude":37.612},
                  {"seq":3,"latitude":55.753,"longitude":37.613}
                ]}
                """.trimIndent(),
            )
        }
        assertEquals(HttpStatusCode.OK, second.status)
        val secondJson = jsonOf(second.bodyAsText())
        assertEquals(1L, secondJson.number("inserted"))
        assertEquals(3L, secondJson.number("duplicates"))
        assertEquals(4, walkRepository.trackPointCount(id))
    }

    @Test
    fun `finish walk returns finished walk and history contains it`() = testApplication {
        installApp()
        val id = client.startWalk()
        val secondId = client.startWalk(body = """{"mode":"run"}""")

        val finish = client.patch("/api/v1/walks/$id/finish") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{"distanceKm":2.5,"avgSpeedKmh":5.4}""")
        }
        assertEquals(HttpStatusCode.OK, finish.status)
        val json = jsonOf(finish.bodyAsText())
        assertEquals("FINISHED", json.text("status"))
        assertEquals(2.5, json.decimal("distanceKm"))
        assertEquals(5.4, json.decimal("avgSpeedKmh"))
        assertTrue(json.text("finishedAt").isNotEmpty())

        val history = client.get("/api/v1/walks") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, history.status)
        val historyJson = jsonOf(history.bodyAsText())
        assertEquals(2L, historyJson.number("total"))
        val items = historyJson.array("items")
        assertEquals(2, items.size)
        // started_at DESC: the most recently started walk comes first
        assertEquals(secondId, items[0].jsonObject.number("id"))
        assertEquals("FINISHED", items[1].jsonObject.text("status"))

        val page = client.get("/api/v1/walks") {
            bearer(aliceToken)
            parameter("limit", 1)
            parameter("offset", 1)
        }
        val pageJson = jsonOf(page.bodyAsText())
        assertEquals(2L, pageJson.number("total"))
        assertEquals(1L, pageJson.number("limit"))
        assertEquals(1L, pageJson.number("offset"))
        assertEquals(1, pageJson.array("items").size)

        val badLimit = client.get("/api/v1/walks") {
            bearer(aliceToken)
            parameter("limit", 0)
        }
        assertEquals(HttpStatusCode.BadRequest, badLimit.status)
    }

    @Test
    fun `finish is idempotent`() = testApplication {
        installApp()
        val id = client.startWalk()

        client.patch("/api/v1/walks/$id/finish") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{"distanceKm":1.5}""")
        }
        val again = client.patch("/api/v1/walks/$id/finish") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("{}")
        }

        assertEquals(HttpStatusCode.OK, again.status)
        val json = jsonOf(again.bodyAsText())
        assertEquals("FINISHED", json.text("status"))
        assertEquals(1.5, json.decimal("distanceKm"))
    }

    @Test
    fun `non-owner cannot finish or upload track points`() = testApplication {
        installApp()
        val id = client.startWalk()

        val finish = client.patch("/api/v1/walks/$id/finish") {
            bearer(bobToken)
            contentType(ContentType.Application.Json)
            setBody("{}")
        }
        assertEquals(HttpStatusCode.Forbidden, finish.status)
        assertEquals("forbidden", jsonOf(finish.bodyAsText()).text("error"))

        val batch = client.post("/api/v1/walks/$id/track-points:batch") {
            bearer(bobToken)
            contentType(ContentType.Application.Json)
            setBody("""{"points":[]}""")
        }
        assertEquals(HttpStatusCode.Forbidden, batch.status)
        assertEquals(0, walkRepository.trackPointCount(id))

        val unknown = client.patch("/api/v1/walks/999/finish") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("{}")
        }
        assertEquals(HttpStatusCode.NotFound, unknown.status)
    }

    @Test
    fun `invalid walk payloads return 400`() = testApplication {
        installApp()
        val id = client.startWalk()

        val tooManyPoints = (0 until 501).joinToString(",") {
            """{"seq":$it,"latitude":55.7,"longitude":37.6}"""
        }
        val overLimit = client.post("/api/v1/walks/$id/track-points:batch") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{"points":[$tooManyPoints]}""")
        }
        assertEquals(HttpStatusCode.BadRequest, overLimit.status)
        assertEquals("validation_error", jsonOf(overLimit.bodyAsText()).text("error"))

        val invalidBatches = listOf(
            """{"points":[{"seq":0,"latitude":91,"longitude":37.6}]}""",
            """{"points":[{"seq":0,"latitude":55.7,"longitude":-181}]}""",
            """{"points":[{"seq":-1,"latitude":55.7,"longitude":37.6}]}""",
            """{"points":[{"seq":0,"latitude":55.7,"longitude":37.6,"recordedAt":"nope"}]}""",
            """{"points":[{"seq":0,"latitude":55.7,"longitude":37.6,"accuracy":-1}]}""",
            """{"points":[{"latitude":55.7,"longitude":37.6}]}""",
        )
        invalidBatches.forEach { batch ->
            val response = client.post("/api/v1/walks/$id/track-points:batch") {
                bearer(aliceToken)
                contentType(ContentType.Application.Json)
                setBody(batch)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status, "body: $batch")
        }

        val negativeDistance = client.patch("/api/v1/walks/$id/finish") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{"distanceKm":-2.0}""")
        }
        assertEquals(HttpStatusCode.BadRequest, negativeDistance.status)

        val badRouteId = client.post("/api/v1/walks") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{"routeId":0}""")
        }
        assertEquals(HttpStatusCode.BadRequest, badRouteId.status)
    }

    @Test
    fun `walks history is private per user`() = testApplication {
        installApp()
        client.startWalk()

        val bobHistory = client.get("/api/v1/walks") { bearer(bobToken) }
        assertEquals(HttpStatusCode.OK, bobHistory.status)
        val json = jsonOf(bobHistory.bodyAsText())
        assertEquals(0L, json.number("total"))
        assertEquals(0, json.array("items").size)
    }

    // -----------------------------------------------------------------------
    // PATCH /walks/{id} — title
    // -----------------------------------------------------------------------

    @Test
    fun `patch walk title trims no-ops on null and clears on blank`() = testApplication {
        installApp()
        val id = client.startWalk()

        val patched = client.patch("/api/v1/walks/$id") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{"title":"  Новая прогулка  "}""")
        }
        assertEquals(HttpStatusCode.OK, patched.status, patched.bodyAsText())
        val patchedJson = jsonOf(patched.bodyAsText())
        assertEquals("Новая прогулка", patchedJson.text("title"))
        assertEquals(2L, patchedJson.number("version"))

        // Omitted field and explicit null both mean "leave the title unchanged".
        listOf("{}", """{"title":null}""").forEach { body ->
            val noOp = client.patch("/api/v1/walks/$id") {
                bearer(aliceToken)
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            assertEquals(HttpStatusCode.OK, noOp.status, noOp.bodyAsText())
            val noOpJson = jsonOf(noOp.bodyAsText())
            assertEquals("Новая прогулка", noOpJson.text("title"), "body: $body")
            assertEquals(2L, noOpJson.number("version"), "no-op must not bump version")
        }

        // A blank/whitespace title clears the optional title.
        val cleared = client.patch("/api/v1/walks/$id") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{"title":"   "}""")
        }
        assertEquals(HttpStatusCode.OK, cleared.status, cleared.bodyAsText())
        val clearedJson = jsonOf(cleared.bodyAsText())
        assertTrue(!clearedJson.containsKey("title"))
        assertEquals(3L, clearedJson.number("version"))
        assertEquals(1L, walkRepository.countByUser(1L))
    }

    @Test
    fun `patch walk title enforces ownership validation and soft delete`() = testApplication {
        installApp()
        val id = client.startWalk()

        val tooLong = client.patch("/api/v1/walks/$id") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{"title":"${"x".repeat(121)}"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, tooLong.status, tooLong.bodyAsText())
        assertEquals("validation_error", jsonOf(tooLong.bodyAsText()).text("error"))

        val foreign = client.patch("/api/v1/walks/$id") {
            bearer(bobToken)
            contentType(ContentType.Application.Json)
            setBody("""{"title":"hijack"}""")
        }
        assertEquals(HttpStatusCode.Forbidden, foreign.status, foreign.bodyAsText())
        assertEquals("Вечерняя прогулка", walkRepository.storedWalk(id)?.title)

        val unknown = client.patch("/api/v1/walks/999") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{"title":"x"}""")
        }
        assertEquals(HttpStatusCode.NotFound, unknown.status, unknown.bodyAsText())

        assertEquals(
            HttpStatusCode.NoContent,
            client.delete("/api/v1/walks/$id") { bearer(aliceToken) }.status,
        )
        val afterDelete = client.patch("/api/v1/walks/$id") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{"title":"after delete"}""")
        }
        assertEquals(HttpStatusCode.NotFound, afterDelete.status, afterDelete.bodyAsText())
    }

    // -----------------------------------------------------------------------
    // DELETE /walks/{id}
    // -----------------------------------------------------------------------

    @Test
    fun `delete walk soft deletes hides it from history and rejects repeats`() = testApplication {
        installApp()
        val id = client.startWalk()
        val keptId = client.startWalk(body = """{"mode":"run","title":"Оставить"}""")

        val deleted = client.delete("/api/v1/walks/$id") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NoContent, deleted.status, deleted.bodyAsText())
        assertTrue(walkRepository.isDeleted(id))
        assertEquals(2, walkRepository.storedWalk(id)?.version)

        val foreign = client.delete("/api/v1/walks/$keptId") { bearer(bobToken) }
        assertEquals(HttpStatusCode.Forbidden, foreign.status, foreign.bodyAsText())

        val repeat = client.delete("/api/v1/walks/$id") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NotFound, repeat.status, repeat.bodyAsText())

        val unknown = client.delete("/api/v1/walks/999") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NotFound, unknown.status, unknown.bodyAsText())

        val history = client.get("/api/v1/walks") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, history.status)
        val historyJson = jsonOf(history.bodyAsText())
        assertEquals(1L, historyJson.number("total"))
        val items = historyJson.array("items")
        assertEquals(1, items.size)
        assertEquals(keptId, items[0].jsonObject.number("id"))

        val deletedPoints = client.get("/api/v1/walks/$id/track-points") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NotFound, deletedPoints.status, deletedPoints.bodyAsText())

        val deletedFinish = client.patch("/api/v1/walks/$id/finish") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("{}")
        }
        assertEquals(HttpStatusCode.NotFound, deletedFinish.status, deletedFinish.bodyAsText())

        val deletedBatch = client.post("/api/v1/walks/$id/track-points:batch") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{"points":[]}""")
        }
        assertEquals(HttpStatusCode.NotFound, deletedBatch.status, deletedBatch.bodyAsText())
    }

    // -----------------------------------------------------------------------
    // GET /walks/{id}/track-points
    // -----------------------------------------------------------------------

    @Test
    fun `track points are returned ordered by seq with timestamp and accuracy`() = testApplication {
        installApp()
        val id = client.startWalk()

        val upload = client.post("/api/v1/walks/$id/track-points:batch") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody(
                """
                {"points":[
                  {"seq":2,"latitude":55.752,"longitude":37.612,"recordedAt":"2026-05-01T09:00:10Z"},
                  {"seq":0,"latitude":55.750,"longitude":37.610,"recordedAt":"2026-05-01T09:00:05Z","accuracy":5.0},
                  {"seq":1,"latitude":55.751,"longitude":37.611}
                ]}
                """.trimIndent(),
            )
        }
        assertEquals(HttpStatusCode.OK, upload.status, upload.bodyAsText())

        val response = client.get("/api/v1/walks/$id/track-points") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        val items = jsonOf(response.bodyAsText()).array("items")
        assertEquals(3, items.size)
        assertEquals(listOf(0L, 1L, 2L), items.map { it.jsonObject.number("seq") })
        assertEquals(listOf(55.750, 55.751, 55.752), items.map { it.jsonObject.decimal("latitude") })
        assertEquals("2026-05-01T09:00:05Z", items[0].jsonObject.text("recordedAt"))
        assertEquals("2026-05-01T09:00:10Z", items[2].jsonObject.text("recordedAt"))
        assertEquals(5.0, items[0].jsonObject.decimal("accuracy"))
        assertTrue(items[1].jsonObject.text("recordedAt").isNotEmpty())
        assertTrue(!items[1].jsonObject.containsKey("accuracy"))
    }

    @Test
    fun `track points store explicit segment boundaries and serialize false for legacy points`() =
        testApplication {
            installApp()
            val id = client.startWalk()

            val upload = client.post("/api/v1/walks/$id/track-points:batch") {
                bearer(aliceToken)
                contentType(ContentType.Application.Json)
                setBody(
                    """
                    {"points":[
                      {"seq":0,"latitude":55.750,"longitude":37.610,"recordedAt":"2026-05-01T09:00:00Z"},
                      {"seq":1,"latitude":55.751,"longitude":37.611,"recordedAt":"2026-05-01T09:00:10Z","startsNewSegment":true},
                      {"seq":2,"latitude":55.752,"longitude":37.612,"recordedAt":"2026-05-01T09:00:20Z","startsNewSegment":false},
                      {"seq":3,"latitude":55.753,"longitude":37.613,"recordedAt":"2026-05-01T09:00:30Z","startsNewSegment":null}
                    ]}
                    """.trimIndent(),
                )
            }
            assertEquals(HttpStatusCode.OK, upload.status, upload.bodyAsText())
            assertEquals(4L, jsonOf(upload.bodyAsText()).number("inserted"))

            val response = client.get("/api/v1/walks/$id/track-points") { bearer(aliceToken) }
            assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
            val items = jsonOf(response.bodyAsText()).array("items")
            assertEquals(4, items.size)
            // Present as a JSON boolean on every point, including legacy rows/clients.
            assertTrue(items.all { it.jsonObject.containsKey("startsNewSegment") })
            assertEquals(
                listOf(false, true, false, false),
                items.map { it.jsonObject.bool("startsNewSegment") },
            )
            assertEquals(listOf(0L, 1L, 2L, 3L), items.map { it.jsonObject.number("seq") })
        }

    @Test
    fun `matched track splits runs before an explicitly marked segment start`() = testApplication {
        val seen = mutableListOf<List<MapMatchInputPoint>>()
        val fakeMatcher = WalkMapMatcher { points ->
            seen += points
            listOf(
                MapMatchRun(
                    samples = points.map {
                        MapMatchSample(
                            latitude = it.latitude,
                            longitude = it.longitude,
                            timeMillis = it.timeMillis,
                        )
                    },
                    confidence = 0.9,
                )
            )
        }
        installApp(walkMapMatcher = fakeMatcher)
        val id = client.startWalk()
        val upload = client.post("/api/v1/walks/$id/track-points:batch") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody(
                """
                {"points":[
                  {"seq":0,"latitude":55.7500,"longitude":37.6100,"recordedAt":"2026-05-01T09:00:00Z"},
                  {"seq":1,"latitude":55.7501,"longitude":37.6101,"recordedAt":"2026-05-01T09:00:10Z"},
                  {"seq":2,"latitude":55.7502,"longitude":37.6102,"recordedAt":"2026-05-01T09:00:20Z","startsNewSegment":true},
                  {"seq":3,"latitude":55.7503,"longitude":37.6103,"recordedAt":"2026-05-01T09:00:30Z"}
                ]}
                """.trimIndent(),
            )
        }
        assertEquals(HttpStatusCode.OK, upload.status, upload.bodyAsText())

        val response = client.get("/api/v1/walks/$id/matched-track") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        val json = jsonOf(response.bodyAsText())
        assertEquals(4L, json.number("sourcePointCount"))
        val runs = json.array("runs")
        assertEquals(2, runs.size)
        assertEquals(2, runs[0].jsonObject.array("samples").size)
        assertEquals(2, runs[1].jsonObject.array("samples").size)

        // Without the explicit boundary this smooth track would be a single OSRM request.
        assertEquals(2, seen.size)
        assertEquals(listOf(2, 2), seen.map { it.size })
        assertEquals(
            Instant.parse("2026-05-01T09:00:00Z").toEpochMilli(),
            seen[0].first().timeMillis,
        )
        assertEquals(
            Instant.parse("2026-05-01T09:00:20Z").toEpochMilli(),
            seen[1].first().timeMillis,
        )
    }

    @Test
    fun `track points are owner only and empty for a fresh walk`() = testApplication {
        installApp()
        val id = client.startWalk()
        val otherId = client.startWalk(body = """{"mode":"run"}""")

        val empty = client.get("/api/v1/walks/$otherId/track-points") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, empty.status, empty.bodyAsText())
        assertEquals(0, jsonOf(empty.bodyAsText()).array("items").size)

        val foreign = client.get("/api/v1/walks/$id/track-points") { bearer(bobToken) }
        assertEquals(HttpStatusCode.Forbidden, foreign.status, foreign.bodyAsText())
        assertEquals("forbidden", jsonOf(foreign.bodyAsText()).text("error"))

        val unknown = client.get("/api/v1/walks/999/track-points") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NotFound, unknown.status, unknown.bodyAsText())
    }

    // -----------------------------------------------------------------------
    // GET /walks/{id}/quality
    // -----------------------------------------------------------------------

    @Test
    fun `walk quality reports accuracy timing and zigzag for the owner`() = testApplication {
        installApp()
        val id = client.startWalk()

        val empty = client.get("/api/v1/walks/$id/quality") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, empty.status, empty.bodyAsText())
        val emptyJson = jsonOf(empty.bodyAsText())
        assertEquals(id, emptyJson.number("walkId"))
        assertEquals(0L, emptyJson.number("pointCount"))
        assertEquals(0.0, emptyJson.decimal("distanceMeters"))
        assertTrue(!emptyJson.containsKey("accuracy"))
        assertTrue(!emptyJson.containsKey("zigzagRatio"))

        val upload = client.post("/api/v1/walks/$id/track-points:batch") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody(
                """
                {"points":[
                  {"seq":0,"latitude":55.7500,"longitude":37.6100,"recordedAt":"2026-05-01T09:00:00Z","accuracy":5.0},
                  {"seq":1,"latitude":55.7501,"longitude":37.6100,"recordedAt":"2026-05-01T09:00:10Z","accuracy":25.0},
                  {"seq":2,"latitude":55.7502,"longitude":37.6101,"recordedAt":"2026-05-01T09:00:25Z","accuracy":35.0}
                ]}
                """.trimIndent(),
            )
        }
        assertEquals(HttpStatusCode.OK, upload.status, upload.bodyAsText())

        val response = client.get("/api/v1/walks/$id/quality") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        val json = jsonOf(response.bodyAsText())
        assertEquals(id, json.number("walkId"))
        assertEquals(3L, json.number("pointCount"))
        assertEquals(25.0, json.decimal("durationSeconds"), 1e-6)
        assertTrue(json.decimal("distanceMeters") > 20.0)
        assertEquals(json.decimal("distanceMeters"), json.decimal("straightLineMeters"), 2.0)
        assertTrue(json.decimal("zigzagRatio") >= 1.0)
        assertEquals(15.0, json.decimal("maxGapSeconds"), 1e-6)
        assertEquals(0L, json.number("gapsOver60s"))
        assertEquals(0L, json.number("jumpCount"))
        assertTrue(json.decimal("maxSpeedKmh") > 0.0)
        assertTrue(json.decimal("avgSpeedKmh") > 0.0)
        assertEquals(0L, json.number("pointsWithoutAccuracy"))
        assertEquals(2L, json.number("pointsOver20m"))
        assertEquals(1L, json.number("pointsOver30m"))
        val accuracy = json.obj("accuracy")
        assertEquals(3L, accuracy.number("count"))
        assertEquals((5.0 + 25.0 + 35.0) / 3.0, accuracy.decimal("avgMeters"), 1e-9)
        assertEquals(35.0, accuracy.decimal("maxMeters"), 1e-9)
        assertEquals(35.0, accuracy.decimal("p95Meters"), 1e-9)
    }

    @Test
    fun `walk quality is owner only and hidden after delete`() = testApplication {
        installApp()
        val id = client.startWalk()

        val foreign = client.get("/api/v1/walks/$id/quality") { bearer(bobToken) }
        assertEquals(HttpStatusCode.Forbidden, foreign.status, foreign.bodyAsText())
        assertEquals("forbidden", jsonOf(foreign.bodyAsText()).text("error"))

        val unknown = client.get("/api/v1/walks/999/quality") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NotFound, unknown.status, unknown.bodyAsText())

        client.delete("/api/v1/walks/$id") { bearer(aliceToken) }
        val deleted = client.get("/api/v1/walks/$id/quality") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NotFound, deleted.status, deleted.bodyAsText())
    }

    // -----------------------------------------------------------------------
    // GET /walks/{id}/matched-track
    // -----------------------------------------------------------------------

    @Test
    fun `matched track returns snapped geometry with source timestamps`() = testApplication {
        val seen = mutableListOf<List<MapMatchInputPoint>>()
        val fakeMatcher = WalkMapMatcher { points ->
            seen += points
            listOf(
                MapMatchRun(
                    samples = points.map {
                        MapMatchSample(
                            latitude = it.latitude + 0.0002,
                            longitude = it.longitude + 0.0003,
                            timeMillis = it.timeMillis,
                        )
                    },
                    confidence = 0.91,
                )
            )
        }
        installApp(walkMapMatcher = fakeMatcher)
        val id = client.startWalk()
        val upload = client.post("/api/v1/walks/$id/track-points:batch") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody(
                """
                {"points":[
                  {"seq":0,"latitude":55.7500,"longitude":37.6100,"recordedAt":"2026-05-01T09:00:00Z","accuracy":5.0},
                  {"seq":1,"latitude":55.7501,"longitude":37.6101,"recordedAt":"2026-05-01T09:00:10Z"},
                  {"seq":2,"latitude":55.7502,"longitude":37.6102,"recordedAt":"2026-05-01T09:00:25Z"}
                ]}
                """.trimIndent(),
            )
        }
        assertEquals(HttpStatusCode.OK, upload.status, upload.bodyAsText())

        val response = client.get("/api/v1/walks/$id/matched-track") { bearer(aliceToken) }

        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        val json = jsonOf(response.bodyAsText())
        assertEquals(id, json.number("walkId"))
        assertEquals(3L, json.number("sourcePointCount"))
        val runs = json.array("runs")
        assertEquals(1, runs.size)
        val run = runs.first().jsonObject
        assertEquals(0.91, run.decimal("confidence"), 1e-9)
        val samples = run.array("samples")
        assertEquals(3, samples.size)
        assertEquals(55.7502, samples[0].jsonObject.decimal("latitude"), 1e-9)
        assertEquals(37.6103, samples[0].jsonObject.decimal("longitude"), 1e-9)
        assertEquals(
            Instant.parse("2026-05-01T09:00:00Z").toEpochMilli(),
            samples[0].jsonObject.number("timeMillis"),
        )
        assertEquals(
            Instant.parse("2026-05-01T09:00:25Z").toEpochMilli(),
            samples[2].jsonObject.number("timeMillis"),
        )

        val sent = seen.single()
        assertEquals(3, sent.size)
        assertEquals(55.7500, sent[0].latitude, 1e-9)
        assertEquals(5.0, sent[0].accuracyMeters!!, 1e-9)
        assertEquals(Instant.parse("2026-05-01T09:00:00Z").toEpochMilli(), sent[0].timeMillis)

        // Matching is derived data only: the stored track is unchanged.
        val original = client.get("/api/v1/walks/$id/track-points") { bearer(aliceToken) }
        assertEquals(
            55.7500,
            jsonOf(original.bodyAsText()).array("items")[0].jsonObject.decimal("latitude"),
            1e-9,
        )

        val foreign = client.get("/api/v1/walks/$id/matched-track") { bearer(bobToken) }
        assertEquals(HttpStatusCode.Forbidden, foreign.status, foreign.bodyAsText())
        val unknown = client.get("/api/v1/walks/999/matched-track") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NotFound, unknown.status, unknown.bodyAsText())
    }

    @Test
    fun `matched track is 503 when OSRM is not configured or unavailable`() = testApplication {
        installApp()
        val id = client.startWalk()
        val noPoints = client.get("/api/v1/walks/$id/matched-track") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, noPoints.status, noPoints.bodyAsText())
        assertEquals(0, jsonOf(noPoints.bodyAsText()).array("runs").size)

        client.post("/api/v1/walks/$id/track-points:batch") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody(
                """{"points":[
                  {"seq":0,"latitude":55.7500,"longitude":37.6100,"recordedAt":"2026-05-01T09:00:00Z"},
                  {"seq":1,"latitude":55.7501,"longitude":37.6100,"recordedAt":"2026-05-01T09:00:10Z"}
                ]}"""
            )
        }
        val unavailable = client.get("/api/v1/walks/$id/matched-track") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.ServiceUnavailable, unavailable.status, unavailable.bodyAsText())
        assertEquals("map_matching_unavailable", jsonOf(unavailable.bodyAsText()).text("error"))
    }

    @Test
    fun `matched track is 503 when matcher throws and short track needs no matcher call`() =
        testApplication {
            val failing = WalkMapMatcher { throw MapMatchingException("OSRM request failed") }
            installApp(walkMapMatcher = failing)
            val id = client.startWalk()
            client.post("/api/v1/walks/$id/track-points:batch") {
                bearer(aliceToken)
                contentType(ContentType.Application.Json)
                setBody(
                    """{"points":[
                      {"seq":0,"latitude":55.7500,"longitude":37.6100,"recordedAt":"2026-05-01T09:00:00Z"},
                      {"seq":1,"latitude":55.7501,"longitude":37.6100,"recordedAt":"2026-05-01T09:00:10Z"}
                    ]}"""
                )
            }
            val response = client.get("/api/v1/walks/$id/matched-track") { bearer(aliceToken) }
            assertEquals(HttpStatusCode.ServiceUnavailable, response.status, response.bodyAsText())

            val shortId = client.startWalk()
            client.post("/api/v1/walks/$shortId/track-points:batch") {
                bearer(aliceToken)
                contentType(ContentType.Application.Json)
                setBody(
                    """{"points":[
                      {"seq":0,"latitude":55.7500,"longitude":37.6100,"recordedAt":"2026-05-01T09:00:00Z"}
                    ]}"""
                )
            }
            val short = client.get("/api/v1/walks/$shortId/matched-track") { bearer(aliceToken) }
            assertEquals(HttpStatusCode.OK, short.status, short.bodyAsText())
            assertEquals(1L, jsonOf(short.bodyAsText()).number("sourcePointCount"))
            assertEquals(0, jsonOf(short.bodyAsText()).array("runs").size)
        }
}
