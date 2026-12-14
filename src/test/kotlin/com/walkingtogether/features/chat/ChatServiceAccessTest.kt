package com.walkingtogether.features.chat

import com.walkingtogether.core.http.ForbiddenException
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.features.participants.InMemoryParticipantRepository
import com.walkingtogether.features.routes.InMemoryRouteRepository
import com.walkingtogether.features.routes.NewRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Access checks used by the WebSocket handshake ([ChatService.ensureAccess]).
 * The REST suite covers the same rule end-to-end; these tests pin the exact
 * 404/403/allow outcome without an HTTP round trip.
 */
class ChatServiceAccessTest {

    private val routeRepository = InMemoryRouteRepository(
        usernames = mapOf(1L to "alice", 2L to "bob", 3L to "carol"),
    )
    private val participantRepository = InMemoryParticipantRepository(routeRepository)
    private val chatRepository = InMemoryChatRepository(routeRepository, participantRepository)
    private val service = ChatService(chatRepository, Dispatchers.Unconfined)

    private suspend fun createRoute(ownerId: Long = 1L): Long = routeRepository.create(
        ownerId,
        NewRoute(
            clientId = null,
            title = "Прогулка",
            description = null,
            city = null,
            type = "WALK",
            difficulty = "EASY",
            startsAt = null,
            maxParticipants = 5,
            interests = null,
            points = emptyList(),
        ),
    ).id

    @Test
    fun `owner is allowed without joining`(): Unit = runBlocking {
        val routeId = createRoute()

        assertEquals(ChatRouteAccess.Allowed(owner = true), service.ensureAccess(1L, routeId))
    }

    @Test
    fun `participant is allowed`(): Unit = runBlocking {
        val routeId = createRoute()
        participantRepository.join(routeId, 2L)

        assertEquals(ChatRouteAccess.Allowed(owner = false), service.ensureAccess(2L, routeId))
    }

    @Test
    fun `stranger is forbidden`(): Unit = runBlocking {
        val routeId = createRoute()
        participantRepository.join(routeId, 2L)

        assertFailsWith<ForbiddenException> { service.ensureAccess(3L, routeId) }
    }

    @Test
    fun `unknown or deleted route is not found`(): Unit = runBlocking {
        assertFailsWith<NotFoundException> { service.ensureAccess(1L, 999_999) }

        val routeId = createRoute()
        routeRepository.softDelete(routeId)

        assertFailsWith<NotFoundException> { service.ensureAccess(1L, routeId) }
    }
}
