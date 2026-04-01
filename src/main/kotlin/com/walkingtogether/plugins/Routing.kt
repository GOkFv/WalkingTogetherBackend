package com.walkingtogether.plugins

import com.walkingtogether.features.auth.AuthService
import com.walkingtogether.features.auth.authRoutes
import io.ktor.server.application.*
import io.ktor.server.routing.*

fun Application.configureRouting(authService: AuthService) {

    routing {
        authRoutes(authService)
    }
}