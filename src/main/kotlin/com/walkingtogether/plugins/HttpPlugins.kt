package com.walkingtogether.plugins

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.deflate
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.request.path
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import org.slf4j.event.Level
import kotlin.time.Duration.Companion.seconds

/**
 * Cross-cutting HTTP plugins: request logging (no headers/query strings, so no secrets),
 * security headers, compression and CORS.
 */
fun Application.configureHttpPlugins() {
    install(CallLogging) {
        level = Level.INFO
        filter { call -> !call.request.path().startsWith("/health") }
        // Default format: method + path + status + duration. No Authorization headers.
    }

    install(DefaultHeaders) {
        header("X-Content-Type-Options", "nosniff")
        header("X-Frame-Options", "DENY")
        header("Referrer-Policy", "no-referrer")
    }

    install(Compression) {
        gzip()
        deflate()
    }

    install(CORS) {
        // Native Android client does not need CORS; this keeps web/admin clients usable.
        // Restrict the host list before exposing the service publicly.
        anyHost()
        allowHeader(HttpHeaders.ContentType)
        allowHeader(HttpHeaders.Authorization)
        allowMethod(HttpMethod.Get)
        allowMethod(HttpMethod.Post)
        allowMethod(HttpMethod.Put)
        allowMethod(HttpMethod.Patch)
        allowMethod(HttpMethod.Delete)
    }

    // WebSocket chat feed. `pingPeriod` is the server heartbeat; a client that
    // stops answering pings within `timeout` is disconnected and cleaned up by
    // the route handler's `finally`.
    install(WebSockets) {
        pingPeriod = 15.seconds
        timeout = 30.seconds
        maxFrameSize = 64 * 1024
        masking = false
    }
}
