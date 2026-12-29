package com.walkingtogether.features.messages

import com.walkingtogether.features.array
import com.walkingtogether.features.bearer
import com.walkingtogether.features.domainJwtService
import com.walkingtogether.features.friends.InMemoryFriendRepository
import com.walkingtogether.features.installDomainApp
import com.walkingtogether.features.jsonOf
import com.walkingtogether.features.media.InMemoryMediaRepository
import com.walkingtogether.features.media.MediaService
import com.walkingtogether.features.media.MediaStorage
import com.walkingtogether.features.notifications.InMemoryServerNotificationRepository
import com.walkingtogether.features.notifications.ServerNotificationService
import com.walkingtogether.features.participants.InMemoryParticipantRepository
import com.walkingtogether.features.profile.InMemoryProfileRepository
import com.walkingtogether.features.profile.ProfileService
import com.walkingtogether.features.profile.StoredProfile
import com.walkingtogether.features.push.FakePushSender
import com.walkingtogether.features.push.InMemoryPushTokenRepository
import com.walkingtogether.features.routes.InMemoryRouteRepository
import com.walkingtogether.features.text
import com.walkingtogether.features.walks.InMemoryWalkRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.get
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Direct-message photos end to end: peer upload -> peer media access -> send with
 * imageUrl -> DTO/list -> inbox row and push preview. No database or real push.
 */
class DirectMessageApiTest {

    private val jwtService = domainJwtService()
    private val aliceToken = jwtService.generateToken(1L)
    private val bobToken = jwtService.generateToken(2L)
    private val carolToken = jwtService.generateToken(3L)

    private val usernames = mapOf(1L to "alice", 2L to "bob", 3L to "carol")
    private lateinit var tempDir: Path
    private lateinit var routeRepository: InMemoryRouteRepository
    private lateinit var walkRepository: InMemoryWalkRepository
    private lateinit var participantRepository: InMemoryParticipantRepository
    private lateinit var friendRepository: InMemoryFriendRepository
    private lateinit var mediaRepository: InMemoryMediaRepository
    private lateinit var mediaStorage: MediaStorage
    private lateinit var directMessageRepository: InMemoryDirectMessageRepository
    private lateinit var notificationRepository: InMemoryServerNotificationRepository
    private lateinit var pushTokenRepository: InMemoryPushTokenRepository
    private lateinit var pushSender: FakePushSender
    private lateinit var profileRepository: InMemoryProfileRepository

    @BeforeTest
    fun setUp() {
        tempDir = Files.createTempDirectory("wt-direct-media-test-")
        routeRepository = InMemoryRouteRepository(usernames = usernames)
        walkRepository = InMemoryWalkRepository()
        participantRepository = InMemoryParticipantRepository(routeRepository, usernames)
        friendRepository = InMemoryFriendRepository(setOf(1L to 2L, 1L to 3L))
        mediaRepository = InMemoryMediaRepository()
        mediaStorage = MediaStorage(tempDir.toString())
        directMessageRepository = InMemoryDirectMessageRepository()
        notificationRepository = InMemoryServerNotificationRepository()
        pushTokenRepository = InMemoryPushTokenRepository()
        pushSender = FakePushSender()
        profileRepository = InMemoryProfileRepository().apply {
            seed(profile(1L, "alice"))
            seed(profile(2L, "bob"))
            seed(profile(3L, "carol"))
        }
    }

    @AfterTest
    fun tearDown() {
        tempDir.toFile().deleteRecursively()
    }

    private fun profile(id: Long, name: String) = StoredProfile(
        id = id,
        email = "$name@example.com",
        emailVerified = false,
        username = name,
        gender = null,
        birthDay = null,
        birthMonth = null,
        birthYear = null,
        bio = null,
        interests = emptyList(),
    )

    private fun ApplicationTestBuilder.installApp() {
        val mediaService = MediaService(
            repository = mediaRepository,
            storage = mediaStorage,
            routeRepository = routeRepository,
            walkRepository = walkRepository,
            participantRepository = participantRepository,
            friendRepository = friendRepository,
            ioDispatcher = Dispatchers.Unconfined,
        )
        val directMessageService = DirectMessageService(
            repository = directMessageRepository,
            friendRepository = friendRepository,
            mediaRepository = mediaRepository,
            ioDispatcher = Dispatchers.Unconfined,
        )
        installDomainApp(
            jwtService,
            routeRepository,
            walkRepository,
            participantRepository = participantRepository,
            mediaService = mediaService,
            profileService = ProfileService(
                repository = profileRepository,
                ioDispatcher = Dispatchers.Unconfined,
                routeRepository = routeRepository,
            ),
            notificationService = ServerNotificationService(
                repository = notificationRepository,
                ioDispatcher = Dispatchers.Unconfined,
            ),
            directMessageService = directMessageService,
            pushTokenRepository = pushTokenRepository,
            pushSender = pushSender,
        )
    }

