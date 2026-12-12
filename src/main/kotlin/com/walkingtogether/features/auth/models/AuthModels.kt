package com.walkingtogether.features.auth.models

import kotlinx.serialization.Serializable

@Serializable
data class RegisterRequest(
    val email: String,
    val password: String,
    /** Optional: when omitted the server derives a username from the email local part. */
    val username: String? = null,
)

@Serializable
data class LoginRequest(
    val email: String,
    val password: String,
)

@Serializable
data class UserResponse(
    val id: Long,
    val email: String,
    val username: String,
    val emailVerified: Boolean,
)

@Serializable
data class AuthResponse(
    val token: String,
)
