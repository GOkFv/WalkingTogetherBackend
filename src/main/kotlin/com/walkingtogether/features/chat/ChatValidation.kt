package com.walkingtogether.features.chat

import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.core.validation.InputValidation
import com.walkingtogether.features.chat.models.SendChatMessageRequest
import java.util.UUID

/** Validated chat message about to be persisted. */
data class NewChatMessage(
    val clientId: UUID?,
    val message: String,
)

/**
 * Server-side validation/normalization for the chat API. Every failure is a
 * [ValidationException] -> HTTP 400 with a JSON body.
 */
object ChatValidation {

    const val MAX_MESSAGE_LENGTH = 2000

    fun validateSend(request: SendChatMessageRequest): NewChatMessage {
        val value = request.message?.trim().orEmpty()
        if (value.isEmpty()) throw ValidationException("message must not be blank")
        if (value.length > MAX_MESSAGE_LENGTH) {
            throw ValidationException("message must be at most $MAX_MESSAGE_LENGTH characters long")
        }
        return NewChatMessage(
            clientId = InputValidation.clientId(request.clientId),
            message = value,
        )
    }
}
