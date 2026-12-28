package com.walkingtogether.features.media

import com.walkingtogether.features.array
import com.walkingtogether.features.bearer
import com.walkingtogether.features.decimal
import com.walkingtogether.features.domainJwtService
import com.walkingtogether.features.installDomainApp
import com.walkingtogether.features.jsonOf
import com.walkingtogether.features.number
import com.walkingtogether.features.routes.InMemoryRouteRepository
import com.walkingtogether.features.text
import com.walkingtogether.features.walks.InMemoryWalkRepository
import com.walkingtogether.features.participants.InMemoryParticipantRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readBytes
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MediaApiTest {

    private val jwtService = domainJwtService()
    private val aliceToken = jwtService.generateToken(1L)
    private val bobToken = jwtService.generateToken(2L)

    private lateinit var tempDir: Path
    private lateinit var routeRepository: InMemoryRouteRepository
    private lateinit var walkRepository: InMemoryWalkRepository
    private lateinit var mediaRepository: InMemoryMediaRepository
    private lateinit var storage: MediaStorage

    @BeforeTest
    fun setUp() {
        tempDir = Files.createTempDirectory("wt-media-api-test-")
        routeRepository = InMemoryRouteRepository(usernames = mapOf(1L to "alice", 2L to "bob"))
        walkRepository = InMemoryWalkRepository()
        mediaRepository = InMemoryMediaRepository()
        storage = MediaStorage(tempDir.toString())
    }

    @AfterTest
    fun tearDown() {
        tempDir.toFile().deleteRecursively()
    }

    private fun mediaService(limits: MediaLimits = MediaLimits()) = MediaService(
        repository = mediaRepository,
        storage = storage,
        routeRepository = routeRepository,
        walkRepository = walkRepository,
        participantRepository = InMemoryParticipantRepository(routeRepository),
        limits = limits,
        ioDispatcher = Dispatchers.Unconfined,
    )

    private fun ApplicationTestBuilder.installApp(limits: MediaLimits = MediaLimits()) {
        installDomainApp(
            jwtService,
            routeRepository,
            walkRepository,
            mediaService = mediaService(limits),
        )
    }

    private fun uploadContent(
        fileBytes: ByteArray? = "photo-bytes".toByteArray(),
        mimeType: String? = "image/jpeg",
        filename: String = "photo.jpg",
        fields: List<Pair<String, String>> = emptyList(),
        fieldsFirst: Boolean = true,
    ): MultiPartFormDataContent {
        val parts = formData {
            if (fieldsFirst) {
                fields.forEach { (name, value) -> append(name, value) }
            }
            if (fileBytes != null) {
                append(
                    "file",
                    fileBytes,
                    Headers.build {
                        mimeType?.let { append(HttpHeaders.ContentType, it) }
                        append(HttpHeaders.ContentDisposition, "filename=\"$filename\"")
                    },
                )
            }
            if (!fieldsFirst) {
                fields.forEach { (name, value) -> append(name, value) }
            }
        }
        return MultiPartFormDataContent(parts)
    }

    private suspend fun HttpClient.upload(
        token: String,
        content: MultiPartFormDataContent,
    ) = post("/api/v1/media") {
        bearer(token)
        setBody(content)
    }

    private suspend fun HttpClient.createRoute(token: String = aliceToken): Long {
        val response = post("/api/v1/routes") {
            bearer(token)
            contentType(ContentType.Application.Json)
            setBody("""{"title":"Маршрут для медиа"}""")
        }
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        return jsonOf(response.bodyAsText()).number("id")
    }

    private suspend fun HttpClient.createWalk(token: String = aliceToken): Long {
        val response = post("/api/v1/walks") {
            bearer(token)
            contentType(ContentType.Application.Json)
            setBody("""{"title":"Прогулка для медиа"}""")
        }
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        return jsonOf(response.bodyAsText()).number("id")
    }

    private fun filesUnder(dir: Path): List<Path> {
        val result = mutableListOf<Path>()
        Files.walk(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) }.forEach { result.add(it) }
        }
        return result
    }

    // -----------------------------------------------------------------------
    // Upload
    // -----------------------------------------------------------------------

    @Test
    fun `upload photo infers kind from mime stores file under user dir and returns dto`() =
        testApplication {
            installApp()
            val bytes = "photo-bytes".toByteArray()

            val response = client.upload(aliceToken, uploadContent(fileBytes = bytes))

            assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
            val json = jsonOf(response.bodyAsText())
            assertEquals(1L, json.number("id"))
            assertEquals("PHOTO", json.text("kind"))
            assertEquals("/api/v1/media/1/content", json.text("url"))
            assertEquals("image/jpeg", json.text("mimeType"))
            assertEquals(bytes.size.toLong(), json.number("sizeBytes"))
            assertTrue(json.text("createdAt").isNotEmpty())
            assertFalse(json.containsKey("routeId"))
            assertFalse(json.containsKey("walkId"))
            assertFalse(json.containsKey("latitude"))

            val stored = mediaRepository.stored(1L)!!
            assertEquals("PHOTO", stored.kind)
            assertTrue(
                stored.storagePath.matches(Regex("1/[0-9a-f-]{36}\\.jpg")),
                "unexpected storage path: ${stored.storagePath}",
            )
            val file = storage.resolve(stored.storagePath)!!
            assertTrue(Files.isRegularFile(file))
            assertEquals("photo-bytes", Files.readString(file))
            assertEquals(1L, stored.userId)
        }

    @Test
    fun `photo larger than 64 KB passes the multipart parser`() = testApplication {
        installApp()
        val bytes = ByteArray(200_000) { (it % 251).toByte() }

        val response = client.upload(aliceToken, uploadContent(fileBytes = bytes))

        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        val json = jsonOf(response.bodyAsText())
        assertEquals("PHOTO", json.text("kind"))
        assertEquals(bytes.size.toLong(), json.number("sizeBytes"))
    }

    @Test
    fun `upload video with explicit kind route walk and coordinates persists metadata`() =
        testApplication {
            installApp()
            val routeId = client.createRoute(aliceToken)
            val walkId = client.createWalk(aliceToken)
            val bytes = "video-bytes".toByteArray()

            val response = client.upload(
                aliceToken,
                uploadContent(
                    fileBytes = bytes,
                    mimeType = "video/mp4",
                    filename = "../../evil.mp4",
                    fields = listOf(
                        "kind" to "video",
                        "routeId" to routeId.toString(),
                        "walkId" to walkId.toString(),
                        "latitude" to "55.7558",
                        "longitude" to "37.6173",
                    ),
                ),
            )

            assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
            val json = jsonOf(response.bodyAsText())
            assertEquals("VIDEO", json.text("kind"))
            assertEquals(routeId, json.number("routeId"))
            assertEquals(walkId, json.number("walkId"))
            assertEquals("video/mp4", json.text("mimeType"))
            assertEquals(bytes.size.toLong(), json.number("sizeBytes"))
            assertEquals(55.7558, json.decimal("latitude"))
            assertEquals(37.6173, json.decimal("longitude"))

            val stored = mediaRepository.stored(1L)!!
            assertTrue(
                stored.storagePath.matches(Regex("1/[0-9a-f-]{36}\\.mp4")),
                "unexpected storage path: ${stored.storagePath}",
            )
            // The client-supplied filename (with traversal attempt) is never used.
            assertEquals(routeId, stored.routeId)
            assertEquals(walkId, stored.walkId)
        }

    @Test
    fun `upload explicit kind accepts generic mime type`() = testApplication {
        installApp()

        val response = client.upload(
            aliceToken,
            uploadContent(
                fileBytes = byteArrayOf(1, 2, 3),
                mimeType = "application/octet-stream",
                filename = "blob",
                fields = listOf("kind" to "PHOTO"),
            ),
        )

        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        val stored = mediaRepository.stored(1L)!!
        assertEquals("PHOTO", stored.kind)
        assertEquals("application/octet-stream", stored.mimeType)
        assertTrue(stored.storagePath.endsWith(".bin"))
    }

    @Test
    fun `upload rejects media attached to foreign or missing route and walk`() = testApplication {
        installApp()
        val routeId = client.createRoute(aliceToken)
        val walkId = client.createWalk(aliceToken)

        val foreignRoute = client.upload(
            bobToken,
            uploadContent(fields = listOf("routeId" to routeId.toString())),
        )
        assertEquals(HttpStatusCode.Forbidden, foreignRoute.status, foreignRoute.bodyAsText())
        assertEquals("forbidden", jsonOf(foreignRoute.bodyAsText()).text("error"))

        val foreignWalk = client.upload(
            bobToken,
            uploadContent(fields = listOf("walkId" to walkId.toString())),
        )
        assertEquals(HttpStatusCode.Forbidden, foreignWalk.status, foreignWalk.bodyAsText())

        val missingRoute = client.upload(
            aliceToken,
            uploadContent(fields = listOf("routeId" to "999")),
        )
        assertEquals(HttpStatusCode.NotFound, missingRoute.status, missingRoute.bodyAsText())

        val missingWalk = client.upload(
            aliceToken,
            uploadContent(fields = listOf("walkId" to "999")),
        )
        assertEquals(HttpStatusCode.NotFound, missingWalk.status, missingWalk.bodyAsText())

        assertEquals(0, mediaRepository.count())
        assertTrue(filesUnder(tempDir).isEmpty())
    }

    // -----------------------------------------------------------------------
    // Listing
    // -----------------------------------------------------------------------

    @Test
    fun `list returns only own media with route and walk filters`() = testApplication {
        installApp()
        val routeId = client.createRoute(aliceToken)
        val walkId = client.createWalk(aliceToken)

        val plainId = jsonOf(client.upload(aliceToken, uploadContent()).bodyAsText()).number("id")
        val routeMediaId = jsonOf(
            client.upload(aliceToken, uploadContent(fields = listOf("routeId" to routeId.toString())))
                .bodyAsText(),
        ).number("id")
        val walkMediaId = jsonOf(
            client.upload(aliceToken, uploadContent(fields = listOf("walkId" to walkId.toString())))
                .bodyAsText(),
        ).number("id")
        assertEquals(
            HttpStatusCode.Created,
            client.upload(bobToken, uploadContent()).status,
        )

        val all = client.get("/api/v1/media") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, all.status, all.bodyAsText())
        val items = jsonOf(all.bodyAsText()).array("items")
        assertEquals(3, items.size)
        // Newest first.
        assertEquals(
            listOf(walkMediaId, routeMediaId, plainId),
            items.map { it.jsonObject.number("id") },
        )
        assertEquals(
            listOf("/api/v1/media/$walkMediaId/content", "/api/v1/media/$routeMediaId/content", "/api/v1/media/$plainId/content"),
            items.map { it.jsonObject.text("url") },
        )

        val byRoute = client.get("/api/v1/media") {
            bearer(aliceToken)
            parameter("routeId", routeId)
        }
        assertEquals(HttpStatusCode.OK, byRoute.status)
        val routeItems = jsonOf(byRoute.bodyAsText()).array("items")
        assertEquals(listOf(routeMediaId), routeItems.map { it.jsonObject.number("id") })

        val byWalk = client.get("/api/v1/media") {
            bearer(aliceToken)
            parameter("walkId", walkId)
        }
        val walkItems = jsonOf(byWalk.bodyAsText()).array("items")
        assertEquals(listOf(walkMediaId), walkItems.map { it.jsonObject.number("id") })

        val both = client.get("/api/v1/media") {
            bearer(aliceToken)
            parameter("routeId", routeId)
            parameter("walkId", walkId)
        }
        assertEquals(0, jsonOf(both.bodyAsText()).array("items").size)

        val bobList = client.get("/api/v1/media") { bearer(bobToken) }
        assertEquals(1, jsonOf(bobList.bodyAsText()).array("items").size)
    }

    @Test
    fun `list rejects malformed filters and requires auth`() = testApplication {
        installApp()

        listOf("routeId=0", "routeId=abc", "walkId=-1", "walkId=x").forEach { query ->
            val response = client.get("/api/v1/media?$query") { bearer(aliceToken) }
            assertEquals(HttpStatusCode.BadRequest, response.status, "query: $query")
            assertEquals("validation_error", jsonOf(response.bodyAsText()).text("error"))
        }

        val anonymous = client.get("/api/v1/media")
        assertEquals(HttpStatusCode.Unauthorized, anonymous.status)
    }

    // -----------------------------------------------------------------------
    // Content
    // -----------------------------------------------------------------------

    @Test
    fun `content returns bytes inline with stored content type and is owner only`() = testApplication {
        installApp()
        val bytes = ByteArray(256) { it.toByte() }
        val upload = client.upload(aliceToken, uploadContent(fileBytes = bytes, mimeType = "image/png"))
        assertEquals(HttpStatusCode.Created, upload.status, upload.bodyAsText())
        val id = jsonOf(upload.bodyAsText()).number("id")

        val content = client.get("/api/v1/media/$id/content") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, content.status)
        assertEquals("image/png", content.headers[HttpHeaders.ContentType])
        val disposition = content.headers[HttpHeaders.ContentDisposition]
        assertTrue(disposition != null && disposition.startsWith("inline"), "disposition: $disposition")
        assertTrue(disposition!!.contains("filename=\"media-$id.png\""), "disposition: $disposition")
        assertTrue(content.readBytes().contentEquals(bytes))

        val foreign = client.get("/api/v1/media/$id/content") { bearer(bobToken) }
        assertEquals(HttpStatusCode.Forbidden, foreign.status)

        val anonymous = client.get("/api/v1/media/$id/content")
        assertEquals(HttpStatusCode.Unauthorized, anonymous.status)

        val unknown = client.get("/api/v1/media/999/content") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NotFound, unknown.status)
    }

    @Test
    fun `content is 404 when the stored file is missing`() = testApplication {
        installApp()
        val upload = client.upload(aliceToken, uploadContent())
        val id = jsonOf(upload.bodyAsText()).number("id")
        Files.delete(mediaRepository.stored(id)!!.let { storage.resolve(it.storagePath)!! })

        val content = client.get("/api/v1/media/$id/content") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NotFound, content.status)
        assertEquals("not_found", jsonOf(content.bodyAsText()).text("error"))
    }

    // -----------------------------------------------------------------------
    // Delete
    // -----------------------------------------------------------------------

    @Test
    fun `delete soft deletes row removes file and is owner only`() = testApplication {
        installApp()
        val upload = client.upload(aliceToken, uploadContent())
        val id = jsonOf(upload.bodyAsText()).number("id")
        val stored = mediaRepository.stored(id)!!
        val file = storage.resolve(stored.storagePath)!!
        assertTrue(Files.exists(file))

        val foreign = client.delete("/api/v1/media/$id") { bearer(bobToken) }
        assertEquals(HttpStatusCode.Forbidden, foreign.status)
        assertFalse(mediaRepository.isDeleted(id))
        assertTrue(Files.exists(file))

        val deleted = client.delete("/api/v1/media/$id") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NoContent, deleted.status)
        assertTrue(mediaRepository.isDeleted(id))
        assertFalse(Files.exists(file))
        assertTrue(filesUnder(tempDir).isEmpty())

        val list = client.get("/api/v1/media") { bearer(aliceToken) }
        assertEquals(0, jsonOf(list.bodyAsText()).array("items").size)

        val content = client.get("/api/v1/media/$id/content") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NotFound, content.status)

        val repeat = client.delete("/api/v1/media/$id") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NotFound, repeat.status)

        val unknown = client.delete("/api/v1/media/999") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.NotFound, unknown.status)

        val anonymous = client.delete("/api/v1/media/$id")
        assertEquals(HttpStatusCode.Unauthorized, anonymous.status)
    }

    // -----------------------------------------------------------------------
    // Size limits / validation
    // -----------------------------------------------------------------------

    @Test
    fun `size limits are enforced per kind while streaming and no partial files are left`() =
        testApplication {
            installApp(MediaLimits(photoMaxBytes = 8, videoMaxBytes = 20))

            // Inferred PHOTO (kind field absent) is rejected only after the kind is
            // known; the staged file must be removed.
            val overPhoto = client.upload(
                aliceToken,
                uploadContent(fileBytes = ByteArray(9) { 1 }, mimeType = "image/jpeg"),
            )
            assertEquals(HttpStatusCode.PayloadTooLarge, overPhoto.status, overPhoto.bodyAsText())
            assertEquals("payload_too_large", jsonOf(overPhoto.bodyAsText()).text("error"))
            assertEquals(0, mediaRepository.count())
            assertTrue(filesUnder(tempDir).isEmpty())

            val exactPhoto = client.upload(
                aliceToken,
                uploadContent(fileBytes = ByteArray(8) { 1 }, mimeType = "image/jpeg"),
            )
            assertEquals(HttpStatusCode.Created, exactPhoto.status, exactPhoto.bodyAsText())

            val exactVideo = client.upload(
                aliceToken,
                uploadContent(
                    fileBytes = ByteArray(20) { 1 },
                    mimeType = "video/mp4",
                    fields = listOf("kind" to "VIDEO"),
                ),
            )
            assertEquals(HttpStatusCode.Created, exactVideo.status, exactVideo.bodyAsText())

            val overVideo = client.upload(
                aliceToken,
                uploadContent(
                    fileBytes = ByteArray(21) { 1 },
                    mimeType = "video/mp4",
                    fields = listOf("kind" to "VIDEO"),
                ),
            )
            assertEquals(HttpStatusCode.PayloadTooLarge, overVideo.status, overVideo.bodyAsText())
            assertEquals(2, mediaRepository.count())
            assertEquals(2, filesUnder(tempDir).size)
        }

    @Test
    fun `photo limit applies even when the kind field follows the file`() = testApplication {
        installApp(MediaLimits(photoMaxBytes = 8, videoMaxBytes = 20))

        val response = client.upload(
            aliceToken,
            uploadContent(
                fileBytes = ByteArray(9) { 1 },
                mimeType = "image/jpeg",
                fields = listOf("kind" to "PHOTO"),
                fieldsFirst = false,
            ),
        )

        assertEquals(HttpStatusCode.PayloadTooLarge, response.status, response.bodyAsText())
        assertEquals(0, mediaRepository.count())
        assertTrue(filesUnder(tempDir).isEmpty())
    }

    @Test
    fun `declared Content-Length above the hard limit is rejected before staging`() = testApplication {
        installApp(MediaLimits(photoMaxBytes = 8, videoMaxBytes = 20))
        // 64 KiB multipart overhead + 20 bytes of video limit; the body is far larger.
        val huge = ByteArray(70_000) { 1 }

        val response = client.upload(
            aliceToken,
            uploadContent(fileBytes = huge, mimeType = "video/mp4", fields = listOf("kind" to "VIDEO")),
        )

        assertEquals(HttpStatusCode.PayloadTooLarge, response.status, response.bodyAsText())
        assertEquals("payload_too_large", jsonOf(response.bodyAsText()).text("error"))
        assertEquals(0, mediaRepository.count())
        assertTrue(filesUnder(tempDir).isEmpty())
    }

    @Test
    fun `invalid upload metadata returns 400`() = testApplication {
        installApp()

        val cases: List<Pair<String, MultiPartFormDataContent>> = listOf(
            "invalid kind" to uploadContent(fields = listOf("kind" to "AUDIO")),
            "kind/mime mismatch" to uploadContent(
                fileBytes = byteArrayOf(1),
                mimeType = "video/mp4",
                fields = listOf("kind" to "PHOTO"),
            ),
            "generic mime without kind" to uploadContent(
                fileBytes = byteArrayOf(1),
                mimeType = "application/octet-stream",
            ),
            "unsupported mime" to uploadContent(
                fileBytes = byteArrayOf(1),
                mimeType = "image/svg+xml",
                fields = listOf("kind" to "PHOTO"),
            ),
            "missing file" to uploadContent(fileBytes = null, fields = listOf("kind" to "PHOTO")),
            "empty file" to uploadContent(fileBytes = ByteArray(0), mimeType = "image/jpeg"),
            "bad routeId" to uploadContent(fields = listOf("routeId" to "abc")),
            "non-positive walkId" to uploadContent(fields = listOf("walkId" to "0")),
            "latitude without longitude" to uploadContent(fields = listOf("latitude" to "55.7")),
            "latitude out of range" to uploadContent(
                fields = listOf("latitude" to "91", "longitude" to "37"),
            ),
            "longitude out of range" to uploadContent(
                fields = listOf("latitude" to "55", "longitude" to "-181"),
            ),
            "non-numeric coordinate" to uploadContent(
                fields = listOf("latitude" to "north", "longitude" to "37"),
            ),
        )

        cases.forEach { (name, content) ->
            val response = client.upload(aliceToken, content)
            assertEquals(HttpStatusCode.BadRequest, response.status, "case: $name (${response.bodyAsText()})")
            assertEquals("validation_error", jsonOf(response.bodyAsText()).text("error"), "case: $name")
        }

        assertEquals(0, mediaRepository.count())
        assertTrue(filesUnder(tempDir).isEmpty())
    }

    @Test
    fun `upload requires authentication`() = testApplication {
        installApp()

        val response = client.post("/api/v1/media") {
            setBody(uploadContent())
        }
        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertEquals(0, mediaRepository.count())
    }
}
