package com.walkingtogether.features

import com.walkingtogether.configureHttp
import com.walkingtogether.core.security.JwtService
import com.walkingtogether.core.security.PasswordHasher
import com.walkingtogether.features.auth.AuthService
import com.walkingtogether.features.auth.InMemoryAuthRepository
import com.walkingtogether.features.chat.ChatRepository
import com.walkingtogether.features.chat.ChatHub
import com.walkingtogether.features.chat.ChatService
import com.walkingtogether.features.chat.InMemoryChatRepository
import com.walkingtogether.features.invites.InMemoryInviteRepository
import com.walkingtogether.features.invites.InviteRepository
import com.walkingtogether.features.invites.InviteService
import com.walkingtogether.features.events.EventService
import com.walkingtogether.features.media.InMemoryMediaRepository
import com.walkingtogether.features.media.MediaService
import com.walkingtogether.features.media.MediaStorage
import com.walkingtogether.features.messages.DirectMessageService
import com.walkingtogether.features.notifications.ServerNotificationService
import com.walkingtogether.features.participants.InMemoryParticipantRepository
import com.walkingtogether.features.participants.ParticipantRepository
import com.walkingtogether.features.participants.ParticipantService
import com.walkingtogether.features.profile.ExposedProfileRepository
import com.walkingtogether.features.profile.EmailVerificationService
import com.walkingtogether.features.profile.ExposedEmailCodeRepository
import com.walkingtogether.features.profile.ProfileService
import com.walkingtogether.features.profile.defaultEmailSender
import com.walkingtogether.features.push.InMemoryPushTokenRepository
import com.walkingtogether.features.push.NoopPushSender
import com.walkingtogether.features.push.PushSender
import com.walkingtogether.features.push.PushTokenRepository
import com.walkingtogether.features.routes.RouteRepository
import com.walkingtogether.features.routes.RouteService
import com.walkingtogether.features.friends.FriendService
import com.walkingtogether.features.game.GameService
import com.walkingtogether.features.push.ChatPushNotifier
import com.walkingtogether.features.walks.WalkRepository
import com.walkingtogether.features.walks.WalkService
import com.walkingtogether.features.walks.WalkMapMatcher
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.server.testing.ApplicationTestBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.nio.file.Files
import java.nio.file.Path

/** Shared Ktor test-host wiring for the domain API (no database, no real secrets). */
private const val TEST_JWT_SECRET = "domain-test-secret-0123456789-abcdef"

/** One shared temp root for media services of tests that do not exercise media. */
private val defaultMediaRoot: Path by lazy { Files.createTempDirectory("wt-media-tests-") }

private fun defaultMediaService(
    routeRepository: RouteRepository,
    walkRepository: WalkRepository,
    participantRepository: ParticipantRepository,
): MediaService = MediaService(
    repository = InMemoryMediaRepository(),
    storage = MediaStorage(defaultMediaRoot.toString()),
    routeRepository = routeRepository,
    walkRepository = walkRepository,
    participantRepository = participantRepository,
    ioDispatcher = Dispatchers.Unconfined,
)

fun domainJwtService(): JwtService = JwtService(
    secret = TEST_JWT_SECRET,
    issuer = "test-issuer",
    audience = "test-audience",
)

fun ApplicationTestBuilder.installDomainApp(
    jwtService: JwtService,
    routeRepository: RouteRepository,
    walkRepository: WalkRepository,
    // Defaults to an in-memory store sharing the route repository, so the routes/walks
    // suites keep their single-call setup while participant tests inject their own.
    participantRepository: ParticipantRepository = InMemoryParticipantRepository(routeRepository),
    inviteRepository: InviteRepository = InMemoryInviteRepository(routeRepository, participantRepository),
    chatRepository: ChatRepository = InMemoryChatRepository(routeRepository, participantRepository),
    chatHub: ChatHub = ChatHub(routeAudience = chatRepository::routeAudience),
    // Push is disabled by default in tests; push/chat-push suites inject their own.
    pushTokenRepository: PushTokenRepository = InMemoryPushTokenRepository(),
    pushSender: PushSender = NoopPushSender(),
    // Media defaults to an in-memory repository + shared temp root; media tests
    // inject their own service with a dedicated temp dir and small limits.
    mediaService: MediaService = defaultMediaService(routeRepository, walkRepository, participantRepository),
    walkMapMatcher: WalkMapMatcher? = null,
    profileService: ProfileService = ProfileService(ExposedProfileRepository()),
    emailService: EmailVerificationService = EmailVerificationService(
        authRepository = InMemoryAuthRepository(),
        profileRepository = ExposedProfileRepository(),
        codeRepository = ExposedEmailCodeRepository(),
        emailSender = defaultEmailSender(),
    ),
    friendService: FriendService? = null,
    // Notification inbox is opt-in in tests too: pass an in-memory-backed service
    // to exercise persistence, leave null to keep the push-only defaults.
    notificationService: ServerNotificationService? = null,
    directMessageService: DirectMessageService? = null,
    eventService: EventService? = null,
    chatPushNotifier: ChatPushNotifier? = null,
    gameService: GameService? = null,
) {
    // One notifier instance shared by the HTTP wiring, FriendService and tests.
    val chatServiceInstance = ChatService(chatRepository, Dispatchers.Unconfined)
    val notifier = chatPushNotifier ?: ChatPushNotifier(
        repository = pushTokenRepository,
        pushSender = pushSender,
        routeAudience = chatServiceInstance::routeAudience,
        routeTitle = chatServiceInstance::routeTitle,
        isUserOnline = { chatHub.isUserOnline(it) },
        notificationService = notificationService,
    )
    application {
        configureHttp(
            authService = AuthService(
                repository = InMemoryAuthRepository(),
                jwtService = jwtService,
                hasher = PasswordHasher(cost = 4),
                ioDispatcher = Dispatchers.Unconfined,
            ),
            healthCheck = { true },
            routeService = RouteService(routeRepository, Dispatchers.Unconfined),
            walkService = WalkService(
                walkRepository,
                Dispatchers.Unconfined,
                mapMatcher = walkMapMatcher,
            ),
            participantService = ParticipantService(participantRepository, Dispatchers.Unconfined),
            inviteService = InviteService(routeRepository, inviteRepository, Dispatchers.Unconfined),
            chatService = chatServiceInstance,
            chatHub = chatHub,
            pushTokenRepository = pushTokenRepository,
            pushSender = pushSender,
            chatPushNotifier = notifier,
            friendService = friendService,
            serverNotificationService = notificationService,
            directMessageService = directMessageService ?: DirectMessageService(),
            eventService = eventService ?: EventService(),
            gameService = gameService ?: GameService(),
            mediaService = mediaService,
            profileService = profileService,
            emailService = emailService,
        )
    }
}

fun HttpRequestBuilder.bearer(token: String) {
    header(HttpHeaders.Authorization, "Bearer $token")
}

fun jsonOf(raw: String): JsonObject = Json.parseToJsonElement(raw).jsonObject

fun JsonObject.text(field: String): String = getValue(field).jsonPrimitive.content

fun JsonObject.number(field: String): Long = getValue(field).jsonPrimitive.long

fun JsonObject.bool(field: String): Boolean = getValue(field).jsonPrimitive.boolean

fun JsonObject.decimal(field: String): Double = getValue(field).jsonPrimitive.double

fun JsonObject.array(field: String): JsonArray = getValue(field).jsonArray

fun JsonObject.obj(field: String): JsonObject = getValue(field).jsonObject
