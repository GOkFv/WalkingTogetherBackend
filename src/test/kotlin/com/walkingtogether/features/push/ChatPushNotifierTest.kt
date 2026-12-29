package com.walkingtogether.features.push

import com.walkingtogether.features.notifications.InMemoryServerNotificationRepository
import com.walkingtogether.features.notifications.NotificationType
import com.walkingtogether.features.notifications.ServerNotificationService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChatPushNotifierTest {

    private val repository = InMemoryPushTokenRepository()

    private fun notifier(
        fake: PushSender,
        audience: Set<Long> = setOf(1L, 2L, 3L),
        title: String? = "Прогулка",
        notificationService: ServerNotificationService? = null,
    ) = ChatPushNotifier(
        repository = repository,
        pushSender = fake,
        routeAudience = { audience },
        routeTitle = { title },
        notificationService = notificationService,
    )

    private fun notificationService(
        notifications: InMemoryServerNotificationRepository,
    ) = ServerNotificationService(repository = notifications, ioDispatcher = Dispatchers.Unconfined)

    @Test
    fun `notifies audience members except sender with title and body prefix`() = runBlocking {
        repository.upsertToken(1L, "owner-token", "RUSTORE")
        repository.upsertToken(2L, "bob-token", "RUSTORE")
        repository.upsertToken(3L, "carol-token", "RUSTORE")
        val fake = FakePushSender()

        // carol has a token but is not part of this route's audience.
        notifier(fake, audience = setOf(1L, 2L))
            .notify(routeId = 5L, senderId = 1L, senderName = "alice", message = "Привет")

        val sent = fake.sent.single()
        assertEquals("bob-token", sent.token)
        assertEquals("alice", sent.title)
        assertEquals("Прогулка: Привет", sent.body)
    }

    @Test
    fun `bare message is used when the route has no title`() = runBlocking {
        repository.upsertToken(2L, "bob-token", "RUSTORE")
        val fake = FakePushSender()

        notifier(fake, audience = setOf(1L, 2L), title = null)
            .notify(routeId = 5L, senderId = 1L, senderName = "alice", message = "Привет")

        assertEquals("Привет", fake.sent.single().body)
    }

    @Test
    fun `only RUSTORE platform tokens are sent`() = runBlocking {
        repository.upsertToken(2L, "rustore-token", "RUSTORE")
        repository.upsertToken(3L, "other-token", "OTHER")
        val fake = FakePushSender()

        notifier(fake).notify(routeId = 5L, senderId = 1L, senderName = "alice", message = "Привет")

        assertEquals(listOf("rustore-token"), fake.sent.map { it.token })
    }

    @Test
    fun `invalid token returned by the provider is deleted`() = runBlocking {
        repository.upsertToken(2L, "bad-token", "RUSTORE")
        repository.upsertToken(3L, "good-token", "RUSTORE")
        val fake = FakePushSender { token ->
            if (token == "bad-token") PushSendResult.InvalidToken else PushSendResult.Sent
        }

        notifier(fake).notify(routeId = 5L, senderId = 1L, senderName = "alice", message = "Привет")

        assertEquals(2, fake.sent.size)
        assertNull(repository.ownerOf("bad-token"))
        assertEquals(3L, repository.ownerOf("good-token"))
    }

    @Test
    fun `failed push is isolated and other tokens still receive`() = runBlocking {
        repository.upsertToken(2L, "failing-token", "RUSTORE")
        repository.upsertToken(3L, "working-token", "RUSTORE")
        val fake = FakePushSender { token ->
            if (token == "failing-token") PushSendResult.Failed(500, "HTTP 500") else PushSendResult.Sent
        }

        notifier(fake).notify(routeId = 5L, senderId = 1L, senderName = "alice", message = "Привет")

        assertEquals(setOf("failing-token", "working-token"), fake.sent.map { it.token }.toSet())
        // A provider failure (not 404) must keep the token for later retries.
        assertEquals(2L, repository.ownerOf("failing-token"))
        assertEquals(3L, repository.ownerOf("working-token"))
    }

    @Test
    fun `disabled sender is a no-op and does not even resolve the audience`() = runBlocking {
        repository.upsertToken(2L, "bob-token", "RUSTORE")
        var audienceCalls = 0
        val fake = FakePushSender(enabled = false)
        val disabled = ChatPushNotifier(
            repository = repository,
            pushSender = fake,
            routeAudience = { audienceCalls++; setOf(1L, 2L) },
            routeTitle = { "Прогулка" },
        )

        disabled.notify(routeId = 5L, senderId = 1L, senderName = "alice", message = "Привет")

        assertTrue(fake.sent.isEmpty())
        assertEquals(0, audienceCalls)
        assertEquals(2L, repository.ownerOf("bob-token"))
    }

    @Test
    fun `dispatch delivers asynchronously and can be awaited`() = runBlocking {
        repository.upsertToken(2L, "bob-token", "RUSTORE")
        val fake = FakePushSender()

        notifier(fake, audience = setOf(1L, 2L))
            .dispatch(routeId = 5L, senderId = 1L, senderName = "alice", message = "Привет")
            .join()

        assertEquals("bob-token", fake.sent.single().token)
    }

    @Test
    fun `route events reach online users because they feed notification center`() = runBlocking {
        repository.upsertToken(2L, "online-token", "RUSTORE")
        val fake = FakePushSender()
        val notifier = ChatPushNotifier(
            repository = repository,
            pushSender = fake,
            routeAudience = { setOf(1L, 2L) },
            routeTitle = { "Прогулка" },
            isUserOnline = { true },
        )

        notifier.notifyRouteEvent(
            routeId = 5L,
            actorId = 1L,
            title = "Новый участник",
            body = "bob присоединился к маршруту",
        )

        val sent = fake.sent.single()
        assertEquals("online-token", sent.token)
        assertTrue(sent.title.contains("Новый участник"))
        assertTrue(sent.body.contains("bob присоединился к маршруту"))
    }

    @Test
    fun `direct message inbox row is persisted even when push is disabled`() = runBlocking {
        val notifications = InMemoryServerNotificationRepository()
        val fake = FakePushSender(enabled = false)
        val offline = notifier(fake, notificationService = notificationService(notifications))

        offline.notifyDirectMessage(targetUserId = 2L, senderId = 1L, actorName = "alice", text = "Привет")
        offline.notifyDirectMessage(targetUserId = 2L, senderId = 1L, actorName = "alice", text = "")

        assertTrue(fake.sent.isEmpty())
        val rows = notifications.containedIn(2L)
        assertEquals(2, rows.size)
        assertEquals(NotificationType.DIRECT_MESSAGE, rows[0].type)
        assertEquals("Новое сообщение", rows[0].title)
        assertEquals("alice: Привет", rows[0].body)
        assertEquals(1L, rows[0].actorId)
        assertEquals("alice", rows[0].actorName)
        assertEquals("alice: 📷 Фото", rows[1].body)
        assertTrue(rows.all { it.routeId == null && !it.read })
        assertTrue(notifications.containedIn(1L).isEmpty())
    }

    @Test
    fun `dispatch direct message persists first and still pushes when enabled`() = runBlocking {
        repository.upsertToken(2L, "bob-token", "RUSTORE")
        val notifications = InMemoryServerNotificationRepository()
        val fake = FakePushSender()
        val notifier = notifier(fake, notificationService = notificationService(notifications))

        notifier.dispatchDirectMessage(targetUserId = 2L, senderId = 1L, actorName = "alice", text = "Привет")
            .join()

        assertEquals("alice: Привет", notifications.containedIn(2L).single().body)
        val sent = fake.sent.single()
        assertEquals("bob-token", sent.token)
        assertEquals("Новое сообщение", sent.title)
        assertEquals("alice: Привет", sent.body)
    }

    @Test
    fun `route event inbox rows go to every recipient except actor even when push is disabled`() =
        runBlocking {
            val notifications = InMemoryServerNotificationRepository()
            val fake = FakePushSender(enabled = false)
            val offline = notifier(
                fake,
                audience = setOf(1L, 2L, 3L),
                notificationService = notificationService(notifications),
            )

            offline.notifyRouteEvent(
                routeId = 5L,
                actorId = 1L,
                title = "Новый участник",
                body = "bob присоединился к маршруту",
                type = NotificationType.USER_JOINED,
                actorName = "alice",
            )

            assertTrue(fake.sent.isEmpty())
            assertTrue(notifications.containedIn(1L).isEmpty(), "actor must not be notified")
            val rows = notifications.stored()
            assertEquals(2, rows.size)
            rows.forEach { row ->
                assertEquals(NotificationType.USER_JOINED, row.type)
                assertEquals("Новый участник", row.title)
                assertEquals("bob присоединился к маршруту", row.body)
                assertEquals(1L, row.actorId)
                assertEquals("alice", row.actorName)
                assertEquals(5L, row.routeId)
                assertEquals("Прогулка", row.routeTitle)
                assertTrue(!row.read && row.inviteCode == null)
            }
        }

    @Test
    fun `route event with explicit recipients persists and pushes, excluding the actor`() = runBlocking {
        repository.upsertToken(2L, "bob-token", "RUSTORE")
        repository.upsertToken(3L, "carol-token", "RUSTORE")
        val notifications = InMemoryServerNotificationRepository()
        val fake = FakePushSender()
        val notifier = notifier(fake, notificationService = notificationService(notifications))

        notifier.notifyRouteEvent(
            routeId = 5L,
            actorId = 1L,
            title = "Маршрут отменён",
            body = "Маршрут отменён",
            recipientIds = setOf(1L, 2L, 3L),
            routeTitleOverride = "Вечерняя прогулка",
            type = NotificationType.ROUTE_CANCELLED,
            actorName = "alice",
        )

        val rows = notifications.stored()
        assertEquals(2, rows.size)
        rows.forEach {
            assertEquals("alice", it.actorName)
            assertEquals(NotificationType.ROUTE_CANCELLED, it.type)
            assertEquals("Вечерняя прогулка", it.routeTitle)
            assertEquals(5L, it.routeId)
        }
        assertEquals(setOf("bob-token", "carol-token"), fake.sent.map { it.token }.toSet())
        assertTrue(fake.sent.all { it.title == "Маршрут отменён" && it.body.contains("Маршрут отменён") })
    }

    @Test
    fun `friend invite inbox row carries route, actor and invite code`() = runBlocking {
        val notifications = InMemoryServerNotificationRepository()
        val fake = FakePushSender(enabled = false)
        val offline = notifier(
            fake,
            audience = setOf(1L, 2L, 3L),
            notificationService = notificationService(notifications),
        )

        offline.notifyFriendInvite(
            routeId = 5L,
            recipientIds = setOf(2L, 3L),
            actorName = "alice",
            code = "ABC123",
            actorId = 1L,
        )

        assertTrue(fake.sent.isEmpty())
        assertTrue(notifications.containedIn(1L).isEmpty())
        val rows = notifications.stored()
        assertEquals(2, rows.size)
        rows.forEach { row ->
            assertEquals(NotificationType.ROUTE_INVITE, row.type)
            assertEquals("Приглашение в маршрут", row.title)
            assertEquals("alice приглашает в маршрут «Прогулка». Код: ABC123", row.body)
            assertEquals(1L, row.actorId)
            assertEquals("alice", row.actorName)
            assertEquals(5L, row.routeId)
            assertEquals("Прогулка", row.routeTitle)
            assertEquals("ABC123", row.inviteCode)
        }
    }

    @Test
    fun `chat message push stays push-only and does not create inbox rows`() = runBlocking {
        repository.upsertToken(2L, "bob-token", "RUSTORE")
        val notifications = InMemoryServerNotificationRepository()
        val fake = FakePushSender()
        val notifier = notifier(fake, notificationService = notificationService(notifications))

        notifier.notify(routeId = 5L, senderId = 1L, senderName = "alice", message = "Привет")

        assertEquals("bob-token", fake.sent.single().token)
        assertTrue(notifications.stored().isEmpty())
    }

    @Test
    fun `friend request and accepted inbox rows persist when push is disabled`() = runBlocking {
        val notifications = InMemoryServerNotificationRepository()
        val fake = FakePushSender(enabled = false)
        val offline = notifier(fake, notificationService = notificationService(notifications))

        offline.notifyFriendRequest(targetUserId = 2L, actorName = "alice", actorId = 1L)
        offline.notifyFriendAccepted(targetUserId = 1L, actorName = "bob", actorId = 2L)

        assertTrue(fake.sent.isEmpty())
        val requestRow = notifications.containedIn(2L).single()
        assertEquals(NotificationType.FRIEND_REQUEST, requestRow.type)
        assertEquals("Заявка в друзья", requestRow.title)
        assertEquals("alice хочет добавить вас в друзья", requestRow.body)
        assertEquals(1L, requestRow.actorId)
        assertEquals("alice", requestRow.actorName)
        assertTrue(
            requestRow.routeId == null && requestRow.routeTitle == null && requestRow.inviteCode == null,
        )
        assertTrue(notifications.containedIn(1L).size == 1)

        val acceptedRow = notifications.containedIn(1L).single()
        assertEquals(NotificationType.FRIEND_ACCEPTED, acceptedRow.type)
        assertEquals("Заявка принята", acceptedRow.title)
        assertEquals("bob принял(а) вашу заявку в друзья", acceptedRow.body)
        assertEquals(2L, acceptedRow.actorId)
        assertEquals("bob", acceptedRow.actorName)
        assertTrue(acceptedRow.routeId == null && acceptedRow.routeTitle == null)
    }

    @Test
    fun `friend request push title and body exactly match the inbox row`() = runBlocking {
        repository.upsertToken(2L, "bob-token", "RUSTORE")
        repository.upsertToken(1L, "alice-token", "RUSTORE")
        val notifications = InMemoryServerNotificationRepository()
        val fake = FakePushSender()
        val notifier = notifier(fake, notificationService = notificationService(notifications))

        notifier.notifyFriendRequest(targetUserId = 2L, actorName = "alice", actorId = 1L)
        notifier.notifyFriendAccepted(targetUserId = 1L, actorName = "bob", actorId = 2L)

        val requestPush = fake.sent.first { it.token == "bob-token" }
        val requestRow = notifications.containedIn(2L).single()
        assertEquals("Заявка в друзья", requestPush.title)
        assertEquals("alice хочет добавить вас в друзья", requestPush.body)
        assertEquals(requestRow.title, requestPush.title)
        assertEquals(requestRow.body, requestPush.body)

        val acceptedPush = fake.sent.first { it.token == "alice-token" }
        val acceptedRow = notifications.containedIn(1L).single()
        assertEquals("Заявка принята", acceptedPush.title)
        assertEquals("bob принял(а) вашу заявку в друзья", acceptedPush.body)
        assertEquals(acceptedRow.title, acceptedPush.title)
        assertEquals(acceptedRow.body, acceptedPush.body)
    }
}
