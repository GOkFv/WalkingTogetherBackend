package com.walkingtogether.plugins

import com.walkingtogether.core.database.DatabaseFactory
import com.walkingtogether.core.http.HealthResponse
import com.walkingtogether.features.auth.AuthService
import com.walkingtogether.features.auth.ExposedAuthRepository
import com.walkingtogether.features.auth.authRoutes
import com.walkingtogether.features.chat.ChatHub
import com.walkingtogether.features.chat.ChatService
import com.walkingtogether.features.chat.ExposedChatRepository
import com.walkingtogether.features.chat.chatRoutes
import com.walkingtogether.features.chat.chatWebSocketRoutes
import com.walkingtogether.features.invites.ExposedInviteRepository
import com.walkingtogether.features.invites.InviteService
import com.walkingtogether.features.invites.inviteRoutes
import com.walkingtogether.features.media.ExposedMediaRepository
import com.walkingtogether.features.media.MediaService
import com.walkingtogether.features.media.MediaStorage
import com.walkingtogether.features.media.mediaRoutes
import com.walkingtogether.features.participants.ExposedParticipantRepository
import com.walkingtogether.features.participants.ParticipantService
import com.walkingtogether.features.participants.participantRoutes
import com.walkingtogether.features.places.placeImageRoutes
import com.walkingtogether.features.places.placesRoutes
import com.walkingtogether.features.profile.ExposedProfileRepository
import com.walkingtogether.features.profile.EmailVerificationService
import com.walkingtogether.features.profile.ExposedEmailCodeRepository
import com.walkingtogether.features.profile.ProfileService
import com.walkingtogether.features.profile.defaultEmailSender
import com.walkingtogether.features.profile.profileRoutes
import com.walkingtogether.features.push.ChatPushNotifier
import com.walkingtogether.features.push.ExposedPushTokenRepository
import com.walkingtogether.features.push.NoopPushSender
import com.walkingtogether.features.push.PushTokenService
import com.walkingtogether.features.push.pushRoutes
import com.walkingtogether.features.routes.ExposedRouteRepository
import com.walkingtogether.features.routes.OsrmFootRouteService
import com.walkingtogether.features.routes.RouteLiveLocationService
import com.walkingtogether.features.routes.RouteService
import com.walkingtogether.features.routes.routeRoutes
import com.walkingtogether.features.routes.RouteFeedbackService
import com.walkingtogether.features.routes.routeFeedbackRoutes
import com.walkingtogether.features.friends.FriendService
import com.walkingtogether.features.friends.friendRoutes
import com.walkingtogether.features.events.EventService
import com.walkingtogether.features.events.eventRoutes
import com.walkingtogether.features.game.ExposedGameRepository
import com.walkingtogether.features.game.GameService
import com.walkingtogether.features.game.OsrmFootGameRouter
import com.walkingtogether.features.game.gameRoutes
import com.walkingtogether.features.invites.inviteLandingRoutes
import com.walkingtogether.features.messages.DirectMessageService
import com.walkingtogether.features.messages.directMessageRoutes
import com.walkingtogether.features.notifications.ServerNotificationService
import com.walkingtogether.features.notifications.notificationRoutes
import com.walkingtogether.features.social.SocialService
import com.walkingtogether.features.social.socialRoutes
import com.walkingtogether.features.routes.routeSocialRoutes
import com.walkingtogether.features.routes.communityRouteRoutes
import com.walkingtogether.features.safety.SafetyService
import com.walkingtogether.features.safety.safetyRoutes
import com.walkingtogether.features.safety.adminSafetyRoutes
import com.walkingtogether.features.walks.ExposedWalkRepository
import com.walkingtogether.features.walks.WalkService
import com.walkingtogether.features.walks.walkRoutes
import com.walkingtogether.core.config.AppConfig
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant

