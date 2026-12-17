package com.walkingtogether.core.http

import kotlin.test.Test
import kotlin.test.assertFailsWith

class RateLimiterTest {
    @Test
    fun `blocks after the limit and allows again after the window`() {
        var now = 1_000_000L
        val limiter = RateLimiter { now }
        repeat(3) { limiter.check("login:a@example.com", limit = 3, windowSeconds = 60) }
        assertFailsWith<RateLimitException> {
            limiter.check("login:a@example.com", limit = 3, windowSeconds = 60)
        }
        // Another key is unaffected.
        limiter.check("login:b@example.com", limit = 3, windowSeconds = 60)
        now += 61_000L
        limiter.check("login:a@example.com", limit = 3, windowSeconds = 60)
    }
}
