package com.walkingtogether.features.notifications

import com.walkingtogether.features.array
import com.walkingtogether.features.bearer
import com.walkingtogether.features.chat.ChatService
import com.walkingtogether.features.chat.InMemoryChatRepository
import com.walkingtogether.features.domainJwtService
import com.walkingtogether.features.friends.FriendService
import com.walkingtogether.features.friends.InMemoryFriendRepository
import com.walkingtogether.features.installDomainApp
import com.walkingtogether.features.jsonOf
import com.walkingtogether.features.media.InMemoryMediaRepository
import com.walkingtogether.features.media.MediaService
import com.walkingtogether.features.media.MediaStorage
import com.walkingtogether.features.messages.DirectMessageService
import com.walkingtogether.features.messages.InMemoryDirectMessageRepository
import com.walkingtogether.features.participants.InMemoryParticipantRepository
import com.walkingtogether.features.profile.InMemoryProfileRepository
import com.walkingtogether.features.profile.ProfileService
import com.walkingtogether.features.profile.StoredProfile
import com.walkingtogether.features.push.ChatPushNotifier
import com.walkingtogether.features.push.InMemoryPushTokenRepository
import com.walkingtogether.features.push.NoopPushSender
import com.walkingtogether.features.routes.InMemoryRouteRepository
import com.walkingtogether.features.text
import com.walkingtogether.features.walks.InMemoryWalkRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Server notification inbox through the REST API with push disabled
 * (NoopPushSender): persistence must be independent from RuStore push.
 */
class NotificationApiTest {

    private val jwtService = domainJwtService()
    private val aliceToken = jwtService.generateToken(1L)
    private val bobToken = jwtService.generateToken(2L)
    private val carolToken = jwtService.generateToken(3L)

