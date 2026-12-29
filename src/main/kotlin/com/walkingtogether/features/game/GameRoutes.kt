package com.walkingtogether.features.game

import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.core.http.intQuery
import com.walkingtogether.core.http.receiveJson
import com.walkingtogether.core.http.requirePathId
import com.walkingtogether.core.http.requireUserId
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

private const val DEFAULT_LEADERBOARD_LIMIT = 50
private const val MAX_LEADERBOARD_LIMIT = 100

/**
 * `/api/v1/game` endpoints. Wired inside `authenticate("auth-jwt")` by
 * `configureRouting`, so every handler has a JWT user and owns its session.
 */
fun Route.gameRoutes(gameService: GameService) {
    route("/game") {

        // Fresh session -> 201; active session resumed -> 200.
        post("/sessions") {
            val request = call.receiveJson<StartGameRequest>()
            val outcome = gameService.start(call.requireUserId(), request)
            call.respond(
                if (outcome.created) HttpStatusCode.Created else HttpStatusCode.OK,
                outcome.state,
            )
        }

        // `{"session": GameStateDto|null}` — the null case is written explicitly
        // because the global serializer omits null fields.
        get("/sessions/active") {
            val state = gameService.active(call.requireUserId())
            if (state == null) {
                call.respondText("""{"session":null}""", ContentType.Application.Json)
            } else {
                call.respondText(
                    """{"session":${GameJson.encodeToString(GameStateDto.serializer(), state)}}""",
                    ContentType.Application.Json,
                )
            }
        }

        get("/sessions/{id}") {
            call.respond(gameService.state(call.requireUserId(), call.requirePathId()))
        }

        post("/sessions/{id}/location") {
            val id = call.requirePathId()
            val request = call.receiveJson<GameLocationRequest>()
            call.respond(gameService.location(call.requireUserId(), id, request))
        }

        // Optional body: empty / no body means "finish at the last accepted point".
        post("/sessions/{id}/finish") {
            val id = call.requirePathId()
            val request = call.receiveOptionalFinishRequest()
            call.respond(gameService.finish(call.requireUserId(), id, request))
        }

        get("/profile") {
            call.respond(gameService.profile(call.requireUserId()))
        }

        get("/leaderboard") {
            val limit = call.intQuery("limit", DEFAULT_LEADERBOARD_LIMIT, 1, MAX_LEADERBOARD_LIMIT)
            call.respond(gameService.leaderboard(call.requireUserId(), limit))
        }
    }
}

private suspend fun ApplicationCall.receiveOptionalFinishRequest(): FinishGameRequest {
    val body = receiveText().trim()
    if (body.isEmpty()) return FinishGameRequest()
    return try {
        Json { ignoreUnknownKeys = true }.decodeFromString(FinishGameRequest.serializer(), body)
    } catch (_: SerializationException) {
        throw ValidationException("Malformed or invalid JSON body")
    }
}
