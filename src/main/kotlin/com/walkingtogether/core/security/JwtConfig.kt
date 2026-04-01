package com.walkingtogether.core.security

import com.auth0.jwt.JWT
import io.ktor.server.auth.jwt.*

object JwtConfig {

    fun configure(config: JWTAuthenticationProvider.Config) {

        config.realm = "access"

        config.verifier(
            JWT
                .require(JwtService.getAlgorithm())
                .withAudience("walkingtogether")
                .withIssuer("walkingtogether")
                .build()
        )

        config.validate { credential ->
            val userId = credential.payload.getClaim("userId").asInt()
            println("JWT userId = $userId")
            if (userId != null) {
                JWTPrincipal(credential.payload)
            } else {
                null
            }
        }
    }
}