package com.walkingtogether.features.messages

import com.walkingtogether.core.http.ForbiddenException
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.core.http.receiveJson
import com.walkingtogether.core.http.requirePathId
import com.walkingtogether.core.http.requireUserId
import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.friends.ExposedFriendRepository
import com.walkingtogether.features.friends.FriendRepository
import com.walkingtogether.features.media.ExposedMediaRepository
import com.walkingtogether.features.media.MediaRepository
import com.walkingtogether.features.media.MediaValidation
import com.walkingtogether.features.profile.ProfileService
import com.walkingtogether.features.push.ChatPushNotifier
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.SqlExpressionBuilder.isNull
import org.jetbrains.exposed.sql.update
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone
import org.jetbrains.exposed.sql.or
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Serializable
data class SendDirectMessageRequest(
    val text: String = "",
    /** Local media content path `/api/v1/media/{id}/content` of a direct-chat photo. */
    val imageUrl: String? = null,
)

@Serializable
data class DirectMessageDto(
    val id: Long,
    val senderId: Long,
    val recipientId: Long,
    val text: String,
    val createdAt: String,
    val imageUrl: String? = null,
)

@Serializable
data class DirectMessagesResponse(val items: List<DirectMessageDto> = emptyList())

@Serializable
data class MarkDirectMessagesReadResponse(val marked: Int)

object DirectMessagesTable : LongIdTable("direct_messages", "id") {
    val senderId = reference("sender_id", Users, onDelete = ReferenceOption.CASCADE)
    val recipientId = reference("recipient_id", Users, onDelete = ReferenceOption.CASCADE)
    val body = varchar("body", 2000)
    val imageUrl = varchar("image_url", 500).nullable()
    val createdAt = timestampWithTimeZone("created_at")
    val readAt = timestampWithTimeZone("read_at").nullable()
}

interface DirectMessageRepository {
    suspend fun list(userId: Long, otherUserId: Long, afterId: Long?): List<DirectMessageDto>
    suspend fun create(
        senderId: Long,
        recipientId: Long,
        text: String,
        imageUrl: String? = null,
    ): DirectMessageDto
    suspend fun markRead(userId: Long, otherUserId: Long, now: OffsetDateTime): Int
}

class ExposedDirectMessageRepository : DirectMessageRepository {
    override suspend fun list(userId: Long, otherUserId: Long, afterId: Long?): List<DirectMessageDto> =
        transaction {
            val pair = pairFilter(userId, otherUserId)
            if (afterId != null && afterId > 0L) {
                DirectMessagesTable.selectAll()
                    .where { pair and (DirectMessagesTable.id greater org.jetbrains.exposed.dao.id.EntityID(afterId, DirectMessagesTable)) }
                    .orderBy(DirectMessagesTable.id)
                    .limit(500)
                    .map { it.toDto() }
            } else {
                DirectMessagesTable.selectAll().where { pair }
                    .orderBy(DirectMessagesTable.id to org.jetbrains.exposed.sql.SortOrder.DESC)
                    .limit(200)
                    .toList()
                    .reversed()
                    .map { it.toDto() }
            }
        }

    override suspend fun create(
        senderId: Long,
        recipientId: Long,
        text: String,
        imageUrl: String?,
    ): DirectMessageDto =
        transaction {
            DirectMessagesTable.insertAndGetId {
                it[DirectMessagesTable.senderId] = EntityID(senderId, Users)
                it[DirectMessagesTable.recipientId] = EntityID(recipientId, Users)
                it[body] = text
                it[DirectMessagesTable.imageUrl] = imageUrl
                it[createdAt] = OffsetDateTime.now(ZoneOffset.UTC)
            }.value.let { id ->
                DirectMessagesTable.selectAll().where { DirectMessagesTable.id eq id }
                    .single().toDto()
            }
        }

    override suspend fun markRead(userId: Long, otherUserId: Long, now: OffsetDateTime): Int =
        transaction {
            DirectMessagesTable.update({
                (DirectMessagesTable.senderId eq EntityID(otherUserId, Users)) and
                    (DirectMessagesTable.recipientId eq EntityID(userId, Users)) and
                    DirectMessagesTable.readAt.isNull()
            }) {
                it[readAt] = now
            }
        }

    private fun pairFilter(a: Long, b: Long) =
        ((DirectMessagesTable.senderId eq EntityID(a, Users)) and
            (DirectMessagesTable.recipientId eq EntityID(b, Users))) or
            ((DirectMessagesTable.senderId eq EntityID(b, Users)) and
                (DirectMessagesTable.recipientId eq EntityID(a, Users)))

