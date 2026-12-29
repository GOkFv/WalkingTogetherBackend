package com.walkingtogether.features.push

import com.walkingtogether.features.notifications.NotificationType
import com.walkingtogether.features.notifications.ServerNotificationService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Sends RuStore push notifications for freshly created chat messages and route
 * events, and persists the durable in-app notification inbox.
 *
 * Recipients are the current route audience (owner + `walk_participants`) minus
 * the sender. Each recipient's tokens are looked up at send time, so leaving the
 * route or unregistering a device stops pushes without any cache invalidation.
 *
 * [notificationService] is optional. When present, inbox rows are written
 * **before** any push configuration/token checks: disabling RuStore push or a
 * user without a registered device never loses the in-app notification. Push
 * remains best-effort alongside persistence.
 *
 * [dispatch] runs off the REST handler (`Dispatchers.IO` by default) and swallows
 * every failure: chat storage and the HTTP response never depend on push.
 * Delivery to different tokens runs concurrently; an invalid token returned by
 * the provider is deleted from `push_tokens`.
 */
class ChatPushNotifier(
    private val repository: PushTokenRepository,
    private val pushSender: PushSender,
    /** Owner + participants of a route, resolved on every dispatch. */
    private val routeAudience: suspend (routeId: Long) -> Set<Long>,
    /** Active route title, used as the notification body prefix. */
    private val routeTitle: suspend (routeId: Long) -> String?,
    /** Scope for fire-and-forget delivery; tests may inject a direct one. */
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    /**
     * Users with a live user-level WebSocket already receive the message and
     * a local notification, so push is skipped for them to avoid duplicates.
     */
    private val isUserOnline: (Long) -> Boolean = { false },
    /**
     * Optional durable inbox. Persistence is independent of RuStore push: rows
     * are recorded even when [pushSender] is disabled or has no tokens.
     */
    private val notificationService: ServerNotificationService? = null,
) {

    private val log = LoggerFactory.getLogger(ChatPushNotifier::class.java)

    /**
     * Fire-and-forget push for one freshly stored chat message. Returns the [Job] so
     * tests can await it; HTTP handlers ignore the return value.
     */
    fun dispatch(
        routeId: Long,
        senderId: Long,
        senderName: String?,
        message: String,
    ): Job {
        if (!pushSender.enabled) return Job()
        return scope.launch {
            try {
                notify(routeId, senderId, senderName, message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Push is best effort: the message is already stored and delivered
                // over polling/WebSocket, so a failure here only gets logged.
                log.warn("Chat push dispatch for route {} failed", routeId, e)
            }
        }
    }

    /** Delivery logic without fire-and-forget; public for direct tests. */
    suspend fun notify(
        routeId: Long,
        senderId: Long,
        senderName: String?,
        message: String,
    ) {
        if (!pushSender.enabled) return

        val recipients = (routeAudience(routeId) - senderId)
            .filterNot(isUserOnline)
        if (recipients.isEmpty()) return

        val tokens = repository.tokensForUsers(recipients)
            .filter { it.platform.equals(PUSH_PLATFORM, ignoreCase = true) }
        if (tokens.isEmpty()) return

        val routeTitle = routeTitle(routeId)
        val title = PushText.title(senderName?.takeIf { it.isNotBlank() } ?: DEFAULT_TITLE)
        val body = PushText.body(composeBody(routeTitle, message))
        val clickAction = chatDeepLink(routeId, routeTitle)

        coroutineScope {
            tokens
                .map { record -> async { deliver(record, title, body, clickAction) } }
                .awaitAll()
        }
    }

    /**
     * Route notification (join / leave / update / points / cancellation / accepted
     * invite) to the current audience excluding the actor. Each recipient gets a
     * durable inbox row; push is attempted only when enabled and tokens exist.
     */
    fun dispatchRouteEvent(
        routeId: Long,
        actorId: Long,
        title: String,
        body: String,
        recipientIds: Set<Long>? = null,
        routeTitleOverride: String? = null,
        type: String = NotificationType.ROUTE_UPDATED,
        actorName: String? = null,
    ): Job {
        if (notificationService == null && !pushSender.enabled) return Job()
        return scope.launch {
            try {
                notifyRouteEvent(
                    routeId = routeId,
                    actorId = actorId,
                    title = title,
                    body = body,
                    recipientIds = recipientIds,
                    routeTitleOverride = routeTitleOverride,
                    type = type,
                    actorName = actorName,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("Route event dispatch for route {} failed", routeId, e)
            }
        }
    }

    suspend fun notifyRouteEvent(
        routeId: Long,
        actorId: Long,
        title: String,
        body: String,
        recipientIds: Set<Long>? = null,
        routeTitleOverride: String? = null,
        type: String = NotificationType.ROUTE_UPDATED,
        actorName: String? = null,
    ) {
        val notifications = notificationService
        // Keep the disabled-push no-op cheap when there is no inbox to write.
        if (notifications == null && !pushSender.enabled) return
        // Unlike chat messages, route membership events have no WebSocket fan-out.
        // Push them even to online users: besides the system notification, the
        // Android receiver stores them in the in-app notification center.
        val recipients = (recipientIds ?: routeAudience(routeId)) - actorId
        if (recipients.isEmpty()) return
        val resolvedRouteTitle = routeTitleOverride ?: routeTitle(routeId)

        if (notifications != null) {
            try {
                notifications.recordRouteEvent(
                    type = type,
                    recipientIds = recipients,
                    actorId = actorId,
                    actorName = actorName,
                    routeId = routeId,
                    routeTitle = resolvedRouteTitle,
                    title = title,
                    body = body,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The inbox row is best effort on top of the primary action; a DB
                // hiccup here must not prevent the (also best-effort) push attempt.
                log.warn("Route event notification persistence for route {} failed", routeId, e)
            }
        }

        if (!pushSender.enabled) return
        val tokens = repository.tokensForUsers(recipients)
            .filter { it.platform.equals(PUSH_PLATFORM, ignoreCase = true) }
        if (tokens.isEmpty()) return
        val pushTitle = PushText.title(title)
        val pushBody = PushText.body(composeBody(resolvedRouteTitle, body))
        val clickAction = chatDeepLink(routeId, resolvedRouteTitle)
        coroutineScope {
            tokens.map { record -> async { deliver(record, pushTitle, pushBody, clickAction) } }
                .awaitAll()
        }
    }

    /** Snapshot helpers for events (route deletion) that must be dispatched after the route disappears. */
    suspend fun routeAudienceFor(routeId: Long): Set<Long> = routeAudience(routeId)

    suspend fun routeTitleFor(routeId: Long): String? = routeTitle(routeId)

    /** Targeted friend invitation for a route; only [recipientIds] receive it. */
    fun dispatchFriendInvite(
        routeId: Long,
        recipientIds: Set<Long>,
        actorName: String?,
        code: String,
        actorId: Long? = null,
    ): Job {
        if (notificationService == null && !pushSender.enabled) return Job()
        return scope.launch {
            try {
                notifyFriendInvite(routeId, recipientIds, actorName, code, actorId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("Friend invite dispatch for route {} failed", routeId, e)
            }
        }
    }

    suspend fun notifyFriendInvite(
        routeId: Long,
        recipientIds: Set<Long>,
        actorName: String?,
        code: String,
        actorId: Long? = null,
    ) {
        val notifications = notificationService
        if (notifications == null && !pushSender.enabled) return
        if (recipientIds.isEmpty()) return
        val routeTitle = routeTitle(routeId)

        if (notifications != null) {
            try {
                notifications.recordFriendInvite(
                    recipientIds = recipientIds,
                    actorId = actorId,
                    actorName = actorName,
                    routeId = routeId,
                    routeTitle = routeTitle,
                    inviteCode = code,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("Friend invite notification persistence for route {} failed", routeId, e)
            }
        }

        if (!pushSender.enabled) return
        val tokens = repository.tokensForUsers(recipientIds)
            .filter { it.platform.equals(PUSH_PLATFORM, ignoreCase = true) }
        if (tokens.isEmpty()) return
        val title = PushText.title(ServerNotificationService.INVITE_TITLE)
        val body = PushText.body(
            ServerNotificationService.friendInviteBody(actorName, routeTitle, code),
        )
        val clickAction = inviteDeepLink(code, routeTitle)
        coroutineScope {
            tokens.map { record -> async { deliver(record, title, body, clickAction) } }
                .awaitAll()
        }
    }

    /**
     * Friend request to one user. The inbox row is persisted before any push
     * check (same optional-service seam as the other events), so a disabled push
     * or a recipient without a token still gets the notification.
     */
    fun dispatchFriendRequest(
        targetUserId: Long,
        actorName: String?,
        actorId: Long? = null,
    ): Job {
        if (notificationService == null && !pushSender.enabled) return Job()
        return scope.launch {
            try {
                notifyFriendRequest(targetUserId, actorName, actorId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("Friend request push to {} failed", targetUserId, e)
            }
        }
    }

    suspend fun notifyFriendRequest(targetUserId: Long, actorName: String?, actorId: Long? = null) {
        val notifications = notificationService
        if (notifications == null && !pushSender.enabled) return
        if (notifications != null) {
            try {
                notifications.recordFriendRequest(targetUserId, actorId, actorName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("Friend request notification persistence to {} failed", targetUserId, e)
            }
        }
        if (!pushSender.enabled) return
        notifyFriendEvent(
            targetUserId = targetUserId,
            titleText = ServerNotificationService.FRIEND_REQUEST_TITLE,
            bodyText = ServerNotificationService.friendRequestBody(actorName),
        )
    }

    fun dispatchFriendAccepted(
        targetUserId: Long,
        actorName: String?,
        actorId: Long? = null,
    ): Job {
        if (notificationService == null && !pushSender.enabled) return Job()
        return scope.launch {
            try {
                notifyFriendAccepted(targetUserId, actorName, actorId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("Friend accepted push to {} failed", targetUserId, e)
            }
        }
    }

    suspend fun notifyFriendAccepted(targetUserId: Long, actorName: String?, actorId: Long? = null) {
        val notifications = notificationService
        if (notifications == null && !pushSender.enabled) return
        if (notifications != null) {
            try {
                notifications.recordFriendAccepted(targetUserId, actorId, actorName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("Friend accepted notification persistence to {} failed", targetUserId, e)
            }
        }
        if (!pushSender.enabled) return
        notifyFriendEvent(
            targetUserId = targetUserId,
            titleText = ServerNotificationService.FRIEND_ACCEPTED_TITLE,
            bodyText = ServerNotificationService.friendAcceptedBody(actorName),
        )
    }

    /**
     * Direct message to one user. [text] is the stored message text; an empty
     * text means an image-only message, whose preview is `📷 Фото`. The inbox
     * row is persisted before any push check.
     */
    fun dispatchDirectMessage(
        targetUserId: Long,
        senderId: Long,
        actorName: String?,
        text: String,
    ): Job {
        if (notificationService == null && !pushSender.enabled) return Job()
        return scope.launch {
            try {
                notifyDirectMessage(targetUserId, senderId, actorName, text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("Direct message dispatch to {} failed", targetUserId, e)
            }
        }
    }

    /** Persist the inbox row first, then attempt the best-effort RuStore push. */
    suspend fun notifyDirectMessage(
        targetUserId: Long,
        senderId: Long,
        actorName: String?,
        text: String,
    ) {
        val notifications = notificationService
        if (notifications == null && !pushSender.enabled) return
        val content = text.trim().ifEmpty { ServerNotificationService.PHOTO_PREVIEW }

        if (notifications != null) {
            try {
                notifications.recordDirectMessage(
                    recipientId = targetUserId,
                    actorId = senderId,
                    actorName = actorName,
                    preview = content,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("Direct message notification persistence to {} failed", targetUserId, e)
            }
        }

        if (!pushSender.enabled) return
        val tokens = repository.tokensForUsers(setOf(targetUserId))
            .filter { it.platform.equals(PUSH_PLATFORM, ignoreCase = true) }
        if (tokens.isEmpty()) return
        val title = PushText.title(ServerNotificationService.DIRECT_MESSAGE_TITLE)
        val preview = PushText.body(
            ServerNotificationService.directMessageBody(actorName, content.take(180)),
        )
        val name = URLEncoder.encode(actorName?.trim().orEmpty(), StandardCharsets.UTF_8.name())
        val clickAction = "walktogether://messages/$senderId?name=$name"
        coroutineScope {
            tokens.map { record -> async { deliver(record, title, preview, clickAction) } }
                .awaitAll()
        }
    }

    private suspend fun notifyFriendEvent(targetUserId: Long, titleText: String, bodyText: String) {
        if (!pushSender.enabled) return
        val tokens = repository.tokensForUsers(setOf(targetUserId))
            .filter { it.platform.equals(PUSH_PLATFORM, ignoreCase = true) }
        if (tokens.isEmpty()) return
        val title = PushText.title(titleText)
        val body = PushText.body(bodyText)
        coroutineScope {
            tokens.map { record -> async { deliver(record, title, body, "walktogether://friends") } }
                .awaitAll()
        }
    }

    private suspend fun deliver(
        record: PushTokenRecord,
        title: String,
        body: String,
        clickAction: String,
    ) {
        try {
            when (val result = pushSender.send(record.token, title, body, clickAction)) {
                PushSendResult.Sent, PushSendResult.Disabled -> Unit
                PushSendResult.InvalidToken -> {
                    repository.removeTokenByToken(record.token)
                    log.info("Removed invalid push token of user {}", record.userId)
                }
                is PushSendResult.Failed ->
                    log.warn("Push to user {} failed (status={})", record.userId, result.status)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("Push to user {} failed", record.userId, e)
        }
    }

    companion object {
        const val PUSH_PLATFORM = "RUSTORE"
        const val DEFAULT_TITLE = "Новое сообщение"

        /**
         * `<routeTitle>: <message>` when the route has a title, otherwise the bare
         * message. The final body is sanitized/truncated by [PushText.body] (<= 500).
         */
        fun composeBody(routeTitle: String?, message: String): String {
            val prefix = routeTitle?.trim().orEmpty()
            return if (prefix.isEmpty()) message else "$prefix: $message"
        }

        /** Deep link handled by MainActivity: `walktogether://chat/{serverRouteId}?title=...`. */
        fun chatDeepLink(routeId: Long, routeTitle: String?): String {
            val encoded = URLEncoder.encode(
                routeTitle?.trim().orEmpty(),
                StandardCharsets.UTF_8.name()
            )
            return "walktogether://chat/$routeId?title=$encoded"
        }

        /** Deep link handled by MainActivity: `walktogether://invite/{code}?title=...`. */
        fun inviteDeepLink(code: String, routeTitle: String?): String {
            val encoded = URLEncoder.encode(
                routeTitle?.trim().orEmpty(),
                StandardCharsets.UTF_8.name()
            )
            return "walktogether://invite/${code.trim()}?title=$encoded"
        }
    }
}
