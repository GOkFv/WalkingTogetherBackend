package com.walkingtogether

import com.walkingtogether.core.config.AppConfig
import com.walkingtogether.core.database.DatabaseFactory
import com.walkingtogether.core.security.JwtService
import com.walkingtogether.core.security.PasswordHasher
import com.walkingtogether.features.auth.AuthService
import com.walkingtogether.features.auth.ExposedAuthRepository
import com.walkingtogether.features.chat.ChatHub
import com.walkingtogether.features.chat.ChatService
import com.walkingtogether.features.chat.ExposedChatRepository
import com.walkingtogether.features.invites.ExposedInviteRepository
import com.walkingtogether.features.invites.InviteService
import com.walkingtogether.features.participants.ExposedParticipantRepository
import com.walkingtogether.features.participants.ParticipantService
import com.walkingtogether.features.routes.ExposedRouteRepository
import com.walkingtogether.features.routes.RouteService
import com.walkingtogether.features.walks.ExposedWalkRepository
import com.walkingtogether.features.walks.WalkService
import com.walkingtogether.plugins.configureHttpPlugins
import com.walkingtogether.plugins.configureRouting
import com.walkingtogether.plugins.configureSecurity
import com.walkingtogether.plugins.configureSerialization
import com.walkingtogether.plugins.configureStatusPages
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.log
import io.ktor.server.netty.EngineMain
import java.time.Duration

fun main(args: Array<String>) {
    EngineMain.main(args)
}

fun Application.module() {
    val config = AppConfig.load()
    log.info("Starting Walking Together backend (port={})", config.port)

    DatabaseFactory.init(config.database)
    monitor.subscribe(ApplicationStopped) {
        DatabaseFactory.close()
        log.info("Database pool closed")
    }

    val authService = AuthService(
        repository = ExposedAuthRepository(),
        jwtService = JwtService(
            secret = config.jwt.secret,
            issuer = config.jwt.issuer,
            audience = config.jwt.audience,
            tokenLifetime = Duration.ofMinutes(config.jwt.ttlMinutes),
        ),
        hasher = PasswordHasher(),
    )

    configureHttp(authService, healthCheck = DatabaseFactory::ping)
}

/**
 * Installs HTTP plugins and routes. Separated from [module] so integration tests
 * can exercise the API without a real database or environment configuration.
 */
fun Application.configureHttp(
    authService: AuthService,
    healthCheck: () -> Boolean,
    routeService: RouteService = RouteService(ExposedRouteRepository()),
    walkService: WalkService = WalkService(ExposedWalkRepository()),
    participantService: ParticipantService = ParticipantService(ExposedParticipantRepository()),
    inviteService: InviteService = InviteService(ExposedRouteRepository(), ExposedInviteRepository()),
    chatService: ChatService = ChatService(ExposedChatRepository()),
    // The hub needs the route access rule (owner + participants) for the
    // user-level WebSocket fan-out. It is built from chatService, so every Ktor
    // application (and every test) gets its own isolated registry.
    chatHub: ChatHub = ChatHub(routeAudience = chatService::routeAudience),
) {
    configureSerialization()
    configureHttpPlugins()
    configureStatusPages()
    configureSecurity(authService.jwtService)
    configureRouting(
        authService,
        healthCheck,
        routeService,
        walkService,
        participantService,
        inviteService,
        chatService,
        chatHub,
    )
}
