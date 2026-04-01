package com.walkingtogether.plugins

import com.walkingtogether.core.security.JwtService
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.auth.jwt.*

fun Application.configureSecurity() {

    val secret = "secret" // потом вынесем
    val issuer = "walkingtogether"
    val audience = "walkingtogether"

    install(Authentication) {
        jwt("auth-jwt") {
            verifier(
                JWT
                    .require(JwtService.getAlgorithm())
                    .withAudience("walkingtogether")
                    .withIssuer("walkingtogether")
                    .build()
            )

            validate { credential ->
                val userId = credential.payload.getClaim("userId").asInt()
                if (userId != null) JWTPrincipal(credential.payload) else null
            }
        }
    }
}
