package com.walkingtogether.core.security

import at.favre.lib.crypto.bcrypt.BCrypt

/**
 * BCrypt password hashing.
 *
 * @param cost BCrypt work factor. Production default is 12; tests may use a lower value.
 */
class PasswordHasher(private val cost: Int = DEFAULT_COST) {

    init {
        require(cost in MIN_COST..MAX_COST) { "BCrypt cost must be between $MIN_COST and $MAX_COST" }
    }

    fun hash(password: String): String {
        require(password.toByteArray(Charsets.UTF_8).size <= MAX_PASSWORD_BYTES) {
            "Password must be at most $MAX_PASSWORD_BYTES bytes (BCrypt limit)"
        }
        return BCrypt.withDefaults().hashToString(cost, password.toCharArray())
    }

    /**
     * Verifies [password] against a BCrypt [hash].
     * A malformed stored hash is treated as a non-match instead of leaking an exception.
     */
    fun verify(password: String, hash: String): Boolean =
        try {
            BCrypt.verifyer().verify(password.toCharArray(), hash).verified
        } catch (_: IllegalArgumentException) {
            false
        }

    companion object {
        const val DEFAULT_COST = 12
        const val MIN_COST = 4
        const val MAX_COST = 16
        const val MAX_PASSWORD_BYTES = 72
    }
}
