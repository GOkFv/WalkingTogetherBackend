package com.walkingtogether

import com.walkingtogether.core.database.DatabaseFactory
import com.walkingtogether.core.security.JwtService
import com.walkingtogether.core.security.PasswordHasher
import com.walkingtogether.features.auth.AuthRepository
import com.walkingtogether.features.auth.AuthService
import com.walkingtogether.plugins.configureRouting
import com.walkingtogether.plugins.configureSecurity
import com.walkingtogether.plugins.configureSerialization
import io.ktor.server.application.*

fun main(args: Array<String>) {
    io.ktor.server.netty.EngineMain.main(args)
}

fun Application.module() {

    // 🔧 Plugins
    configureSerialization()
    configureSecurity()

    DatabaseFactory.init()

    // 🔐 Dependencies (ручной DI)
    val authRepository = AuthRepository()
    val passwordHasher = PasswordHasher      // object → без ()
    val jwtService = JwtService              // object → без ()

    val authService = AuthService(
        repository = authRepository,
        hasher = passwordHasher,
        jwtService = jwtService
    )

    // 🌐 Routing
    configureRouting(authService)
}