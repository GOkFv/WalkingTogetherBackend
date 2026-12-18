package com.walkingtogether.features.auth

import com.walkingtogether.core.http.UnauthorizedException
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.core.http.RateLimiter
import com.walkingtogether.core.security.JwtService
import com.walkingtogether.features.auth.models.LoginRequest
import com.walkingtogether.features.auth.models.RegisterRequest
import com.walkingtogether.features.profile.EmailVerificationService
import com.walkingtogether.features.profile.ForgotPasswordRequest
import com.walkingtogether.features.profile.ResetPasswordRequest
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route

fun Route.authRoutes(
    authService: AuthService,
    emailService: EmailVerificationService? = null,
    ipRateLimiter: RateLimiter = RateLimiter(),
) {

    route("/auth") {
        post("/register") {
            ipRateLimiter.check("ip:register:${call.clientIp()}", limit = 20, windowSeconds = 3600)
            val request = call.receiveJson<RegisterRequest>()
            call.respond(HttpStatusCode.Created, authService.register(request))
        }

        post("/login") {
            ipRateLimiter.check("ip:login:${call.clientIp()}", limit = 100, windowSeconds = 300)
            val request = call.receiveJson<LoginRequest>()
            call.respond(HttpStatusCode.OK, authService.login(request))
        }

        if (emailService != null) {
            post("/password/forgot") {
                ipRateLimiter.check("ip:forgot:${call.clientIp()}", limit = 20, windowSeconds = 900)
                val request = call.receiveJson<ForgotPasswordRequest>()
                call.respond(emailService.requestPasswordReset(request.email))
            }

            post("/password/reset") {
                ipRateLimiter.check("ip:reset:${call.clientIp()}", limit = 30, windowSeconds = 900)
                val request = call.receiveJson<ResetPasswordRequest>()
                emailService.confirmPasswordReset(request)
                call.respond(HttpStatusCode.NoContent)
            }
        }

        authenticate("auth-jwt") {
            get("/me") { call.respond(authService.getMe(call.requireUserId())) }
        }
    }

    // Backwards-compatible alias: GET /me (documented in the README / used by clients).
    authenticate("auth-jwt") {
        get("/me") { call.respond(authService.getMe(call.requireUserId())) }
    }
}

/**
 * Reads a JSON body, translating any deserialization/content-type failure
 * into a JSON 400 instead of an unhandled 500.
 */
private suspend inline fun <reified T : Any> ApplicationCall.receiveJson(): T =
    try {
        receive<T>()
    } catch (_: ContentTransformationException) {
        throw ValidationException("Malformed or invalid JSON body")
    } catch (_: BadRequestException) {
        throw ValidationException("Malformed or invalid JSON body")
    }

private fun ApplicationCall.requireUserId(): Long {
    val principal = principal<JWTPrincipal>() ?: throw UnauthorizedException()
    return runCatching {
        principal.payload.getClaim(JwtService.USER_ID_CLAIM).asLong()
    }.getOrNull() ?: throw UnauthorizedException("Invalid token payload")
}

/** Caddy puts the real client address in X-Forwarded-For; the socket peer would be the proxy. */
private fun ApplicationCall.clientIp(): String {
    val forwarded = request.headers["X-Forwarded-For"]
        ?.split(',')
        ?.firstOrNull()
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
    return forwarded ?: request.local.remoteAddress
}
