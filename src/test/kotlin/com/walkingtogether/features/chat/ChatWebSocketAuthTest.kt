package com.walkingtogether.features.chat

import com.walkingtogether.core.security.JwtService
import com.walkingtogether.features.domainJwtService
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ChatWebSocketAuthTest {

    private val jwtService = domainJwtService()

    // -----------------------------------------------------------------------
    // Token extraction
    // -----------------------------------------------------------------------

    @Test
    fun `bearer header is used first`() {
        assertEquals(
            "header-token",
            ChatWebSocketAuth.extractToken("Bearer header-token", "query-token"),
        )
    }

    @Test
    fun `bearer scheme is case insensitive and whitespace tolerant`() {
        assertEquals(
            "header-token",
            ChatWebSocketAuth.extractToken("  bearer   header-token  ", "query-token"),
        )
    }

    @Test
    fun `query token is used when the header is missing or not bearer`() {
        assertEquals("query-token", ChatWebSocketAuth.extractToken(null, "query-token"))
        assertEquals("query-token", ChatWebSocketAuth.extractToken("", "query-token"))
        assertEquals("query-token", ChatWebSocketAuth.extractToken("Basic abc", "query-token"))
        assertEquals("query-token", ChatWebSocketAuth.extractToken("Bearer   ", "query-token"))
    }

    @Test
    fun `missing or blank tokens are null`() {
        assertNull(ChatWebSocketAuth.extractToken(null, null))
        assertNull(ChatWebSocketAuth.extractToken("Bearer", "   "))
        assertNull(ChatWebSocketAuth.extractToken("Basic abc", null))
    }

    // -----------------------------------------------------------------------
    // JWT validation
    // -----------------------------------------------------------------------

    @Test
    fun `valid token yields its user id`() {
        val token = jwtService.generateToken(42L)
        assertEquals(42L, ChatWebSocketAuth.userId(jwtService, token))
    }

    @Test
    fun `missing, malformed and foreign tokens are rejected`() {
        assertNull(ChatWebSocketAuth.userId(jwtService, null))
        assertNull(ChatWebSocketAuth.userId(jwtService, ""))
        assertNull(ChatWebSocketAuth.userId(jwtService, "not-a-jwt"))

        val foreign = JwtService(
            secret = "another-secret-0123456789-abcdefghij",
            issuer = "test-issuer",
            audience = "test-audience",
        ).generateToken(42L)
        assertNull(ChatWebSocketAuth.userId(jwtService, foreign))
    }

    @Test
    fun `expired token is rejected`() {
        val expired = jwtService.generateToken(
            userId = 42L,
            issuedAt = Instant.now().minus(Duration.ofHours(2)),
        )
        assertNull(ChatWebSocketAuth.userId(jwtService, expired))
    }

    @Test
    fun `non positive user id claim is rejected`() {
        assertNull(ChatWebSocketAuth.userId(jwtService, jwtService.generateToken(0L)))
        assertNull(ChatWebSocketAuth.userId(jwtService, jwtService.generateToken(-1L)))
    }
}
