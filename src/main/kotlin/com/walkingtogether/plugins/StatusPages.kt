package com.walkingtogether.plugins

import com.walkingtogether.core.http.ApiException
import com.walkingtogether.core.http.ErrorResponse
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.respond
import kotlinx.coroutines.CancellationException

/**
 * Uniform JSON error contract: `{"error": "<code>", "message": "<text>"}`.
 * Internal exceptions are logged but never exposed to clients.
 */
fun Application.configureStatusPages() {
    install(StatusPages) {
        exception<ApiException> { call, cause ->
            call.respond(cause.status, ErrorResponse(cause.errorCode, cause.message))
        }

        exception<ContentTransformationException> { call, _ ->
            call.respond(
                HttpStatusCode.BadRequest,
                ErrorResponse("bad_request", "Malformed or invalid JSON body"),
            )
        }

        exception<BadRequestException> { call, _ ->
            call.respond(
                HttpStatusCode.BadRequest,
                ErrorResponse("bad_request", "Malformed request"),
            )
        }

        exception<Throwable> { call, cause ->
            if (cause is CancellationException) throw cause

            call.application.log.error(
                "Unhandled exception for {} {}",
                call.request.httpMethod.value,
                call.request.path(),
                cause,
            )
            call.respond(
                HttpStatusCode.InternalServerError,
                ErrorResponse("internal_error", "Internal server error"),
            )
        }

        status(HttpStatusCode.NotFound) { call, status ->
            // GET /i/{code} renders its own mobile-friendly HTML 404 page; keep it
            // instead of replacing it with the JSON API error payload.
            if (call.request.path().startsWith("/i/")) return@status
            call.respond(status, ErrorResponse("not_found", "Resource not found"))
        }
    }
}
