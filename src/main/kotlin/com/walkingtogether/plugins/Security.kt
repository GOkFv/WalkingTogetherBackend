package com.walkingtogether.plugins

import com.walkingtogether.core.http.ErrorResponse
import com.walkingtogether.core.security.JwtService
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.response.respond

/**
 * JWT authentication. Secret/issuer/audience come from the [JwtService] instance
 * that is built from environment configuration — never from hardcoded literals.
 */
fun Application.configureSecurity(jwtService: JwtService) {
    install(Authentication) {
        jwt("auth-jwt") {
            realm = "walking-together"
            verifier(jwtService.verifier())

            validate { credential ->
                val userId = runCatching {
                    credential.payload.getClaim(JwtService.USER_ID_CLAIM).asLong()
                }.getOrNull()

                if (userId != null && userId > 0) JWTPrincipal(credential.payload) else null
            }

            // Missing/invalid/expired token -> JSON 401 instead of an empty body.
            challenge { _, _ ->
                call.respond(
                    HttpStatusCode.Unauthorized,
                    ErrorResponse("unauthorized", "Authentication required"),
                )
            }
        }
    }
}