    private fun org.jetbrains.exposed.sql.ResultRow.toDto() = DirectMessageDto(
        id = this[DirectMessagesTable.id].value,
        senderId = this[DirectMessagesTable.senderId].value,
        recipientId = this[DirectMessagesTable.recipientId].value,
        text = this[DirectMessagesTable.body],
        createdAt = this[DirectMessagesTable.createdAt].toString(),
        imageUrl = this[DirectMessagesTable.imageUrl],
    )
}

class DirectMessageService(
    private val repository: DirectMessageRepository = ExposedDirectMessageRepository(),
    private val friendRepository: FriendRepository = ExposedFriendRepository(),
    private val mediaRepository: MediaRepository = ExposedMediaRepository(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun list(userId: Long, otherUserId: Long, afterId: Long?): DirectMessagesResponse =
        withContext(ioDispatcher) {
            requireFriend(userId, otherUserId)
            DirectMessagesResponse(repository.list(userId, otherUserId, afterId))
        }

    /**
     * Sends a direct message with text, an image, or both. [rawImageUrl] must be a
     * local media content path of a PHOTO uploaded by the sender specifically for
     * [otherUserId] (`user_media.direct_peer_id`); anything else is rejected.
     */
    suspend fun send(
        userId: Long,
        otherUserId: Long,
        rawText: String,
        rawImageUrl: String? = null,
    ): DirectMessageDto =
        withContext(ioDispatcher) {
            requireFriend(userId, otherUserId)
            val text = rawText.trim()
            val imageUrl = rawImageUrl?.trim()?.takeIf { it.isNotEmpty() }
            if (text.isEmpty() && imageUrl == null) {
                throw ValidationException("Сообщение не может быть пустым")
            }
            if (text.length > MAX_MESSAGE_LENGTH) throw ValidationException("Сообщение слишком длинное")
            if (imageUrl != null) {
                if (imageUrl.length > MAX_IMAGE_URL_LENGTH) {
                    throw ValidationException("Ссылка на изображение слишком длинная")
                }
                validateImage(userId, otherUserId, imageUrl)
            }
            repository.create(userId, otherUserId, text, imageUrl)
        }

    suspend fun markRead(userId: Long, otherUserId: Long): MarkDirectMessagesReadResponse =
        withContext(ioDispatcher) {
            requireFriend(userId, otherUserId)
            MarkDirectMessagesReadResponse(
                repository.markRead(userId, otherUserId, OffsetDateTime.now(ZoneOffset.UTC))
            )
        }

    private suspend fun requireFriend(userId: Long, otherUserId: Long) {
        if (userId == otherUserId || otherUserId <= 0L) throw NotFoundException("Пользователь не найден")
        if (!friendRepository.areFriends(userId, otherUserId)) {
            throw ForbiddenException("Сообщения доступны только друзьям")
        }
    }

    private suspend fun validateImage(senderId: Long, recipientId: Long, imageUrl: String) {
        val mediaId = MEDIA_CONTENT_PATH.matchEntire(imageUrl)?.groupValues?.get(1)?.toLongOrNull()
            ?: throw ValidationException("imageUrl должен быть локальным путём /api/v1/media/{id}/content")
        val media = mediaRepository.findActiveById(mediaId)
            ?: throw ValidationException("Изображение не найдено")
        if (media.kind != MediaValidation.KIND_PHOTO) {
            throw ValidationException("В личном сообщении можно отправить только фото")
        }
        if (media.userId != senderId || media.directPeerId != recipientId) {
            throw ForbiddenException("Изображение недоступно для этого получателя")
        }
    }

    private companion object {
        const val MAX_MESSAGE_LENGTH = 2000
        const val MAX_IMAGE_URL_LENGTH = 500

        /** Local media content path only: the image must live in our own media storage. */
        val MEDIA_CONTENT_PATH = Regex("^/api/v1/media/([1-9][0-9]{0,18})/content$")
    }
}

fun Route.directMessageRoutes(
    service: DirectMessageService = DirectMessageService(),
    profileService: ProfileService,
    chatPushNotifier: ChatPushNotifier? = null,
) {
    route("/direct-messages/{id}") {
        get {
            val otherId = call.requirePathId()
            val afterId = call.request.queryParameters["afterId"]?.toLongOrNull()
            call.respond(service.list(call.requireUserId(), otherId, afterId))
        }
        post {
            val userId = call.requireUserId()
            val otherId = call.requirePathId()
            val request = call.receiveJson<SendDirectMessageRequest>()
            val message = service.send(userId, otherId, request.text, request.imageUrl)
            val actorName = runCatching { profileService.getProfile(userId).username }.getOrNull()
            // The notifier maps an empty text (image-only message) to the `📷 Фото`
            // preview for both the inbox body and the push body.
            chatPushNotifier?.dispatchDirectMessage(otherId, userId, actorName, message.text)
            call.respond(HttpStatusCode.Created, message)
        }
        post("/read") {
            call.respond(service.markRead(call.requireUserId(), call.requirePathId()))
        }
    }
}
