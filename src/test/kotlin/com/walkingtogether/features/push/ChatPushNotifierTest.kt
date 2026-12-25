package com.walkingtogether.features.push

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
    ) = ChatPushNotifier(
        repository = repository,
        pushSender = fake,
        routeAudience = { audience },
        routeTitle = { title },
    )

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
}
