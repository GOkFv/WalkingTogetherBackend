package com.walkingtogether.features.chat

import com.walkingtogether.features.chat.models.ChatSocketEvent
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.websocket.Frame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

/**
 * In-process registry of route chat WebSocket sessions and the fan-out point for
 * server-pushed events.
 *
 * A single instance lives for the whole process ([shared]); tests create their own
 * instances. Sessions are keyed by route id and registered while their handler
 * runs. [broadcast] never fails because of one slow/broken client: each send is
 * guarded and a failed session is dropped from the registry.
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
) {

    private val sessions = ConcurrentHashMap<Long, MutableSet<DefaultWebSocketServerSession>>()

    /** Adds [session] to the [routeId] fan-out group; idempotent. */
    fun register(routeId: Long, session: DefaultWebSocketServerSession) {
        sessions.computeIfAbsent(routeId) { ConcurrentHashMap.newKeySet() }.add(session)
    }

    /** Removes [session]; the route entry is dropped once it has no sessions left. */
    fun unregister(routeId: Long, session: DefaultWebSocketServerSession) {
        sessions.computeIfPresent(routeId) { _, routeSessions ->
            routeSessions.remove(session)
            routeSessions.takeIf { it.isNotEmpty() }
        }
    }

    /** Number of live sessions currently registered for [routeId] (tests/metrics). */
    fun sessionCount(routeId: Long): Int = sessions[routeId]?.size ?: 0

    /** Number of live sessions across all routes (tests/metrics). */
    fun totalSessionCount(): Int = sessions.values.sumOf { it.size }

    /** True when [session] receives broadcasts for [routeId] (tests). */
    fun isRegistered(routeId: Long, session: DefaultWebSocketServerSession): Boolean =
        sessions[routeId]?.contains(session) == true

    /**
     * Sends an already serialized [payload] to every session of [routeId].
     * Sessions whose `send` throws are treated as dead and removed.
     */
    suspend fun broadcast(routeId: Long, payload: String) {
        val routeSessions = sessions[routeId]?.toList().orEmpty()
        if (routeSessions.isEmpty()) return

        val dead = mutableListOf<DefaultWebSocketServerSession>()
        for (session in routeSessions) {
            try {
                // A client that stopped reading must not block the REST handler
                // that triggered the broadcast: bounded wait, then drop it.
                val delivered = withTimeoutOrNull(SEND_TIMEOUT) {
                    session.send(Frame.Text(payload))
                } != null
                if (!delivered) dead += session
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                dead += session
            }
        }
        dead.forEach { unregister(routeId, it) }
    }

    /** Serializes [event] and broadcasts it to every session of [routeId]. */
    suspend fun broadcast(routeId: Long, event: ChatSocketEvent) {
        broadcast(routeId, json.encodeToString(ChatSocketEvent.serializer(), event))
    }

    companion object {
        private val SEND_TIMEOUT = 5.seconds

        /** Process-wide singleton used by the application; tests inject fresh hubs. */
        val shared: ChatHub by lazy { ChatHub() }
    }
}
