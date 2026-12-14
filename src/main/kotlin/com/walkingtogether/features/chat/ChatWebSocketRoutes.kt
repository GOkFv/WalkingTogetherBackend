package com.walkingtogether.features.chat

import com.walkingtogether.core.http.UnauthorizedException
import com.walkingtogether.core.http.requirePathId
import com.walkingtogether.core.security.JwtService
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.install
import io.ktor.server.routing.Route
import io.ktor.server.routing.route
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.webSocket
import io.ktor.util.AttributeKey
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close

private val UserIdKey = AttributeKey<Long>("chat.webSocket.userId")
private val RouteIdKey = AttributeKey<Long>("chat.webSocket.routeId")

/**
 * WebSocket chat feeds:
 *
 * * `GET /api/v1/routes/{id}/chat/ws` — one route ([chatHub].register);
 * * `GET /api/v1/chat/ws` — every route the authenticated user owns or joined
 *   ([chatHub].registerUser). The route set is not fixed at connect time: the
 *   audience is resolved on each broadcast, so joining/leaving a route while the
 *   socket is open takes effect immediately.
 *
 * Both handshakes are intentionally registered outside `authenticate("auth-jwt")`:
 * the Ktor JWT provider only reads the `Authorization` header, while mobile clients
 * that cannot set headers on the upgrade may pass `?token=<JWT>`. Both sources are
 * accepted here, in that order (header wins). The token is never logged.
 *
 * For the per-route socket authentication and route access keep the REST contract:
 * no/invalid token -> HTTP `401`, non-participant -> `403`, unknown/deleted route ->
 * `404` — checked *before* the upgrade, so the client gets a JSON error instead of
 * a socket that is immediately closed. The user-level socket only requires a valid
 * token (`401` otherwise); it carries no route, so there is nothing else to check
 * up front. If the upgrade somehow happens without those attributes, the handler
 * closes the session with `1008` (policy violation).
 *
 * The sockets are server -> client only: messages are sent with
 * `POST /api/v1/routes/{id}/messages`, and the POST handler pushes the stored
 * message here. Incoming client frames are ignored (the plugin still handles
 * ping/pong and close frames); the read loop just keeps the session alive.
 */
fun Route.chatWebSocketRoutes(
    chatService: ChatService,
    jwtService: JwtService,
    chatHub: ChatHub,
) {
    val routeAccessPlugin = createRouteScopedPlugin("ChatWebSocketAccess") {
        onCall { call ->
            val userId = ChatWebSocketAuth.authenticate(jwtService, call)
                ?: throw UnauthorizedException("Missing or invalid token")
            val routeId = call.requirePathId()

            chatService.ensureAccess(userId, routeId)

            call.attributes.put(UserIdKey, userId)
            call.attributes.put(RouteIdKey, routeId)
        }
    }

    val userAccessPlugin = createRouteScopedPlugin("ChatUserWebSocketAccess") {
        onCall { call ->
            val userId = ChatWebSocketAuth.authenticate(jwtService, call)
                ?: throw UnauthorizedException("Missing or invalid token")
            call.attributes.put(UserIdKey, userId)
        }
    }

    route("/routes/{id}/chat/ws") {
        install(routeAccessPlugin)

        webSocket {
            val routeId = call.attributes.getOrNull(RouteIdKey)
            if (call.attributes.getOrNull(UserIdKey) == null || routeId == null) {
                close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Unauthorized"))
                return@webSocket
            }

            chatHub.register(routeId, this)
            try {
                drainIncoming()
            } finally {
                chatHub.unregister(routeId, this)
            }
        }
    }

    // User-level feed: no route id, so the handler only needs the authenticated user.
    route("/chat/ws") {
        install(userAccessPlugin)

        webSocket {
            val userId = call.attributes.getOrNull(UserIdKey)
            if (userId == null) {
                close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Unauthorized"))
                return@webSocket
            }

            chatHub.registerUser(userId, this)
            try {
                drainIncoming()
            } finally {
                chatHub.unregisterUser(userId, this)
            }
        }
    }
}

/**
 * Reads and discards client frames until close: this keeps backpressure and the
 * close handshake intact. Incoming payloads are intentionally ignored (server ->
 * client only).
 */
private suspend fun DefaultWebSocketServerSession.drainIncoming() {
    for (frame in incoming) {
        if (frame is Frame.Close) break
    }
}

/**
 * Token extraction and validation for the WebSocket handshake.
 *
 * Split out as a pure object so the header/query precedence and JWT failure
 * modes are unit-testable without a server.
 */
internal object ChatWebSocketAuth {

    private const val BEARER_PREFIX = "Bearer "
    private const val QUERY_PARAMETER = "token"

    /** `Authorization: Bearer <jwt>` first, then the `token` query parameter. */
    fun extractToken(authorizationHeader: String?, queryToken: String?): String? {
        val header = authorizationHeader?.trim().orEmpty()
        if (header.startsWith(BEARER_PREFIX, ignoreCase = true)) {
            val headerToken = header.substring(BEARER_PREFIX.length).trim()
            if (headerToken.isNotEmpty()) return headerToken
        }
        return queryToken?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Verified `userId` claim, or `null` for a missing/invalid/expired token. */
    fun userId(jwtService: JwtService, token: String?): Long? {
        if (token.isNullOrEmpty()) return null
        val payload = runCatching { jwtService.verifier().verify(token) }.getOrNull()
            ?: return null
        return runCatching { payload.getClaim(JwtService.USER_ID_CLAIM).asLong() }
            .getOrNull()
            ?.takeIf { it > 0 }
    }

    /** Authenticates a call from its header/query token. */
    fun authenticate(jwtService: JwtService, call: ApplicationCall): Long? = userId(
        jwtService,
        extractToken(
            authorizationHeader = call.request.headers[HttpHeaders.Authorization],
            queryToken = call.request.queryParameters[QUERY_PARAMETER],
        ),
    )
}