    private val usernames = mapOf(1L to "alice", 2L to "bob", 3L to "carol")
    private val routeRepository = InMemoryRouteRepository(usernames = usernames)
    private val walkRepository = InMemoryWalkRepository()
    private val participantRepository = InMemoryParticipantRepository(routeRepository, usernames)
    private val friendRepository = InMemoryFriendRepository(setOf(1L to 2L, 1L to 3L), usernames)
    private val notificationRepository = InMemoryServerNotificationRepository()
    private val directMessageRepository = InMemoryDirectMessageRepository()
    private val profileRepository = InMemoryProfileRepository().apply {
        seed(profile(1L, "alice"))
        seed(profile(2L, "bob"))
        seed(profile(3L, "carol"))
    }
    private val mediaDir = Files.createTempDirectory("wt-notification-media-")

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
        val notificationService = ServerNotificationService(
            repository = notificationRepository,
            ioDispatcher = Dispatchers.Unconfined,
        )
        val chatRepository = InMemoryChatRepository(routeRepository, participantRepository, usernames)
        val chatService = ChatService(chatRepository, Dispatchers.Unconfined)
        val notifier = ChatPushNotifier(
            repository = InMemoryPushTokenRepository(),
            pushSender = NoopPushSender(),
            routeAudience = chatService::routeAudience,
            routeTitle = chatService::routeTitle,
            notificationService = notificationService,
        )
        val mediaService = MediaService(
            repository = InMemoryMediaRepository(),
            storage = MediaStorage(mediaDir.toString()),
            routeRepository = routeRepository,
            walkRepository = walkRepository,
            participantRepository = participantRepository,
            friendRepository = friendRepository,
            ioDispatcher = Dispatchers.Unconfined,
        )
        installDomainApp(
            jwtService,
            routeRepository,
            walkRepository,
            participantRepository = participantRepository,
            chatRepository = chatRepository,
            chatPushNotifier = notifier,
            mediaService = mediaService,
            profileService = ProfileService(
                repository = profileRepository,
                ioDispatcher = Dispatchers.Unconfined,
                routeRepository = routeRepository,
            ),
            friendService = FriendService(
                repository = friendRepository,
                profileRepository = profileRepository,
                ioDispatcher = Dispatchers.Unconfined,
                chatPushNotifier = notifier,
            ),
            notificationService = notificationService,
            directMessageService = DirectMessageService(
                repository = directMessageRepository,
                friendRepository = friendRepository,
                mediaRepository = InMemoryMediaRepository(),
                ioDispatcher = Dispatchers.Unconfined,
            ),
        )
    }

    private suspend fun awaitFor(userId: Long, count: Int) = withTimeout(5_000) {
        while (notificationRepository.containedIn(userId).size < count) delay(10)
        notificationRepository.containedIn(userId)
    }

    private suspend fun HttpClient.createRoute(title: String = "Весенняя прогулка"): Long {
        val response = post("/api/v1/routes") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{"title":"$title"}""")
        }
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        return jsonOf(response.bodyAsText())["id"].toString().toLong()
    }

    private suspend fun HttpClient.join(routeId: Long, token: String) =
        post("/api/v1/routes/$routeId/join") { bearer(token) }

    private suspend fun HttpClient.sendDirect(token: String, to: Long, text: String) =
        post("/api/v1/direct-messages/$to") {
            bearer(token)
            contentType(ContentType.Application.Json)
            setBody("""{"text":"$text"}""")
        }

    private suspend fun HttpClient.notifications(token: String, query: String = "") =
        get("/api/v1/notifications$query") { bearer(token) }

    private suspend fun HttpClient.markRead(token: String, ids: List<Long>) =
        post("/api/v1/notifications/read") {
            bearer(token)
            contentType(ContentType.Application.Json)
            setBody("""{"ids":[${ids.joinToString(",")}]}""")
        }

    private fun JsonObject.items(): List<JsonObject> = array("items").map { it.jsonObject }

    // -----------------------------------------------------------------------
    // Endpoint preconditions
    // -----------------------------------------------------------------------

    @Test
    fun `notification endpoints require jwt and validate pagination`() = testApplication {
        installApp()

        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/notifications").status)
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.post("/api/v1/notifications/read") {
                contentType(ContentType.Application.Json)
                setBody("""{"ids":[1]}""")
            }.status,
        )

        val empty = client.notifications(aliceToken)
        assertEquals(HttpStatusCode.OK, empty.status, empty.bodyAsText())
        assertTrue(jsonOf(empty.bodyAsText()).items().isEmpty())

        val emptyMark = client.markRead(aliceToken, emptyList())
        assertEquals(HttpStatusCode.OK, emptyMark.status, emptyMark.bodyAsText())
        assertEquals(0L, jsonOf(emptyMark.bodyAsText())["marked"].toString().toLong())

        listOf("?afterId=-1", "?afterId=abc", "?limit=0", "?limit=201", "?limit=abc").forEach { query ->
            val response = client.notifications(aliceToken, query)
            assertEquals(HttpStatusCode.BadRequest, response.status, "query: $query (${response.bodyAsText()})")
            assertEquals("validation_error", jsonOf(response.bodyAsText()).text("error"), "query: $query")
        }
    }

    // -----------------------------------------------------------------------
    // Direct messages + read/pagination
    // -----------------------------------------------------------------------

    @Test
    fun `direct messages fill the recipient inbox with polling and mark-read semantics`() = testApplication {
        installApp()

        // Persist one at a time so ids strictly follow the send order.
        listOf("раз", "два", "три").forEachIndexed { index, text ->
            val sent = client.sendDirect(aliceToken, 2L, text)
            assertEquals(HttpStatusCode.Created, sent.status, sent.bodyAsText())
            awaitFor(2L, index + 1)
        }

        val all = client.notifications(bobToken)
        assertEquals(HttpStatusCode.OK, all.status, all.bodyAsText())
        val items = jsonOf(all.bodyAsText()).items()
        assertEquals(3, items.size)
        assertEquals(listOf("alice: раз", "alice: два", "alice: три"), items.map { it.text("body") })
        // Ascending by id.
        assertEquals(items.map { it.text("id").toLong() }.sorted(), items.map { it.text("id").toLong() })
        items.forEach { item ->
            assertEquals("DIRECT_MESSAGE", item.text("type"))
            assertEquals("Новое сообщение", item.text("title"))
            assertEquals(1L, item["actorId"].toString().toLong())
            assertEquals("alice", item.text("actorName"))
            assertFalse(item.containsKey("routeId"))
            assertFalse(item.containsKey("routeTitle"))
            assertFalse(item.containsKey("inviteCode"))
            assertFalse(item["read"].toString().toBooleanStrict())
            assertTrue(item.text("createdAt").isNotBlank())
        }

        // The sender never sees their own outgoing message in their inbox.
        val aliceInbox = client.notifications(aliceToken)
        assertTrue(jsonOf(aliceInbox.bodyAsText()).items().isEmpty())

        val ids = items.map { it.text("id").toLong() }

        // limit without afterId: the latest `limit` rows, still ascending.
        val latest = client.notifications(bobToken, "?limit=2")
        assertEquals(listOf(ids[1], ids[2]), jsonOf(latest.bodyAsText()).items().map { it.text("id").toLong() })

        // afterId cursor: strictly greater ids, ascending, at most `limit`.
        val afterFirst = client.notifications(bobToken, "?afterId=${ids[0]}&limit=1")
        assertEquals(listOf(ids[1]), jsonOf(afterFirst.bodyAsText()).items().map { it.text("id").toLong() })
        val afterLast = client.notifications(bobToken, "?afterId=${ids[2]}")
        assertTrue(jsonOf(afterLast.bodyAsText()).items().isEmpty())
        val afterZero = client.notifications(bobToken, "?afterId=0")
        assertEquals(ids, jsonOf(afterZero.bodyAsText()).items().map { it.text("id").toLong() })

        // Another user cannot mark Bob's rows read.
        val foreignMark = client.markRead(aliceToken, ids)
        assertEquals(HttpStatusCode.OK, foreignMark.status, foreignMark.bodyAsText())
        assertEquals(0L, jsonOf(foreignMark.bodyAsText())["marked"].toString().toLong())
        assertTrue(jsonOf(client.notifications(bobToken).bodyAsText()).items().none { it["read"].toString().toBooleanStrict() })

        // Duplicate + unknown ids: only Bob's own unread rows are counted.
        val firstMark = client.markRead(bobToken, listOf(ids[0], ids[0], 999_999L))
        assertEquals(1L, jsonOf(firstMark.bodyAsText())["marked"].toString().toLong())
        val afterFirstRead = jsonOf(client.notifications(bobToken).bodyAsText()).items()
        assertEquals(listOf(true, false, false), afterFirstRead.map { it["read"].toString().toBooleanStrict() })

        // Repeat is a no-op.
        val repeat = client.markRead(bobToken, listOf(ids[0]))
        assertEquals(0L, jsonOf(repeat.bodyAsText())["marked"].toString().toLong())
        assertEquals(listOf(true, false, false), jsonOf(client.notifications(bobToken).bodyAsText()).items().map { it["read"].toString().toBooleanStrict() })

        val rest = client.markRead(bobToken, listOf(ids[1], ids[2]))
        assertEquals(2L, jsonOf(rest.bodyAsText())["marked"].toString().toLong())
        assertEquals(listOf(true, true, true), jsonOf(client.notifications(bobToken).bodyAsText()).items().map { it["read"].toString().toBooleanStrict() })

        // Calling with empty ids after reads still returns marked 0.
        val emptyAgain = client.markRead(bobToken, emptyList())
        assertEquals(0L, jsonOf(emptyAgain.bodyAsText())["marked"].toString().toLong())
    }

    // -----------------------------------------------------------------------
    // Route events
    // -----------------------------------------------------------------------

    @Test
    fun `route join and leave persist USER_JOINED and USER_LEFT for the other members`() = testApplication {
        installApp()
        val routeId = client.createRoute()

        val join = client.join(routeId, bobToken)
        assertEquals(HttpStatusCode.Created, join.status, join.bodyAsText())
        val aliceRows = awaitFor(1L, 1)
        assertEquals(1, aliceRows.size)
        val joined = aliceRows.single()
        assertEquals("USER_JOINED", joined.type)
        assertEquals("Новый участник", joined.title)
        assertEquals("bob присоединился к маршруту", joined.body)
        assertEquals(2L, joined.actorId)
        assertEquals("bob", joined.actorName)
        assertEquals(routeId, joined.routeId)
        assertEquals("Весенняя прогулка", joined.routeTitle)
        assertFalse(joined.read)
        assertTrue(notificationRepository.containedIn(2L).isEmpty(), "actor must not get their own join")

        val leave = client.delete("/api/v1/routes/$routeId/join") { bearer(bobToken) }
        assertEquals(HttpStatusCode.OK, leave.status, leave.bodyAsText())
        val afterLeave = awaitFor(1L, 2)
        val left = afterLeave.last()
        assertEquals("USER_LEFT", left.type)
        assertEquals("Участник вышел", left.title)
        assertEquals("bob покинул маршрут", left.body)
        assertEquals(2L, left.actorId)
        assertEquals("bob", left.actorName)
        assertEquals(routeId, left.routeId)
        assertEquals("Весенняя прогулка", left.routeTitle)
        assertTrue(notificationRepository.containedIn(2L).isEmpty())
    }

    @Test
    fun `route update, points update and cancellation persist typed notifications with route title`() =
        testApplication {
            installApp()
            val routeId = client.createRoute()
            client.join(routeId, bobToken)
            awaitFor(1L, 1)

            val update = client.put("/api/v1/routes/$routeId") {
                bearer(aliceToken)
                contentType(ContentType.Application.Json)
                setBody("""{"title":"Прогулка у канала"}""")
            }
            assertEquals(HttpStatusCode.OK, update.status, update.bodyAsText())
            val afterUpdate = awaitFor(2L, 1)
            val updated = afterUpdate.single()
            assertEquals("ROUTE_UPDATED", updated.type)
            assertEquals("Маршрут изменён", updated.title)
            assertEquals("Детали маршрута обновлены", updated.body)
            assertEquals(1L, updated.actorId)
            assertEquals(routeId, updated.routeId)
            assertEquals("Прогулка у канала", updated.routeTitle)
            assertTrue(updated.inviteCode == null && !updated.read)

            val points = client.put("/api/v1/routes/$routeId/points") {
                bearer(aliceToken)
                contentType(ContentType.Application.Json)
                setBody("""{"points":[{"latitude":55.75,"longitude":37.61,"kind":"start"}]}""")
            }
            assertEquals(HttpStatusCode.OK, points.status, points.bodyAsText())
            val afterPoints = awaitFor(2L, 2)
            val pointsRow = afterPoints.last()
            assertEquals("ROUTE_UPDATED", pointsRow.type)
            assertEquals("Точки маршрута обновлены", pointsRow.body)
            assertEquals("Прогулка у канала", pointsRow.routeTitle)
            assertEquals(routeId, pointsRow.routeId)
            assertEquals(1L, pointsRow.actorId)

            val deleted = client.delete("/api/v1/routes/$routeId") { bearer(aliceToken) }
            assertEquals(HttpStatusCode.NoContent, deleted.status, deleted.bodyAsText())
            val afterCancel = awaitFor(2L, 3)
            val cancelled = afterCancel.last()
            assertEquals("ROUTE_CANCELLED", cancelled.type)
            assertEquals("Маршрут отменён", cancelled.title)
            assertEquals("Маршрут отменён", cancelled.body)
            // The route title is snapshotted before the soft delete.
            assertEquals("Прогулка у канала", cancelled.routeTitle)
            assertEquals(routeId, cancelled.routeId)
            assertEquals(1L, cancelled.actorId)

            // Alice only got Bob's join; Bob got the three route events (not his own join).
            assertEquals(listOf("USER_JOINED"), notificationRepository.containedIn(1L).map { it.type })
            assertEquals(
                listOf("ROUTE_UPDATED", "ROUTE_UPDATED", "ROUTE_CANCELLED"),
                notificationRepository.containedIn(2L).map { it.type },
            )
        }

    @Test
    fun `accepted invite persists USER_JOINED for existing route members`() = testApplication {
        installApp()
        val routeId = client.createRoute()
        client.join(routeId, bobToken)
        awaitFor(1L, 1)

        val invite = client.post("/api/v1/routes/$routeId/invites") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("{}")
        }
        assertEquals(HttpStatusCode.Created, invite.status, invite.bodyAsText())
        val code = jsonOf(invite.bodyAsText()).text("code")

        val accepted = client.post("/api/v1/invites/$code/accept") { bearer(carolToken) }
        assertEquals(HttpStatusCode.Created, accepted.status, accepted.bodyAsText())

        val aliceRows = awaitFor(1L, 2)
        val forAlice = aliceRows.last()
        assertEquals("USER_JOINED", forAlice.type)
        assertEquals("Новый участник", forAlice.title)
        assertEquals("carol присоединился по приглашению", forAlice.body)
        assertEquals(3L, forAlice.actorId)
        assertEquals("carol", forAlice.actorName)
        assertEquals(routeId, forAlice.routeId)
        assertEquals("Весенняя прогулка", forAlice.routeTitle)

        val bobRows = awaitFor(2L, 1)
        assertEquals("USER_JOINED", bobRows.single().type)
        assertEquals("carol присоединился по приглашению", bobRows.single().body)
        assertEquals(3L, bobRows.single().actorId)
        assertEquals(routeId, bobRows.single().routeId)
        assertTrue(notificationRepository.containedIn(3L).isEmpty(), "invite acceptor is the actor")
    }

    @Test
    fun `friend invite persists ROUTE_INVITE with invite code for targeted friends only`() = testApplication {
        installApp()
        val routeId = client.createRoute()

        val invited = client.post("/api/v1/routes/$routeId/invite-friends") {
            bearer(aliceToken)
            contentType(ContentType.Application.Json)
            setBody("""{"userIds":[2,3,4]}""")
        }
        assertEquals(HttpStatusCode.OK, invited.status, invited.bodyAsText())
        val code = jsonOf(invited.bodyAsText()).text("code")
        assertTrue(code.isNotBlank())

        val bobRows = awaitFor(2L, 1)
        val carolRows = awaitFor(3L, 1)
        listOf(bobRows.single(), carolRows.single()).forEach { row ->
            assertEquals("ROUTE_INVITE", row.type)
            assertEquals("Приглашение в маршрут", row.title)
            assertEquals("alice приглашает в маршрут «Весенняя прогулка». Код: $code", row.body)
            assertEquals(1L, row.actorId)
            assertEquals("alice", row.actorName)
            assertEquals(routeId, row.routeId)
            assertEquals("Весенняя прогулка", row.routeTitle)
            assertEquals(code, row.inviteCode)
            assertTrue(!row.read)
        }
        // User 4 is not Alice's friend and never receives the invite; Alice is the actor.
        assertTrue(notificationRepository.containedIn(4L).isEmpty())
        assertTrue(notificationRepository.containedIn(1L).isEmpty())
    }

    @Test
    fun `friend request and acceptance persist FRIEND_REQUEST and FRIEND_ACCEPTED`() = testApplication {
        installApp()

        // Alice sends a friend request to Bob (push is disabled: NoopPushSender).
        val sent = client.post("/api/v1/friends/requests/by-user/2") { bearer(aliceToken) }
        assertEquals(HttpStatusCode.OK, sent.status, sent.bodyAsText())
        val outgoing = jsonOf(sent.bodyAsText()).array("outgoing")
        assertEquals(1, outgoing.size)
        val requestId = outgoing.single().jsonObject.text("id").toLong()

        val bobRows = awaitFor(2L, 1)
        val requestRow = bobRows.single()
        assertEquals("FRIEND_REQUEST", requestRow.type)
        assertEquals("Заявка в друзья", requestRow.title)
        assertEquals("alice хочет добавить вас в друзья", requestRow.body)
        assertEquals(1L, requestRow.actorId)
        assertEquals("alice", requestRow.actorName)
        assertTrue(requestRow.routeId == null && requestRow.routeTitle == null && requestRow.inviteCode == null)
        assertFalse(requestRow.read)
        assertTrue(notificationRepository.containedIn(1L).isEmpty(), "the requester is the actor")

        // Bob accepts: Alice gets FRIEND_ACCEPTED with the same wording as the push.
        val accepted = client.post("/api/v1/friends/requests/$requestId/accept") { bearer(bobToken) }
        assertEquals(HttpStatusCode.OK, accepted.status, accepted.bodyAsText())

        val aliceRows = awaitFor(1L, 1)
        val acceptedRow = aliceRows.single()
        assertEquals("FRIEND_ACCEPTED", acceptedRow.type)
        assertEquals("Заявка принята", acceptedRow.title)
        assertEquals("bob принял(а) вашу заявку в друзья", acceptedRow.body)
        assertEquals(2L, acceptedRow.actorId)
        assertEquals("bob", acceptedRow.actorName)
        assertTrue(acceptedRow.routeId == null && acceptedRow.routeTitle == null && acceptedRow.inviteCode == null)
        assertFalse(acceptedRow.read)

        // Accepting does not duplicate the request row.
        assertEquals(1, notificationRepository.containedIn(2L).size)
    }
}
