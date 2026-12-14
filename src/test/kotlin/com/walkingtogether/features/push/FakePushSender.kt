package com.walkingtogether.features.push

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.Collections

/** One recorded push attempt made through the fake sender. */
data class SentPush(
    val token: String,
    val title: String,
    val body: String,
)

/**
 * Recording [PushSender] for tests. [resultFor] controls the provider outcome per
 * token; [sent] keeps attempts in call order and is thread-safe because the chat
 * hook fires it from an IO scope.
 */
class FakePushSender(
    override val enabled: Boolean = true,
    private val resultFor: (String) -> PushSendResult = { PushSendResult.Sent },
) : PushSender {

    private val recorded = Collections.synchronizedList(mutableListOf<SentPush>())

    val sent: List<SentPush> get() = recorded.toList()

    override suspend fun send(token: String, title: String, body: String): PushSendResult {
        recorded += SentPush(token = token, title = title, body = body)
        return resultFor(token)
    }

    /** Waits until at least [count] pushes were attempted (for async chat-hook tests). */
    suspend fun awaitSent(count: Int, timeoutMillis: Long = 5_000): List<SentPush> =
        withTimeout(timeoutMillis) {
            while (recorded.size < count) delay(10)
            recorded.toList()
        }
}
