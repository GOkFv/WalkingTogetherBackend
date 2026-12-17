package com.walkingtogether.features.profile

import kotlinx.serialization.Serializable

@Serializable
data class ConfirmEmailCodeRequest(val code: String)

@Serializable
data class ChangeEmailRequest(
    val newEmail: String,
    val password: String,
)

/** The code itself is never returned by the API — it only goes by email. */
@Serializable
data class EmailCodeSentResponse(
    val sent: Boolean,
    val expiresInSeconds: Int,
    val resendAfterSeconds: Int,
)

@Serializable
data class ForgotPasswordRequest(val email: String)

@Serializable
data class ResetPasswordRequest(
    val email: String,
    val code: String,
    val newPassword: String,
)
