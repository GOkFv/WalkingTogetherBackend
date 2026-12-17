package com.walkingtogether.core.http

import io.ktor.http.HttpStatusCode

/** 429 — a per-account sliding-window limiter for auth/email brute-force protection. */
class RateLimitException(retryAfterSeconds: Long) : ApiException(
    HttpStatusCode.TooManyRequests,
    "too_many_requests",
    "Слишком много попыток. Повторите через $retryAfterSeconds с."
)

/**
 * Small in-process sliding-window limiter. Single instance per AuthService is
 * enough for the current single-instance backend; a multi-instance deployment
 * should move the same keys to Redis/PostgreSQL.
 */
class RateLimiter(private val nowMillis: () -> Long = System::currentTimeMillis) {
    private val attempts = HashMap<String, ArrayDeque<Long>>()

    @Synchronized
    fun check(key: String, limit: Int, windowSeconds: Long) {
        val now = nowMillis()
        val windowMillis = windowSeconds * 1000L
        val queue = attempts.getOrPut(key) { ArrayDeque() }
        while (queue.isNotEmpty() && now - queue.first() >= windowMillis) queue.removeFirst()
        if (queue.size >= limit) {
            val retryAfter = ((queue.first() + windowMillis - now + 999L) / 1000L).coerceAtLeast(1L)
            throw RateLimitException(retryAfter)
        }
        queue.addLast(now)
        if (attempts.size > 10_000) {
            val cutoff = now - windowMillis
            attempts.entries.removeIf { (_, q) -> q.isEmpty() || q.last() < cutoff }
        }
    }
}
