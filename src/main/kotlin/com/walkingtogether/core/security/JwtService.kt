package com.walkingtogether.core.security

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import java.util.*

object JwtService {

    private const val secret = "secret"
    private const val issuer = "walkingtogether"
    private const val audience = "walkingtogether"

    private val algorithm = Algorithm.HMAC256(secret)

    fun generateToken(userId: Int): String {
        return JWT.create()
            .withAudience(audience)
            .withIssuer(issuer)
            .withClaim("userId", userId)
            .withExpiresAt(Date(System.currentTimeMillis() + 1000 * 60 * 60))
            .sign(algorithm)
    }

    fun getAlgorithm(): Algorithm = algorithm
}