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
import com.walkingtogether.features.media.ExposedMediaRepository
import com.walkingtogether.features.media.MediaService
import com.walkingtogether.features.media.MediaStorage
import com.walkingtogether.features.messages.DirectMessageService
import com.walkingtogether.features.notifications.ServerNotificationService
import com.walkingtogether.features.events.EventService
import com.walkingtogether.features.game.CityBoundary
import com.walkingtogether.features.game.ExposedGameRepository
import com.walkingtogether.features.game.GameService
import com.walkingtogether.features.game.OsrmFootGameRouter
import com.walkingtogether.features.participants.ExposedParticipantRepository
import com.walkingtogether.features.participants.ParticipantService
import com.walkingtogether.features.profile.ExposedProfileRepository
import com.walkingtogether.features.profile.EmailVerificationService
import com.walkingtogether.features.profile.ExposedEmailCodeRepository
import com.walkingtogether.features.profile.ProfileService
import com.walkingtogether.features.profile.defaultEmailSender
import com.walkingtogether.features.safety.SafetyService
import com.walkingtogether.features.push.ChatPushNotifier
import com.walkingtogether.features.push.ExposedPushTokenRepository
import com.walkingtogether.features.push.NoopPushSender
import com.walkingtogether.features.push.PushSender
import com.walkingtogether.features.push.PushTokenRepository
import com.walkingtogether.features.push.PushTokenService
import com.walkingtogether.features.push.RuStorePushSender
import com.walkingtogether.features.routes.ExposedRouteRepository
import com.walkingtogether.features.routes.RouteService
import com.walkingtogether.features.walks.ExposedWalkRepository
import com.walkingtogether.features.walks.OsrmFootMapMatcher
import com.walkingtogether.features.routes.OsrmFootRouteService
import com.walkingtogether.features.routes.RouteLiveLocationService
import com.walkingtogether.features.friends.FriendService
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

    // Blank project id/service token -> disabled: no HTTP client is created and
    // chat works without push. The service token is never logged.
    val pushSender = RuStorePushSender(
        projectId = config.push.projectId,
        serviceToken = config.push.serviceToken,
    )
    log.info("RuStore push enabled={}", pushSender.enabled)

    monitor.subscribe(ApplicationStopped) {
        pushSender.close()
        DatabaseFactory.close()
        log.info("Database pool closed")
    }

    val mediaStorage = MediaStorage(rootPath = config.media.root)
    val authService = AuthService(
        repository = ExposedAuthRepository(mediaStorage),
        jwtService = JwtService(
            secret = config.jwt.secret,
            issuer = config.jwt.issuer,
            audience = config.jwt.audience,
            tokenLifetime = Duration.ofMinutes(config.jwt.ttlMinutes),
        ),
        hasher = PasswordHasher(),
    )

    val mediaService = MediaService(
        repository = ExposedMediaRepository(),
        storage = mediaStorage,
        routeRepository = ExposedRouteRepository(),
        walkRepository = ExposedWalkRepository(),
    )
    val serverNotificationService = ServerNotificationService()

    // Optional: blank OSRM_URL keeps map matching disabled (503 -> client keeps
    // its smoothed track). The OSRM container is internal-only and uses foot.
    val mapMatcher = config.osrmUrl?.let { OsrmFootMapMatcher(it) }
    log.info("Map matching enabled={}", mapMatcher != null)
    val walkService = WalkService(
        repository = ExposedWalkRepository(),
        mapMatcher = mapMatcher,
    )
    val footRouteService = OsrmFootRouteService(config.osrmUrl)
    // Game bots follow OSRM foot routes; without OSRM the service falls back to
    // straight-line legs, so the game still starts and is playable.
    val gameService = GameService(
        repository = ExposedGameRepository(),
        router = OsrmFootGameRouter(footRouteService),
        boundary = CityBoundary.spb(),
    )

    configureHttp(
        authService,
        healthCheck = DatabaseFactory::ping,
        walkService = walkService,
        pushSender = pushSender,
        mediaService = mediaService,
        footRouteService = footRouteService,
        serverNotificationService = serverNotificationService,
        gameService = gameService,
    )
}

