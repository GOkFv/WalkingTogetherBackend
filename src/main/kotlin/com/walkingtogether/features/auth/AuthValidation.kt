package com.walkingtogether.features.auth

import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.features.auth.models.RegisterRequest

data class ValidatedRegistration(
    val email: String,
    val password: String,
    val username: String,
)

/**
 * Server-side input validation and normalization for auth endpoints.
 * All failures are [ValidationException] -> HTTP 400 with a JSON body.
 */
object AuthValidation {

    private val EMAIL_REGEX = Regex("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

    const val MIN_PASSWORD_LENGTH = 6
    const val MAX_PASSWORD_BYTES = 72
    const val MIN_USERNAME_LENGTH = 3
    const val MAX_USERNAME_LENGTH = 50
    const val MAX_EMAIL_LENGTH = 255

    fun normalizeEmail(raw: String): String = raw.trim().lowercase()

    fun validateRegister(request: RegisterRequest): ValidatedRegistration {
        val email = normalizeEmail(request.email)
        validateEmail(email)

        if (request.password.length < MIN_PASSWORD_LENGTH) {
            throw ValidationException("Password must be at least $MIN_PASSWORD_LENGTH characters long")
        }
        if (request.password.toByteArray(Charsets.UTF_8).size > MAX_PASSWORD_BYTES) {
            throw ValidationException("Password must be at most $MAX_PASSWORD_BYTES bytes long")
        }

        val username = request.username?.trim()?.takeIf { it.isNotEmpty() }
        if (username != null && username.length !in MIN_USERNAME_LENGTH..MAX_USERNAME_LENGTH) {
            throw ValidationException(
                "Username must be between $MIN_USERNAME_LENGTH and $MAX_USERNAME_LENGTH characters long"
            )
        }

        return ValidatedRegistration(
            email = email,
            password = request.password,
            username = username ?: generateUsername(email),
        )
    }

    fun validateLogin(email: String, password: String): Pair<String, String> {
        val normalizedEmail = normalizeEmail(email)
        validateEmail(normalizedEmail)
        if (password.isEmpty()) {
            throw ValidationException("Password must not be empty")
        }
        return normalizedEmail to password
    }

    fun generateUsername(email: String): String {
        val localPart = normalizeEmail(email).substringBefore('@')
        val sanitized = localPart.filter { it.isLetterOrDigit() || it == '_' || it == '.' || it == '-' }
        return sanitized.take(MAX_USERNAME_LENGTH).ifBlank { "user" }
    }

    private fun validateEmail(email: String) {
        if (email.length > MAX_EMAIL_LENGTH) {
            throw ValidationException("Email must be at most $MAX_EMAIL_LENGTH characters long")
        }
        if (!EMAIL_REGEX.matches(email)) {
            throw ValidationException("Email is not valid")
        }
    }
}
