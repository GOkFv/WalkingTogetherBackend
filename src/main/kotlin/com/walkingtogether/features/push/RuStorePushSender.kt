package com.walkingtogether.features.push

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.ktor.http.encodeURLPathPart
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** Low-level push HTTP request: URL + bearer token + already serialized JSON body. */
data class PushHttpRequest(
    val url: String,
    val serviceToken: String,
    val body: String,
)

/** Low-level push HTTP response. Transport exceptions are handled by the sender. */
data class PushHttpResponse(
    val status: Int,
    val body: String = "",
)

/** Swappable HTTP transport so sender tests never touch the real network. */
fun interface PushHttpClient {
    suspend fun post(request: PushHttpRequest): PushHttpResponse
}

/**
 * Default transport on the JDK HttpClient (system trust store). Ktor CIO failed
 * TLS validation for vkpns.rustore.ru with SunCertPathBuilderException.
 */
class KtorPushHttpClient : PushHttpClient, AutoCloseable {

    private val client by lazy {
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .sslContext(PushTls.sslContext())
            .build()
    }

    override suspend fun post(request: PushHttpRequest): PushHttpResponse =
        withContext(Dispatchers.IO) {
            val httpRequest = HttpRequest.newBuilder(URI.create(request.url))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer ${request.serviceToken}")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(request.body, Charsets.UTF_8))
                .build()
            val response = client.send(httpRequest, HttpResponse.BodyHandlers.ofString())
            PushHttpResponse(
                status = response.statusCode(),
                body = response.body().orEmpty(),
            )
        }

    override fun close() = Unit
}

/**
 * RuStore Push (VK Push Notification Service) sender.
 *
 * Endpoint: `POST https://vkpns.rustore.ru/v1/projects/{projectId}/messages:send`
 * with `Authorization: Bearer {serviceToken}` and a JSON body:
 *
 * ```json
 * {"message":{"token":"...","notification":{"title":"sender","body":"message"},
 *  "android":{"ttl":"604800s","notification":{"channel_id":"chat_messages"}}}}
 * ```
 *
 * Configuration comes from `RUSTORE_PUSH_PROJECT_ID` and
 * `RUSTORE_PUSH_SERVICE_TOKEN`. When either is blank, [enabled] is `false` and
 * [send] is a no-op. Delivery is best effort: 2xx -> [PushSendResult.Sent];
 * 404 / `NOT_FOUND` -> [PushSendResult.InvalidToken] (caller deletes the token);
 * anything else (including 401/403/429/5xx and transport errors) is logged and
 * returned as [PushSendResult.Failed] without throwing.
 *
 * FCM is intentionally not supported: only the RuStore app installed on the
 * device can receive these pushes.
 */
class RuStorePushSender(
    private val projectId: String,
    private val serviceToken: String,
    private val httpClient: PushHttpClient = KtorPushHttpClient(),
    private val json: Json = Json {
        encodeDefaults = true
        explicitNulls = false
    },
) : PushSender, AutoCloseable {

    private val log = LoggerFactory.getLogger(RuStorePushSender::class.java)

    override val enabled: Boolean =
        projectId.isNotBlank() && serviceToken.isNotBlank()

    override suspend fun send(token: String, title: String, body: String): PushSendResult =
        send(token, title, body, null)

    override suspend fun send(
        token: String,
        title: String,
        body: String,
        clickAction: String?,
    ): PushSendResult {
        if (!enabled) return PushSendResult.Disabled

        val payload = RuStoreSendRequest(
            message = RuStoreMessage(
                token = token,
                notification = RuStoreNotification(
                    title = PushText.title(title),
                    body = PushText.body(body),
                ),
                android = RuStoreAndroid(
                    ttl = TTL,
                    notification = RuStoreAndroidNotification(
                        channelId = CHANNEL_ID,
                        clickAction = clickAction,
                        clickActionType = clickAction?.let { 1 },
                    ),
                ),
            ),
        )
        val request = PushHttpRequest(
            url = endpointUrl(),
            serviceToken = serviceToken,
            body = json.encodeToString(RuStoreSendRequest.serializer(), payload),
        )

        return try {
            classify(httpClient.post(request))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never leak the token/service token into logs or the caller.
            log.warn("RuStore push request failed: {}", e.javaClass.simpleName)
            PushSendResult.Failed(status = null, reason = e.javaClass.simpleName)
        }
    }

    private fun endpointUrl(): String =
        "$BASE_URL/${projectId.encodeURLPathPart()}/messages:send"

    private fun classify(response: PushHttpResponse): PushSendResult = when {
        // The provider may report an unknown token either as HTTP 404 or as an
        // error body with code NOT_FOUND, so check that before treating 2xx as sent.
        response.status == 404 || isNotFoundBody(response.body) -> {
            log.info("RuStore push token is invalid (status={})", response.status)
            PushSendResult.InvalidToken
        }
        response.status in 200..299 -> PushSendResult.Sent
        else -> {
            // 401/403/429/5xx: configuration or provider problem, not a bad token.
            log.warn("RuStore push failed (status={})", response.status)
            PushSendResult.Failed(status = response.status, reason = "HTTP ${response.status}")
        }
    }

    private fun isNotFoundBody(body: String): Boolean {
        if (body.isBlank()) return false
        val parsed = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
        val code = parsed?.get("code")?.jsonPrimitive?.contentOrNull
        return code.equals("NOT_FOUND", ignoreCase = true) ||
            body.contains("\"NOT_FOUND\"", ignoreCase = true)
    }

    override fun close() {
        (httpClient as? AutoCloseable)?.close()
    }

    // -----------------------------------------------------------------------
    // Wire payload (field names/order match the RuStore API)
    // -----------------------------------------------------------------------

    @Serializable
    private data class RuStoreSendRequest(val message: RuStoreMessage)

    @Serializable
    private data class RuStoreMessage(
        val token: String,
        val notification: RuStoreNotification,
        val android: RuStoreAndroid,
    )

    @Serializable
    private data class RuStoreNotification(
        val title: String,
        val body: String,
    )

    @Serializable
    private data class RuStoreAndroid(
        val ttl: String,
        val notification: RuStoreAndroidNotification,
    )

    @Serializable
    private data class RuStoreAndroidNotification(
        @SerialName("channel_id") val channelId: String,
        @SerialName("click_action") val clickAction: String? = null,
        @SerialName("click_action_type") val clickActionType: Int? = null,
    )

    private companion object {
        const val BASE_URL = "https://vkpns.rustore.ru/v1/projects"
        const val TTL = "604800s"
        const val CHANNEL_ID = "chat_messages"
    }
}
