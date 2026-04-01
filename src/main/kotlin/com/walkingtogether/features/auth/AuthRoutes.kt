package com.walkingtogether.features.auth

import com.walkingtogether.features.auth.models.LoginRequest
import com.walkingtogether.features.auth.models.RegisterRequest
import io.ktor.http.*
import io.ktor.server.auth.*
import io.ktor.server.auth.jwt.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import com.walkingtogether.features.auth.models.UserResponse

fun Route.authRoutes(authService: AuthService) {

    route("/auth") {

        post("/register") {
            val request = call.receive<RegisterRequest>()

            try {
                val response = authService.register(request)
                call.respond(HttpStatusCode.Created, response)
            } catch (e: IllegalArgumentException) {
                call.respond(HttpStatusCode.BadRequest, e.message ?: "Error")
            }
        }

        post("/login") {
            val request = call.receive<LoginRequest>()

            try {
                val response = authService.login(request)
                call.respond(response)
            } catch (e: IllegalArgumentException) {
                call.respond(HttpStatusCode.Unauthorized, e.message ?: "Error")
            }
        }
    }

    // 🔐 ЗАЩИЩЁННЫЙ РОУТ
    authenticate("auth-jwt") {

        authenticate("auth-jwt") {

            get("/me") {

                val principal = call.principal<JWTPrincipal>()
                    ?: return@get call.respond(HttpStatusCode.Unauthorized)

                val userId = principal.payload.getClaim("userId").asInt()
                    ?: return@get call.respond(HttpStatusCode.Unauthorized)

                val user = authService.getMe(userId)

                call.respond(user)
            }
        }
    }
}