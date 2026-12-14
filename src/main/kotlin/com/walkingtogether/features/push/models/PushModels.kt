package com.walkingtogether.features.push.models

import kotlinx.serialization.Serializable

// ---------------------------------------------------------------------------
// Requests
// ---------------------------------------------------------------------------

/** `POST /api/v1/push/tokens`: `platform` is optional and defaults to `RUSTORE`. */
@Serializable
data class RegisterPushTokenRequest(
    val token: String? = null,
    val platform: String? = null,
)

/** `DELETE /api/v1/push/tokens`: a client may only remove its own token. */
@Serializable
data class RemovePushTokenRequest(
    val token: String? = null,
)

// ---------------------------------------------------------------------------
// Responses
// ---------------------------------------------------------------------------

/** `POST /api/v1/push/tokens` success body (`201` new, `200` updated/reassigned). */
@Serializable
data class PushTokenRegisterResponse(
    val ok: Boolean = true,
)

/** Only the caller's own tokens are ever returned by `GET /api/v1/push/tokens`. */
@Serializable
data class PushTokenDto(
    val id: Long,
    val token: String,
    val platform: String,
    val createdAt: String,
    val updatedAt: String,
)

@Serializable
data class PushTokenListResponse(
    val count: Int,
    val items: List<PushTokenDto>,
)
