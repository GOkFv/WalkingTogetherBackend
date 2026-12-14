package com.walkingtogether.features.push

/** Outcome of a single push delivery attempt. */
sealed interface PushSendResult {

    /** Provider accepted the message (2xx). */
    data object Sent : PushSendResult

    /** Provider says the device token is unknown (404 / NOT_FOUND): delete it. */
    data object InvalidToken : PushSendResult

    /** Push is not configured (blank project id / service token): no request was made. */
    data object Disabled : PushSendResult

    /** Temporary or auth failure: log it, keep both the chat and the token. */
    data class Failed(
        val status: Int? = null,
        val reason: String,
    ) : PushSendResult
}

/**
 * Channel that delivers a chat notification to one device token. Implementations
 * must never throw for provider/network problems: they return [PushSendResult]
 * instead, because push is best effort and must not break chat.
 */
interface PushSender {

    /** `false` when push is not configured; [send] must then be a no-op. */
    val enabled: Boolean

    suspend fun send(token: String, title: String, body: String): PushSendResult

    /** Optional deep link opened by the notification tap. */
    suspend fun send(
        token: String,
        title: String,
        body: String,
        clickAction: String?,
    ): PushSendResult = send(token, title, body)
}

/** Disabled sender used by default/test wiring: every send is a no-op. */
class NoopPushSender : PushSender {
    override val enabled: Boolean = false
    override suspend fun send(token: String, title: String, body: String): PushSendResult =
        PushSendResult.Disabled
}

/**
 * Pure text normalization for notification fields: control characters become
 * spaces, whitespace runs collapse, and the result is trimmed and truncated.
 */
object PushText {

    const val MAX_TITLE_LENGTH = 100
    const val MAX_BODY_LENGTH = 500

    fun title(raw: String?): String = sanitize(raw, MAX_TITLE_LENGTH)

    fun body(raw: String?): String = sanitize(raw, MAX_BODY_LENGTH)

    fun sanitize(raw: String?, maxLength: Int): String {
        if (raw.isNullOrEmpty()) return ""
        val flattened = buildString(raw.length) {
            for (ch in raw) {
                append(if (ch.isISOControl()) ' ' else ch)
            }
        }
        return flattened.replace(WHITESPACE, " ").trim().take(maxLength)
    }

    private val WHITESPACE = Regex("\\s+")
}
