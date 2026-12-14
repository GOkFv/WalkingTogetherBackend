package com.walkingtogether.features.chat

import com.walkingtogether.features.chat.models.ChatSocketEvent
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.websocket.Frame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

/**
 * In-process registry of chat WebSocket sessions and the fan-out point for
 * server-pushed events.
 *
 * Two kinds of subscriptions are kept:
 *
 * * **route sessions** — one socket per `GET /api/v1/routes/{id}/chat/ws`, keyed by
 *   route id (the route access check happens before the upgrade);
 * * **user sessions** — one socket per `GET /api/v1/chat/ws`, keyed by `userId`.
 *   Such a socket follows *every* route where the user is the owner or a
 *   participant.
 *
 * The audience of a route (owner + participant ids) is supplied by
 * [routeAudience] and is resolved on **every** broadcast, never cached: a user who
 * joins a route (or opens the socket before joining) starts receiving its events
 * immediately, one who left stops at the next event. The lookup costs one query
 * per event and is skipped entirely while nobody is connected through the
 * user-level endpoint.
 *
 * [broadcast] never fails because of one slow/broken client: sends run concurrently,
 * each is bounded by a timeout, and a session whose send fails is dropped from the
 * registry. [dispatch] additionally moves the whole fan-out off the caller's
 * coroutine (REST handler), so a `POST /messages` response never waits for sockets.
 *
 * This is deliberately process-local: with more than one backend instance a
 * message created on instance A is not pushed to clients of instance B. A shared
 * pub/sub broker (Redis, NATS, ...) is required for that setup.
 */
