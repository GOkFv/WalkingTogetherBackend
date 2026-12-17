package com.walkingtogether.plugins

import com.walkingtogether.core.http.ErrorResponse
import com.walkingtogether.core.security.JwtService
import com.walkingtogether.features.auth.AuthService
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
fun Application.configureSecurity(jwtService: JwtService, authService: AuthService? = null) {
    install(Authentication) {
        jwt("auth-jwt") {
            realm = "walking-together"
            verifier(jwtService.verifier())

            validate { credential ->
                val userId = runCatching {
                    credential.payload.getClaim(JwtService.USER_ID_CLAIM).asLong()
                }.getOrNull()

                if (userId == null || userId <= 0) return@validate null
                val tokenVersion = runCatching {
                    credential.payload.getClaim(JwtService.TOKEN_VERSION_CLAIM).asInt()
                }.getOrElse { 0 }
                val valid = authService == null || authService.isTokenVersionValid(userId, tokenVersion)
                if (valid) JWTPrincipal(credential.payload) else null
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
