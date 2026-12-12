package com.walkingtogether.features.invites

import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.features.invites.models.CreateInviteRequest

/** Validated create payload: lifetime in hours and the use cap. */
data class NewInviteParams(
    val expiresInHours: Int,
    val maxUses: Int,
)

/**
 * Server-side validation/normalization for the invites API.
 * All failures are [ValidationException] -> HTTP 400 with a JSON body.
 */
object InviteValidation {

    const val DEFAULT_EXPIRES_IN_HOURS = 24
    const val MIN_EXPIRES_IN_HOURS = 1
    const val MAX_EXPIRES_IN_HOURS = 168

    const val DEFAULT_MAX_USES = 10
    const val MIN_MAX_USES = 1
    const val MAX_MAX_USES = 100

    /** Generated codes are 6..10 upper-case alphanumerics (legacy codes included). */
    private val CODE_PATTERN = Regex("^[A-Z0-9]{6,10}$")

    fun validateCreate(request: CreateInviteRequest): NewInviteParams {
        val hours = request.expiresInHours ?: DEFAULT_EXPIRES_IN_HOURS
        if (hours !in MIN_EXPIRES_IN_HOURS..MAX_EXPIRES_IN_HOURS) {
            throw ValidationException(
                "expiresInHours must be between $MIN_EXPIRES_IN_HOURS and $MAX_EXPIRES_IN_HOURS",
            )
        }

        val maxUses = request.maxUses ?: DEFAULT_MAX_USES
        if (maxUses !in MIN_MAX_USES..MAX_MAX_USES) {
            throw ValidationException("maxUses must be between $MIN_MAX_USES and $MAX_MAX_USES")
        }

        return NewInviteParams(hours, maxUses)
    }

    /**
     * Normalizes a path code (`trim` + upper-case) and returns `null` for values
     * that cannot exist; callers map `null` to `404` so malformed codes leak
     * nothing about the store.
     */
    fun normalizeCode(raw: String?): String? {
        val value = raw?.trim()?.uppercase() ?: return null
        return value.takeIf { CODE_PATTERN.matches(it) }
    }
}