class ChatHub(
    private val json: Json = Json {
        encodeDefaults = true
        explicitNulls = false
    },
    /**
     * Ids of users allowed to read the route chat: its creator plus the rows of
     * `walk_participants`. Called at broadcast time; `emptySet()` is a safe default
     * for hubs that only serve per-route sockets.
     */
    private val routeAudience: suspend (routeId: Long) -> Set<Long> = { emptySet() },
    /** Scope for fire-and-forget fan-out ([dispatch]); tests may inject a direct one. */
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {

    private val log = LoggerFactory.getLogger(ChatHub::class.java)

    private val routeSessions =
        ConcurrentHashMap<Long, MutableSet<DefaultWebSocketServerSession>>()

    private val userSessions =
        ConcurrentHashMap<Long, MutableSet<DefaultWebSocketServerSession>>()

    // -----------------------------------------------------------------------
    // Per-route subscriptions
    // -----------------------------------------------------------------------

    /** Adds [session] to the [routeId] fan-out group; idempotent. */
    fun register(routeId: Long, session: DefaultWebSocketServerSession) {
        routeSessions.computeIfAbsent(routeId) { ConcurrentHashMap.newKeySet() }.add(session)
    }

    /** Removes [session] from [routeId]; the entry is dropped once no sessions are left. */
    fun unregister(routeId: Long, session: DefaultWebSocketServerSession) {
        routeSessions.computeIfPresent(routeId) { _, routeGroup ->
            routeGroup.remove(session)
            routeGroup.takeIf { it.isNotEmpty() }
        }
    }

    /** Number of live per-route sessions registered for [routeId] (tests/metrics). */
    fun sessionCount(routeId: Long): Int = routeSessions[routeId]?.size ?: 0

    /** True when [session] receives broadcasts for [routeId] (tests). */
    fun isRegistered(routeId: Long, session: DefaultWebSocketServerSession): Boolean =
        routeSessions[routeId]?.contains(session) == true

    // -----------------------------------------------------------------------
    // User-level subscriptions (all routes of the user)
    // -----------------------------------------------------------------------

    /** Adds [session] to the [userId] fan-out group; idempotent. */
    fun registerUser(userId: Long, session: DefaultWebSocketServerSession) {
        userSessions.computeIfAbsent(userId) { ConcurrentHashMap.newKeySet() }.add(session)
    }

    /** Removes [session] from [userId]; the entry is dropped once no sessions are left. */
    fun unregisterUser(userId: Long, session: DefaultWebSocketServerSession) {
        userSessions.computeIfPresent(userId) { _, userGroup ->
            userGroup.remove(session)
            userGroup.takeIf { it.isNotEmpty() }
        }
    }

    /** Number of live user-level sessions of [userId] (tests/metrics). */
    fun userSessionCount(userId: Long): Int = userSessions[userId]?.size ?: 0

    /** True while the user has at least one live user-level WebSocket. */
    fun isUserOnline(userId: Long): Boolean = userSessionCount(userId) > 0

    /** True when [session] follows [userId] across all their routes (tests). */
    fun isUserRegistered(userId: Long, session: DefaultWebSocketServerSession): Boolean =
        userSessions[userId]?.contains(session) == true

    /** Number of live sessions across all routes and users (tests/metrics). */
    fun totalSessionCount(): Int =
        routeSessions.values.sumOf { it.size } + userSessions.values.sumOf { it.size }

    // -----------------------------------------------------------------------
    // Fan-out
    // -----------------------------------------------------------------------

    /**
     * Sends an already serialized [payload] to every socket that must see a
     * [routeId] event: the route's own sockets plus the user-level sockets of its
     * current owner/participants (resolved by [routeAudience] right now).
     *
     * The sender is **not** excluded: it receives its own message on every socket,
     * including other devices. The client deduplicates by `message.id` / `clientId`.
     *
     * Sessions whose `send` throws or times out are treated as dead and removed.
     * Sends to different sockets run concurrently, so one slow client costs at most
     * [SEND_TIMEOUT] of the broadcast, not `SEND_TIMEOUT * clients`.
     */
    suspend fun broadcast(routeId: Long, payload: String) {
        val targets = targetsFor(routeId)
        if (targets.isEmpty()) return

        val dead = coroutineScope {
            targets
                .map { session -> async { session to deliver(session, payload) } }
                .awaitAll()
                .filterNot { it.second }
                .map { it.first }
        }
        dead.forEach { forget(it) }
    }

    /** Serializes [event] and broadcasts it to every socket of [routeId]'s audience. */
    suspend fun broadcast(routeId: Long, event: ChatSocketEvent) {
        broadcast(routeId, json.encodeToString(ChatSocketEvent.serializer(), event))
    }

    /**
     * Fire-and-forget broadcast for REST handlers: the fan-out runs in the hub's
     * own scope ([scope], `Dispatchers.IO` by default) and a failure (dead DB,
     * broken socket) can never change the already successful HTTP response.
     *
     * Returns the [Job] so tests can await completion; production callers ignore it.
     */
    fun dispatch(routeId: Long, event: ChatSocketEvent): Job {
        val payload = json.encodeToString(ChatSocketEvent.serializer(), event)
        return scope.launch {
            try {
                broadcast(routeId, payload)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Broadcast is best effort: the message is already stored and the
                // client can catch up through GET /messages?afterId=.
                log.warn("Chat broadcast for route {} failed", routeId, e)
            }
        }
    }

    // -----------------------------------------------------------------------
    // Internals
    // -----------------------------------------------------------------------

    /**
     * Snapshot of every session that must get a [routeId] event. A [LinkedHashSet]
     * keeps the result duplicate-free even in the pathological case where the same
     * socket was registered both per-route and per-user.
     */
    private suspend fun targetsFor(routeId: Long): List<DefaultWebSocketServerSession> {
        val targets = LinkedHashSet<DefaultWebSocketServerSession>()
        routeSessions[routeId]?.let { targets.addAll(it) }

        // No user-level sockets -> no audience query at all (the common case for
        // clients that only use /routes/{id}/chat/ws).
        if (userSessions.isNotEmpty()) {
            for (userId in routeAudience(routeId)) {
                userSessions[userId]?.let { targets.addAll(it) }
            }
        }
        return targets.toList()
    }

    /** `true` when the frame was handed to the socket before [SEND_TIMEOUT]. */
    private suspend fun deliver(
        session: DefaultWebSocketServerSession,
        payload: String,
    ): Boolean = try {
        withTimeoutOrNull(SEND_TIMEOUT) {
            session.send(Frame.Text(payload))
        } != null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    /**
     * Drops a dead session from every group. The key snapshot avoids mutating the
     * map being iterated.
     */
    private fun forget(session: DefaultWebSocketServerSession) {
        routeSessions.keys.toList().forEach { routeId -> unregister(routeId, session) }
        userSessions.keys.toList().forEach { userId -> unregisterUser(userId, session) }
    }

    companion object {
        private val SEND_TIMEOUT = 5.seconds
    }
}