/**
 * Installs HTTP plugins and routes. Separated from [module] so integration tests
 * can exercise the API without a real database or environment configuration.
 */
fun Application.configureHttp(
    authService: AuthService,
    healthCheck: () -> Boolean,
    routeService: RouteService = RouteService(
        ExposedRouteRepository(),
        homeZoneProvider = { userId -> com.walkingtogether.features.social.SocialService().homeZone(userId) },
    ),
    footRouteService: OsrmFootRouteService = OsrmFootRouteService(null),
    liveLocationService: RouteLiveLocationService = RouteLiveLocationService(),
    friendService: FriendService? = null,
    walkService: WalkService = WalkService(ExposedWalkRepository()),
    participantService: ParticipantService = ParticipantService(ExposedParticipantRepository()),
    inviteService: InviteService = InviteService(ExposedRouteRepository(), ExposedInviteRepository()),
    chatService: ChatService = ChatService(ExposedChatRepository()),
    // The hub needs the route access rule (owner + participants) for the
    // user-level WebSocket fan-out. It is built from chatService, so every Ktor
    // application (and every test) gets its own isolated registry.
    chatHub: ChatHub = ChatHub(routeAudience = chatService::routeAudience),
    // Push is opt-in: the default wiring is a disabled sender + Exposed token
    // repository, so tests and local runs without RuStore credentials still boot.
    pushTokenRepository: PushTokenRepository = ExposedPushTokenRepository(),
    pushSender: PushSender = NoopPushSender(),
    pushTokenService: PushTokenService = PushTokenService(pushTokenRepository),
    // Optional durable notification inbox. The real server passes an Exposed-backed
    // service; tests without it stay database-free (route events then only push).
    serverNotificationService: ServerNotificationService? = null,
    chatPushNotifier: ChatPushNotifier = ChatPushNotifier(
        repository = pushTokenRepository,
        pushSender = pushSender,
        routeAudience = chatService::routeAudience,
        routeTitle = chatService::routeTitle,
        isUserOnline = { chatHub.isUserOnline(it) },
        notificationService = serverNotificationService,
    ),
    mediaService: MediaService = MediaService(
        repository = ExposedMediaRepository(),
        storage = MediaStorage(rootPath = AppConfig.DEFAULT_MEDIA_ROOT),
        routeRepository = ExposedRouteRepository(),
        walkRepository = ExposedWalkRepository(),
    ),
    profileService: ProfileService = ProfileService(ExposedProfileRepository()),
    emailService: EmailVerificationService = EmailVerificationService(
        authRepository = ExposedAuthRepository(),
        profileRepository = ExposedProfileRepository(),
        codeRepository = ExposedEmailCodeRepository(),
        emailSender = defaultEmailSender(),
    ),
    safetyService: SafetyService = SafetyService(),
    directMessageService: DirectMessageService = DirectMessageService(),
    eventService: EventService = EventService(),
    // Game wiring: OSRM-foot bot router (same OSRM_URL as route previews) + SPb
    // boundary; tests inject an in-memory repository/router.
    gameService: GameService = GameService(
        repository = ExposedGameRepository(),
        router = OsrmFootGameRouter(footRouteService),
    ),
) {
    configureSerialization()
    configureHttpPlugins()
    configureStatusPages()
    configureSecurity(authService.jwtService, authService)
    configureRouting(
        authService,
        healthCheck,
        routeService,
        footRouteService = footRouteService,
        liveLocationService = liveLocationService,
        friendService = friendService,
        walkService = walkService,
        participantService = participantService,
        inviteService = inviteService,
        chatService = chatService,
        chatHub = chatHub,
        pushTokenService = pushTokenService,
        chatPushNotifier = chatPushNotifier,
        mediaService = mediaService,
        profileService = profileService,
        emailService = emailService,
        safetyService = safetyService,
        serverNotificationService = serverNotificationService,
        directMessageService = directMessageService,
        eventService = eventService,
        gameService = gameService,
    )
}
