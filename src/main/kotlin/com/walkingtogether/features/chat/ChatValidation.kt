package com.walkingtogether.features.chat

import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.core.validation.InputValidation
import com.walkingtogether.features.chat.models.MarkRouteReadRequest
import com.walkingtogether.features.chat.models.SendChatMessageRequest
import java.util.UUID

/** Validated chat message about to be persisted. */
data class NewChatMessage(
    val clientId: UUID?,
    val message: String,
    val imageUrl: String? = null,
)

/**
 * Server-side validation/normalization for the chat API. Every failure is a
 * [ValidationException] -> HTTP 400 with a JSON body.
 */
object ChatValidation {

    const val MAX_MESSAGE_LENGTH = 2000

    fun validateSend(request: SendChatMessageRequest): NewChatMessage {
        val value = request.message?.trim().orEmpty()
        val imageUrl = request.imageUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (imageUrl != null && !IMAGE_URL_REGEX.matches(imageUrl)) {
            throw ValidationException("imageUrl must be a chat media URL")
        }
        if (value.isEmpty() && imageUrl == null) throw ValidationException("message must not be blank")
        if (value.length > MAX_MESSAGE_LENGTH) {
            throw ValidationException("message must be at most $MAX_MESSAGE_LENGTH characters long")
        }
        return NewChatMessage(
            clientId = InputValidation.clientId(request.clientId),
            message = value,
            imageUrl = imageUrl,
        )
    }

    private val IMAGE_URL_REGEX = Regex("^/api/v1/media/\\d+/content$")

    /** `lastMessageId` is required and may be `0` (cursor at the very beginning). */
    fun validateReadMarker(request: MarkRouteReadRequest): Long {
        val value = request.lastMessageId
            ?: throw ValidationException("lastMessageId is required")
        if (value < 0) throw ValidationException("lastMessageId must be greater than or equal to 0")
        return value
    }
}
