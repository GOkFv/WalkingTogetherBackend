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
