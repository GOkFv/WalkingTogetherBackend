package com.walkingtogether.core.http

import com.walkingtogether.core.security.JwtService
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.request.receive

/**
 * Small helpers shared by the domain routes.
 *
 * `AuthRoutes` keeps its own private copies to avoid touching the auth contract;
 * new domain endpoints use these instead.
 */

/** Reads a JSON body, translating deserialization/content-type failures into a JSON 400. */
suspend inline fun <reified T : Any> ApplicationCall.receiveJson(): T =
    try {
        receive<T>()
    } catch (_: ContentTransformationException) {
        throw ValidationException("Malformed or invalid JSON body")
    } catch (_: BadRequestException) {
        throw ValidationException("Malformed or invalid JSON body")
    }

/** User id from the JWT principal. Never returns a value for a missing/invalid token. */
fun ApplicationCall.requireUserId(): Long {
    val principal = principal<JWTPrincipal>() ?: throw UnauthorizedException()
    return runCatching {
        principal.payload.getClaim(JwtService.USER_ID_CLAIM).asLong()
    }.getOrNull() ?: throw UnauthorizedException("Invalid token payload")
}

/** Positive numeric path parameter such as `/routes/{id}`. */
fun ApplicationCall.requirePathId(name: String = "id"): Long {
    val raw = parameters[name] ?: throw ValidationException("Path parameter '$name' is required")
    return raw.toLongOrNull()?.takeIf { it > 0 }
        ?: throw ValidationException("Path parameter '$name' must be a positive integer")
}

/** Bounded integer query parameter with a default; malformed values are a JSON 400. */
fun ApplicationCall.intQuery(name: String, default: Int, min: Int, max: Int): Int {
    val raw = request.queryParameters[name] ?: return default
    val value = raw.toIntOrNull()
        ?: throw ValidationException("Query parameter '$name' must be an integer")
    if (value !in min..max) {
        throw ValidationException("Query parameter '$name' must be between $min and $max")
    }
    return value
}

/**
 * Optional numeric query parameter such as `afterId`. Missing -> `null`;
 * malformed or out-of-range values are a JSON 400.
 */
fun ApplicationCall.longQuery(name: String, min: Long = 1L): Long? {
    val raw = request.queryParameters[name] ?: return null
    val value = raw.toLongOrNull()
        ?: throw ValidationException("Query parameter '$name' must be an integer")
    if (value < min) {
        throw ValidationException("Query parameter '$name' must be greater than or equal to $min")
    }
    return value
}

/** Default/maximum page size used by the domain list endpoints. */
object Pagination {
    const val DEFAULT_LIMIT = 20
    const val MAX_LIMIT = 100
    const val MAX_OFFSET = 1_000_000
}