fun Application.configureRouting(
    authService: AuthService,
    healthCheck: () -> Boolean = DatabaseFactory::ping,
    // Defaults keep the wiring in one place for the real server; tests inject
    // in-memory implementations explicitly.
    routeService: RouteService = RouteService(
        ExposedRouteRepository(),
        homeZoneProvider = { userId -> SocialService().homeZone(userId) },
    ),
    footRouteService: OsrmFootRouteService = OsrmFootRouteService(null),
    liveLocationService: RouteLiveLocationService = RouteLiveLocationService(),
    friendService: FriendService? = null,
    directMessageService: DirectMessageService = DirectMessageService(),
    socialService: SocialService = SocialService(),
    walkService: WalkService = WalkService(ExposedWalkRepository()),
    participantService: ParticipantService = ParticipantService(ExposedParticipantRepository()),
    inviteService: InviteService = InviteService(ExposedRouteRepository(), ExposedInviteRepository()),
    chatService: ChatService = ChatService(ExposedChatRepository()),
    chatHub: ChatHub = ChatHub(routeAudience = chatService::routeAudience),
    pushTokenService: PushTokenService = PushTokenService(ExposedPushTokenRepository()),
    // Registered only when provided: the real server wires an Exposed-backed
    // service, while tests may omit it to stay database-free.
    serverNotificationService: ServerNotificationService? = null,
    chatPushNotifier: ChatPushNotifier = ChatPushNotifier(
        repository = ExposedPushTokenRepository(),
        pushSender = NoopPushSender(),
        routeAudience = chatService::routeAudience,
        routeTitle = chatService::routeTitle,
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
    routeFeedbackService: RouteFeedbackService = RouteFeedbackService(),
    eventService: EventService = EventService(),
    gameService: GameService = GameService(
        repository = ExposedGameRepository(),
        router = OsrmFootGameRouter(footRouteService),
    ),
) {
    val actualFriendService = friendService ?: FriendService(chatPushNotifier = chatPushNotifier)
    routing {
        get("/health") {
            val databaseUp = withContext(Dispatchers.IO) { healthCheck() }
            val status = if (databaseUp) HttpStatusCode.OK else HttpStatusCode.ServiceUnavailable

            call.respond(
                status,
                HealthResponse(
                    status = if (databaseUp) "ok" else "degraded",
                    database = if (databaseUp) "up" else "down",
                    timestamp = Instant.now().toString(),
                ),
            )
        }

        placeImageRoutes()
        // Public short invite landing page: GET /i/{code} outside JWT auth.
        inviteLandingRoutes(inviteService)
        authRoutes(authService, emailService)

        // MVP simplification: every domain endpoint requires a valid JWT.
        route("/api/v1") {
            authenticate("auth-jwt") {
                routeRoutes(routeService, footRouteService, liveLocationService, chatPushNotifier)
                routeSocialRoutes()
                communityRouteRoutes()
                friendRoutes(actualFriendService, profileService, inviteService, chatPushNotifier)
                eventRoutes(eventService)
                gameRoutes(gameService)
                directMessageRoutes(directMessageService, profileService, chatPushNotifier)
                serverNotificationService?.let { notificationRoutes(it) }
                socialRoutes(socialService)
                routeFeedbackRoutes(routeFeedbackService)
                walkRoutes(walkService)
                participantRoutes(participantService, chatPushNotifier)
                inviteRoutes(inviteService, chatPushNotifier)
                chatRoutes(chatService, chatHub, chatPushNotifier)
                pushRoutes(pushTokenService)
                mediaRoutes(mediaService)
                placesRoutes()
                profileRoutes(profileService, emailService, authService)
                safetyRoutes(safetyService)
                adminSafetyRoutes(safetyService)
            }

            // Registered outside `authenticate("auth-jwt")`: the handshake also
            // accepts `?token=` for clients that cannot set upgrade headers.
            // Covers both `/routes/{id}/chat/ws` and the user-level `/chat/ws`.
            chatWebSocketRoutes(chatService, authService.jwtService, chatHub)
        }
    }
}
