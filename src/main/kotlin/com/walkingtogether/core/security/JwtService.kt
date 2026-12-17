package com.walkingtogether.core.security

import com.auth0.jwt.JWT
import com.auth0.jwt.JWTVerifier
import com.auth0.jwt.algorithms.Algorithm
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * Issues and verifies HMAC256 access tokens.
 *
 * The secret, issuer, audience and token lifetime are injected from the environment
 * (see [com.walkingtogether.core.config.AppConfig]) and are never hardcoded.
 */
class JwtService(
    private val secret: String,
    private val issuer: String = "walkingtogether",
    private val audience: String = "walkingtogether",
    private val tokenLifetime: Duration = Duration.ofHours(1),
) {
    private val algorithm: Algorithm = Algorithm.HMAC256(secret)

    init {
        require(secret.isNotBlank()) { "JWT secret must not be blank" }
        require(!tokenLifetime.isNegative && !tokenLifetime.isZero) { "JWT token lifetime must be positive" }
    }

    fun generateToken(
        userId: Long,
        issuedAt: Instant = Instant.now(),
        tokenVersion: Int = 0,
    ): String =
        JWT.create()
            .withIssuer(issuer)
            .withAudience(audience)
            .withSubject(userId.toString())
            .withClaim(USER_ID_CLAIM, userId)
            .withClaim(TOKEN_VERSION_CLAIM, tokenVersion)
            .withIssuedAt(Date.from(issuedAt))
            .withExpiresAt(Date.from(issuedAt.plus(tokenLifetime)))
            .sign(algorithm)

    fun getAlgorithm(): Algorithm = algorithm

    fun verifier(): JWTVerifier = JWT.require(algorithm)
        .withIssuer(issuer)
        .withAudience(audience)
        .build()

    companion object {
        const val USER_ID_CLAIM = "userId"
        const val TOKEN_VERSION_CLAIM = "tokenVersion"
    }
}
