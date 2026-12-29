package com.walkingtogether.features.notifications

import com.walkingtogether.core.http.ValidationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Durable in-app notification inbox. Producers ([com.walkingtogether.features.push.ChatPushNotifier])
 * call the `record*` methods before any push configuration/token check, so a row
 * is stored even when RuStore push is disabled, the recipient is offline or has
 * no device token. Push stays best-effort alongside this store.
 */
class ServerNotificationService(
    private val repository: ServerNotificationRepository = ExposedServerNotificationRepository(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> OffsetDateTime = { OffsetDateTime.now(ZoneOffset.UTC) },
) {

    suspend fun list(userId: Long, afterId: Long?, limit: Int): ServerNotificationsResponse =
        withContext(ioDispatcher) {
            ServerNotificationsResponse(repository.list(userId, afterId, limit))
        }

    /**
     * Marks the current user's notifications read. Ids of other users are
     * silently ignored (the repository filters by `user_id`); an empty list
     * marks nothing and returns `marked = 0`.
     */
    suspend fun markRead(userId: Long, rawIds: List<Long>): MarkNotificationsReadResponse =
        withContext(ioDispatcher) {
            val ids = rawIds.distinct()
            if (ids.any { it <= 0L }) {
                throw ValidationException("Notification ids must be positive integers")
            }
            if (ids.size > MAX_READ_IDS) {
                throw ValidationException("Too many notification ids (max $MAX_READ_IDS)")
            }
            if (ids.isEmpty()) return@withContext MarkNotificationsReadResponse(0)
            MarkNotificationsReadResponse(repository.markRead(userId, ids, clock()))
        }

    /**
     * `DIRECT_MESSAGE` for the recipient of a direct message. [preview] is the
     * message text, or [PHOTO_PREVIEW] for an image-only message.
     */
    suspend fun recordDirectMessage(
        recipientId: Long,
        actorId: Long,
        actorName: String?,
        preview: String,
    ): Int = record(
        listOf(
            NewServerNotification(
                userId = recipientId,
                type = NotificationType.DIRECT_MESSAGE,
                title = DIRECT_MESSAGE_TITLE,
                body = directMessageBody(actorName, preview.trim().ifEmpty { PHOTO_PREVIEW }),
                actorId = actorId,
                actorName = normalizeName(actorName),
                createdAt = clock(),
            ),
        ),
    )

    /**
     * Route event notification for every resolved recipient except the actor:
     * join/leave, route updates, points updates, cancellation and accepted invites.
     */
    suspend fun recordRouteEvent(
        type: String,
        recipientIds: Set<Long>,
        actorId: Long,
        actorName: String?,
        routeId: Long,
        routeTitle: String?,
        title: String,
        body: String,
    ): Int {
        val recipients = recipientIds.filter { it != actorId }
        if (recipients.isEmpty()) return 0
        val now = clock()
        val cleanActor = normalizeName(actorName)
        return record(
            recipients.map { recipientId ->
                NewServerNotification(
                    userId = recipientId,
                    type = type,
                    title = title.take(MAX_TITLE_LENGTH),
                    body = body,
                    actorId = actorId,
                    actorName = cleanActor,
                    routeId = routeId,
                    routeTitle = routeTitle,
                    createdAt = now,
                )
            },
        )
    }

    /**
     * `ROUTE_INVITE` for each targeted friend (the invite fallback when push is
     * unavailable). The invite code is stored both in the body and in its own
     * column so the client can accept/decline without parsing text.
     */
    suspend fun recordFriendInvite(
        recipientIds: Set<Long>,
        actorId: Long?,
        actorName: String?,
        routeId: Long,
        routeTitle: String?,
        inviteCode: String,
    ): Int {
        if (recipientIds.isEmpty()) return 0
        val now = clock()
        val cleanActor = normalizeName(actorName)
        val body = friendInviteBody(cleanActor, routeTitle, inviteCode)
        return record(
            recipientIds.map { recipientId ->
                NewServerNotification(
                    userId = recipientId,
                    type = NotificationType.ROUTE_INVITE,
                    title = INVITE_TITLE,
                    body = body,
                    actorId = actorId,
                    actorName = cleanActor,
                    routeId = routeId,
                    routeTitle = routeTitle,
                    inviteCode = inviteCode,
                    createdAt = now,
                )
            },
        )
    }

    /**
     * `FRIEND_REQUEST` for the addressee of a friend request. Title/body are the
     * exact wording used by the RuStore push, so the Android client can dedupe a
     * push notification against the inbox row by title+body.
     */
    suspend fun recordFriendRequest(
        recipientId: Long,
        actorId: Long?,
        actorName: String?,
    ): Int = recordFriendEvent(
        recipientId = recipientId,
        actorId = actorId,
        actorName = actorName,
        type = NotificationType.FRIEND_REQUEST,
        title = FRIEND_REQUEST_TITLE,
        body = friendRequestBody(actorName),
    )

    /** `FRIEND_ACCEPTED` for the original requester when their request is accepted. */
    suspend fun recordFriendAccepted(
        recipientId: Long,
        actorId: Long?,
        actorName: String?,
    ): Int = recordFriendEvent(
        recipientId = recipientId,
        actorId = actorId,
        actorName = actorName,
        type = NotificationType.FRIEND_ACCEPTED,
        title = FRIEND_ACCEPTED_TITLE,
        body = friendAcceptedBody(actorName),
    )

    private suspend fun recordFriendEvent(
        recipientId: Long,
        actorId: Long?,
        actorName: String?,
        type: String,
        title: String,
        body: String,
    ): Int = record(
        listOf(
            NewServerNotification(
                userId = recipientId,
                type = type,
                title = title,
                body = body,
                actorId = actorId,
                actorName = normalizeName(actorName),
                createdAt = clock(),
            ),
        ),
    )

    private suspend fun record(rows: List<NewServerNotification>): Int = withContext(ioDispatcher) {
        if (rows.isEmpty()) 0 else repository.createAll(rows)
    }

    private fun normalizeName(raw: String?): String? =
        raw?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_NAME_LENGTH)

    companion object {
        const val DEFAULT_LIMIT = 100
        const val MAX_LIMIT = 200
        const val MAX_READ_IDS = 500

        const val DIRECT_MESSAGE_TITLE = "Новое сообщение"
        const val INVITE_TITLE = "Приглашение в маршрут"
        const val FRIEND_REQUEST_TITLE = "Заявка в друзья"
        const val FRIEND_ACCEPTED_TITLE = "Заявка принята"

        /** Preview used in inbox/push bodies for an image-only direct message. */
        const val PHOTO_PREVIEW = "📷 Фото"

        private const val MAX_TITLE_LENGTH = 200
        private const val MAX_NAME_LENGTH = 120
        private const val FALLBACK_NAME = "Друг"
        private const val FRIEND_FALLBACK_NAME = "Пользователь"
        const val FALLBACK_ACTOR_NAME = FALLBACK_NAME

        /** Inbox/push body of a direct message: `<actor>: <text|📷 Фото>`. */
        fun directMessageBody(actorName: String?, preview: String): String {
            val name = actorName?.trim()?.takeIf { it.isNotEmpty() } ?: FALLBACK_NAME
            return "$name: $preview"
        }

        /** Inbox/push body of a friend invite: `Анна приглашает в маршрут «...». Код: ABC`. */
        fun friendInviteBody(actorName: String?, routeTitle: String?, code: String): String =
            buildString {
                append(actorName?.trim()?.takeIf { it.isNotEmpty() } ?: FALLBACK_NAME)
                append(" приглашает в маршрут")
                if (!routeTitle.isNullOrBlank()) append(" «$routeTitle»")
                append(". Код: $code")
            }

        /** Inbox/push body of a friend request: `<Имя> хочет добавить вас в друзья`. */
        fun friendRequestBody(actorName: String?): String =
            "${actorName?.trim()?.takeIf { it.isNotEmpty() } ?: FRIEND_FALLBACK_NAME} хочет добавить вас в друзья"

        /** Inbox/push body of an accepted request: `<Имя> принял(а) вашу заявку в друзья`. */
        fun friendAcceptedBody(actorName: String?): String =
            "${actorName?.trim()?.takeIf { it.isNotEmpty() } ?: FRIEND_FALLBACK_NAME} принял(а) вашу заявку в друзья"
    }
}
