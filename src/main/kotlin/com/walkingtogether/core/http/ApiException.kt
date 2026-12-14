package com.walkingtogether.core.http

import io.ktor.http.HttpStatusCode
import kotlinx.serialization.Serializable

/** Uniform error payload: `{"error": "<machine_code>", "message": "<human text>"}`. */
@Serializable
data class ErrorResponse(
    val error: String,
    val message: String,
)

/**
 * Base class for expected, client-facing API errors.
 * Never includes stack traces or internal details in the response.
 */
open class ApiException(
    val status: HttpStatusCode,
    val errorCode: String,
    override val message: String,
) : RuntimeException(message)

/** 400 — request body/field validation failed. */
class ValidationException(message: String) :
    ApiException(HttpStatusCode.BadRequest, "validation_error", message)

/** 401 — missing, invalid or expired credentials. */
class UnauthorizedException(
    message: String = "Authentication required",
    errorCode: String = "unauthorized",
) : ApiException(HttpStatusCode.Unauthorized, errorCode, message)

/** 404 — requested resource does not exist. */
class NotFoundException(message: String = "Resource not found") :
    ApiException(HttpStatusCode.NotFound, "not_found", message)

/** 403 — authenticated, but not allowed to touch this resource (e.g. not the owner). */
class ForbiddenException(
    message: String = "Access to this resource is forbidden",
    errorCode: String = "forbidden",
) : ApiException(HttpStatusCode.Forbidden, errorCode, message)

/** 409 — state conflict, e.g. duplicate email. */
class ConflictException(
    message: String,
    errorCode: String = "conflict",
) : ApiException(HttpStatusCode.Conflict, errorCode, message)

/** 413 — uploaded media exceeds the configured per-kind size limit. */
class PayloadTooLargeException(
    message: String = "Uploaded content is too large",
    errorCode: String = "payload_too_large",
) : ApiException(HttpStatusCode.PayloadTooLarge, errorCode, message)
