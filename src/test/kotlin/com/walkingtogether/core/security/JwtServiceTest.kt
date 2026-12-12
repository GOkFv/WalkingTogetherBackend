package com.walkingtogether.core.security

import com.auth0.jwt.exceptions.InvalidClaimException
import com.auth0.jwt.exceptions.SignatureVerificationException
import com.auth0.jwt.exceptions.TokenExpiredException
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class JwtServiceTest {

    private val secret = "jwt-test-secret-0123456789-abcdefghijklmnop"
    private val service = JwtService(
        secret = secret,
        issuer = "test-issuer",
        audience = "test-audience",
        tokenLifetime = Duration.ofMinutes(30),
    )

    @Test
    fun `generated token is valid and contains user id and standard claims`() {
        val token = service.generateToken(42L)

        val decoded = service.verifier().verify(token)
        assertEquals(42L, decoded.getClaim(JwtService.USER_ID_CLAIM).asLong())
        assertEquals("42", decoded.subject)
        assertEquals("test-issuer", decoded.issuer)
        assertTrue(decoded.audience.contains("test-audience"))
        assertNotNull(decoded.issuedAt)
        assertNotNull(decoded.expiresAt)
    }

    @Test
    fun `long user ids survive the round trip`() {
        val userId = Long.MAX_VALUE - 1
        val token = service.generateToken(userId)

        val decoded = service.verifier().verify(token)
        assertEquals(userId, decoded.getClaim(JwtService.USER_ID_CLAIM).asLong())
    }

    @Test
    fun `expired token is rejected`() {
        val token = service.generateToken(
            userId = 1L,
            issuedAt = Instant.now().minus(Duration.ofHours(2)),
        )

        assertFailsWith<TokenExpiredException> { service.verifier().verify(token) }
    }

    @Test
    fun `token signed with a different secret is rejected`() {
        val foreign = JwtService(
            secret = "another-secret-0123456789-abcdefghijkl",
            issuer = "test-issuer",
            audience = "test-audience",
        )

        val token = foreign.generateToken(1L)
        assertFailsWith<SignatureVerificationException> { service.verifier().verify(token) }
    }

    @Test
    fun `token with another audience is rejected`() {
        val otherAudience = JwtService(
            secret = secret,
            issuer = "test-issuer",
            audience = "other-audience",
        )

        val token = otherAudience.generateToken(1L)
        assertFailsWith<InvalidClaimException> { service.verifier().verify(token) }
    }

    @Test
    fun `token from another issuer is rejected`() {
        val otherIssuer = JwtService(
            secret = secret,
            issuer = "other-issuer",
            audience = "test-audience",
        )

        val token = otherIssuer.generateToken(1L)
        assertFailsWith<InvalidClaimException> { service.verifier().verify(token) }
    }

    @Test
    fun `blank secret is rejected`() {
        assertFailsWith<IllegalArgumentException> { JwtService(secret = " ") }
    }

    @Test
    fun `non positive token lifetime is rejected`() {
        assertFailsWith<IllegalArgumentException> { JwtService(secret = secret, tokenLifetime = Duration.ZERO) }
    }
}
