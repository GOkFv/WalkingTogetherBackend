package com.walkingtogether.features.auth.models

import java.time.OffsetDateTime

/**
 * Internal user entity. Deliberately NOT `@Serializable`: [passwordHash] must never
 * be leaked through the API — use [UserResponse] for responses.
 */
data class User(
    val id: Long,
    val email: String,
    val passwordHash: String,
    val username: String,
    val emailVerified: Boolean,
    val createdAt: OffsetDateTime,
    val tokenVersion: Int = 0,
)
