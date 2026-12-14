package com.walkingtogether.features.push

import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.features.push.models.RegisterPushTokenRequest
import com.walkingtogether.features.push.models.RemovePushTokenRequest
import java.util.Locale

/** Normalized token pair after validation. */
data class PushTokenInput(
    val token: String,
    val platform: String,
)

/**
 * Pure validation for the push-token API. Token: 1..4096 characters after trim.
 * Platform: optional, default `RUSTORE`, uppercase `A-Z0-9_`, at most 32 chars
 * (matches `VARCHAR(32)` in V3).
 */
object PushTokenValidation {

    const val MAX_TOKEN_LENGTH = 4096
    const val DEFAULT_PLATFORM = "RUSTORE"

    private val PLATFORM_REGEX = Regex("[A-Z0-9_]{1,32}")

    fun validateRegister(request: RegisterPushTokenRequest): PushTokenInput {
        val token = validateToken(request.token)
        val rawPlatform = request.platform?.trim().orEmpty()
        val platform = (rawPlatform.ifEmpty { DEFAULT_PLATFORM }).uppercase(Locale.ROOT)
        if (!PLATFORM_REGEX.matches(platform)) {
            throw ValidationException("platform must be 1..32 characters: A-Z, 0-9 or _")
        }
        return PushTokenInput(token = token, platform = platform)
    }

    fun validateRemove(request: RemovePushTokenRequest): String =
        validateToken(request.token)

    /** Shared `token` rule: trimmed, 1..[MAX_TOKEN_LENGTH] characters. */
    fun validateToken(raw: String?): String {
        val token = raw?.trim().orEmpty()
        if (token.isEmpty() || token.length > MAX_TOKEN_LENGTH) {
            throw ValidationException("token must be 1..$MAX_TOKEN_LENGTH characters")
        }
        return token
    }
}