    private fun uploadContent(
        fileBytes: ByteArray = "photo-bytes".toByteArray(),
        mimeType: String? = "image/jpeg",
        filename: String = "photo.jpg",
        fields: List<Pair<String, String>> = emptyList(),
    ): MultiPartFormDataContent = MultiPartFormDataContent(
        formData {
            fields.forEach { (name, value) -> append(name, value) }
            append(
                "file",
                fileBytes,
                Headers.build {
                    mimeType?.let { append(HttpHeaders.ContentType, it) }
                    append(HttpHeaders.ContentDisposition, "filename=\"$filename\"")
                },
            )
        },
    )

    private suspend fun HttpClient.upload(
        token: String,
        content: MultiPartFormDataContent,
    ) = post("/api/v1/media") {
        bearer(token)
        setBody(content)
    }

    private suspend fun HttpClient.uploadPeerPhoto(
        token: String = aliceToken,
        peerId: Long = 2L,
    ): Pair<Long, String> {
        val response = upload(
            token,
            uploadContent(fields = listOf("peerId" to peerId.toString())),
        )
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        val json = jsonOf(response.bodyAsText())
        return json["id"].toString().toLong() to json.text("url")
    }

    private suspend fun HttpClient.sendDirect(
        token: String,
        toUserId: Long,
        body: String,
    ) = post("/api/v1/direct-messages/$toUserId") {
        bearer(token)
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    private suspend fun awaitNotifications(count: Int) = withTimeout(5_000) {
        while (notificationRepository.stored().size < count) delay(10)
        notificationRepository.stored()
    }

    private fun filesUnder(dir: Path): List<Path> {
        val result = mutableListOf<Path>()
        Files.walk(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) }.forEach { result.add(it) }
        }
        return result
    }

    // -----------------------------------------------------------------------
    // Peer upload + media access
    // -----------------------------------------------------------------------

    @Test
    fun `peer photo is stored as direct media, hidden from list and readable by owner and peer only`() =
        testApplication {
            installApp()

            val (id, url) = client.uploadPeerPhoto(aliceToken, peerId = 2L)
            assertEquals("/api/v1/media/$id/content", url)
            val stored = mediaRepository.stored(id)!!
            assertEquals(1L, stored.userId)
            assertEquals(2L, stored.directPeerId)
            assertEquals("PHOTO", stored.kind)
            assertTrue(stored.routeId == null && stored.walkId == null)

            // Direct-chat photos do not pollute the regular media library.
            val list = client.get("/api/v1/media") { bearer(aliceToken) }
            assertEquals(HttpStatusCode.OK, list.status, list.bodyAsText())
            assertEquals(0, jsonOf(list.bodyAsText()).array("items").size)

            val ownerContent = client.get(url) { bearer(aliceToken) }
            assertEquals(HttpStatusCode.OK, ownerContent.status)
            assertTrue(ownerContent.readBytes().contentEquals("photo-bytes".toByteArray()))

            val peerContent = client.get(url) { bearer(bobToken) }
            assertEquals(HttpStatusCode.OK, peerContent.status, peerContent.bodyAsText())
            assertTrue(peerContent.readBytes().contentEquals("photo-bytes".toByteArray()))

            val strangerContent = client.get(url) { bearer(carolToken) }
            assertEquals(HttpStatusCode.Forbidden, strangerContent.status, strangerContent.bodyAsText())

            // Only the uploader can delete; the peer's access ends with the row.
            val peerDelete = client.delete("/api/v1/media/$id") { bearer(bobToken) }
            assertEquals(HttpStatusCode.Forbidden, peerDelete.status, peerDelete.bodyAsText())
            assertEquals(HttpStatusCode.NoContent, client.delete("/api/v1/media/$id") { bearer(aliceToken) }.status)
            assertEquals(HttpStatusCode.NotFound, client.get(url) { bearer(bobToken) }.status)
        }

    @Test
    fun `peer photo upload validates friendship, kind and attachment combination`() = testApplication {
        installApp()

        // Not a friend, self, bad peerId: rejected before anything is stored.
        val notFriend = client.upload(aliceToken, uploadContent(fields = listOf("peerId" to "4")))
        assertEquals(HttpStatusCode.Forbidden, notFriend.status, notFriend.bodyAsText())
        val self = client.upload(aliceToken, uploadContent(fields = listOf("peerId" to "1")))
        assertEquals(HttpStatusCode.Forbidden, self.status, self.bodyAsText())
        val badPeer = client.upload(aliceToken, uploadContent(fields = listOf("peerId" to "abc")))
        assertEquals(HttpStatusCode.BadRequest, badPeer.status, badPeer.bodyAsText())

        // Direct photos are PHOTO-only and cannot be attached to a route or walk.
        val video = client.upload(
            aliceToken,
            uploadContent(
                fileBytes = "video".toByteArray(),
                mimeType = "video/mp4",
                fields = listOf("kind" to "VIDEO", "peerId" to "2"),
            ),
        )
        assertEquals(HttpStatusCode.BadRequest, video.status, video.bodyAsText())
        val withRoute = client.upload(
            aliceToken,
            uploadContent(fields = listOf("peerId" to "2", "routeId" to "999")),
        )
        assertEquals(HttpStatusCode.BadRequest, withRoute.status, withRoute.bodyAsText())
        val withWalk = client.upload(
            aliceToken,
            uploadContent(fields = listOf("peerId" to "2", "walkId" to "999")),
        )
        assertEquals(HttpStatusCode.BadRequest, withWalk.status, withWalk.bodyAsText())

        assertEquals(0, mediaRepository.count())
        assertTrue(filesUnder(tempDir).isEmpty())

        // A regular (non-peer) upload still works and stays in the regular list.
        val plain = client.upload(aliceToken, uploadContent())
        assertEquals(HttpStatusCode.Created, plain.status, plain.bodyAsText())
        assertEquals(1, mediaRepository.count())
        val list = client.get("/api/v1/media") { bearer(aliceToken) }
        assertEquals(1, jsonOf(list.bodyAsText()).array("items").size)
    }

    // -----------------------------------------------------------------------
    // Send with imageUrl
    // -----------------------------------------------------------------------

    @Test
    fun `image-only direct message stores imageUrl, reaches recipient inbox and pushes photo preview`() =
        testApplication {
            installApp()
            pushTokenRepository.upsertToken(2L, "bob-device", "RUSTORE")
            val (_, url) = client.uploadPeerPhoto(aliceToken, peerId = 2L)

            val sent = client.sendDirect(aliceToken, 2L, """{"text":"","imageUrl":"$url"}""")
            assertEquals(HttpStatusCode.Created, sent.status, sent.bodyAsText())
            val sentJson = jsonOf(sent.bodyAsText())
            assertEquals("", sentJson.text("text"))
            assertEquals(url, sentJson.text("imageUrl"))
            assertEquals(1L, sentJson["senderId"].toString().toLong())
            assertEquals(2L, sentJson["recipientId"].toString().toLong())

            // Bob lists the conversation with Alice (the path is the other user's id).
            val bobList = client.get("/api/v1/direct-messages/1") { bearer(bobToken) }
            assertEquals(HttpStatusCode.OK, bobList.status, bobList.bodyAsText())
            val items = jsonOf(bobList.bodyAsText()).array("items")
            assertEquals(1, items.size)
            assertEquals(url, items.single().jsonObject.text("imageUrl"))
            assertEquals("", items.single().jsonObject.text("text"))

            // Push preview: actor + photo marker.
            val push = pushSender.awaitSent(1).single()
            assertEquals("bob-device", push.token)
            assertEquals("Новое сообщение", push.title)
            assertEquals("alice: 📷 Фото", push.body)

            // Durable inbox row for the recipient only.
            val rows = awaitNotifications(1)
            assertEquals(1, rows.size)
            val row = rows.single()
            assertEquals("DIRECT_MESSAGE", row.type)
            assertEquals("Новое сообщение", row.title)
            assertEquals("alice: 📷 Фото", row.body)
            assertEquals(1L, row.actorId)
            assertEquals("alice", row.actorName)
            assertTrue(row.routeId == null && row.routeTitle == null && row.inviteCode == null)
            assertFalse(row.read)

            val bobInbox = client.get("/api/v1/notifications") { bearer(bobToken) }
            assertEquals(HttpStatusCode.OK, bobInbox.status, bobInbox.bodyAsText())
            assertEquals(1, jsonOf(bobInbox.bodyAsText()).array("items").size)
            val aliceInbox = client.get("/api/v1/notifications") { bearer(aliceToken) }
            assertEquals(0, jsonOf(aliceInbox.bodyAsText()).array("items").size)
        }

    @Test
    fun `text plus image stores both and uses the text as inbox and push preview`() = testApplication {
        installApp()
        pushTokenRepository.upsertToken(2L, "bob-device", "RUSTORE")
        val (_, url) = client.uploadPeerPhoto(aliceToken, peerId = 2L)

        val sent = client.sendDirect(aliceToken, 2L, """{"text":"  Привет  ","imageUrl":"$url"}""")
        assertEquals(HttpStatusCode.Created, sent.status, sent.bodyAsText())
        val sentJson = jsonOf(sent.bodyAsText())
        assertEquals("Привет", sentJson.text("text"))
        assertEquals(url, sentJson.text("imageUrl"))

        val push = pushSender.awaitSent(1).single()
        assertEquals("alice: Привет", push.body)
        val rows = awaitNotifications(1)
        assertEquals("alice: Привет", rows.single().body)
        assertEquals("DIRECT_MESSAGE", rows.single().type)

        // Text-only messages keep the old shape: imageUrl is omitted when null.
        val textOnly = client.sendDirect(aliceToken, 2L, """{"text":"Только текст"}""")
        assertEquals(HttpStatusCode.Created, textOnly.status, textOnly.bodyAsText())
        assertFalse(jsonOf(textOnly.bodyAsText()).containsKey("imageUrl"))
        val allRows = awaitNotifications(2)
        assertEquals(listOf("alice: Привет", "alice: Только текст"), allRows.map { it.body })
        val allPushes = pushSender.awaitSent(2)
        assertEquals("alice: Только текст", allPushes.last().body)
    }

    @Test
    fun `direct message rejects foreign, missing, mismatched or non-photo images and empty bodies`() =
        testApplication {
            installApp()
            pushTokenRepository.upsertToken(2L, "bob-device", "RUSTORE")

            // Malformed / non-local / missing media -> 400 validation_error.
            listOf(
                """{"imageUrl":"https://evil.example/x.jpg"}""",
                """{"imageUrl":"/api/v1/media/1/content?x=1"}""",
                """{"imageUrl":"/api/v1/media/abc/content"}""",
                """{"imageUrl":"/api/v1/media/999/content"}""",
                """{"imageUrl":"/media/1/content"}""",
            ).forEach { body ->
                val response = client.sendDirect(aliceToken, 2L, body)
                assertEquals(HttpStatusCode.BadRequest, response.status, "body: $body (${response.bodyAsText()})")
                assertEquals("validation_error", jsonOf(response.bodyAsText()).text("error"), "body: $body")
            }

            // A direct photo uploaded for Bob cannot be sent to another friend.
            val (_, forBob) = client.uploadPeerPhoto(aliceToken, peerId = 2L)
            val toCarol = client.sendDirect(aliceToken, 3L, """{"imageUrl":"$forBob"}""")
            assertEquals(HttpStatusCode.Forbidden, toCarol.status, toCarol.bodyAsText())
            assertEquals("forbidden", jsonOf(toCarol.bodyAsText()).text("error"))

            // A regular photo (no direct_peer_id) is not a direct-chat attachment.
            val plainUpload = client.upload(aliceToken, uploadContent())
            val plainUrl = jsonOf(plainUpload.bodyAsText()).text("url")
            val plainToBob = client.sendDirect(aliceToken, 2L, """{"imageUrl":"$plainUrl"}""")
            assertEquals(HttpStatusCode.Forbidden, plainToBob.status, plainToBob.bodyAsText())

            // Bob uploaded a direct photo for Alice: Alice still cannot send it back as if it were hers.
            val (_, fromBob) = client.uploadPeerPhoto(bobToken, peerId = 1L)
            val borrowed = client.sendDirect(aliceToken, 2L, """{"imageUrl":"$fromBob"}""")
            assertEquals(HttpStatusCode.Forbidden, borrowed.status, borrowed.bodyAsText())

            // A video is never allowed in a direct message (400, before ownership checks).
            val videoUpload = client.upload(
                aliceToken,
                uploadContent(
                    fileBytes = "video".toByteArray(),
                    mimeType = "video/mp4",
                    fields = listOf("kind" to "VIDEO"),
                ),
            )
            assertEquals(HttpStatusCode.Created, videoUpload.status, videoUpload.bodyAsText())
            val videoUrl = jsonOf(videoUpload.bodyAsText()).text("url")
            val videoSend = client.sendDirect(aliceToken, 2L, """{"imageUrl":"$videoUrl"}""")
            assertEquals(HttpStatusCode.BadRequest, videoSend.status, videoSend.bodyAsText())

            // Empty message and over-long text keep the existing 400 behavior.
            assertEquals(HttpStatusCode.BadRequest, client.sendDirect(aliceToken, 2L, """{"text":"   "}""").status)
            assertEquals(HttpStatusCode.BadRequest, client.sendDirect(aliceToken, 2L, "{}").status)
            val longText = "x".repeat(2001)
            assertEquals(
                HttpStatusCode.BadRequest,
                client.sendDirect(aliceToken, 2L, """{"text":"$longText"}""").status,
            )

            // Non-friends still cannot exchange direct messages at all.
            val notFriend = client.sendDirect(aliceToken, 4L, """{"text":"Привет"}""")
            assertEquals(HttpStatusCode.Forbidden, notFriend.status, notFriend.bodyAsText())

            // Nothing was stored or pushed for any rejected attempt.
            assertEquals(0, directMessageRepository.stored().size)
            delay(150)
            assertTrue(pushSender.sent.isEmpty())
            assertTrue(notificationRepository.stored().isEmpty())
        }
}
