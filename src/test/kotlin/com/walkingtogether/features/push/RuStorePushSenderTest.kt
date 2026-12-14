package com.walkingtogether.features.push

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RuStorePushSenderTest {

    private class FakeHttp(
        private val response: () -> PushHttpResponse,
    ) : PushHttpClient {
        val requests = mutableListOf<PushHttpRequest>()

        override suspend fun post(request: PushHttpRequest): PushHttpResponse {
            requests += request
            return response()
        }
    }

    private fun sender(
        http: PushHttpClient,
        projectId: String = "project-1",
        serviceToken: String = "service-secret",
    ) = RuStorePushSender(projectId, serviceToken, httpClient = http)

    @Test
    fun `sends the documented RuStore payload with bearer header`() = runBlocking {
        val http = FakeHttp { PushHttpResponse(200) }

        val result = sender(http).send("device-token", "Alice", "Hello")

        assertEquals(PushSendResult.Sent, result)
        val request = http.requests.single()
        assertEquals(
            "https://vkpns.rustore.ru/v1/projects/project-1/messages:send",
            request.url,
        )
        assertEquals("service-secret", request.serviceToken)
        assertEquals(
            """{"message":{"token":"device-token","notification":{"title":"Alice","body":"Hello"},"android":{"ttl":"604800s","notification":{"channel_id":"chat_messages"}}}}""",
            request.body,
        )
    }

    @Test
    fun `blank configuration disables the sender without any HTTP call`() = runBlocking {
        val http = FakeHttp { error("must not be called") }

        val missingProject = sender(http, projectId = "   ")
        val missingToken = sender(http, serviceToken = "")
        val bothBlank = sender(http, projectId = "", serviceToken = "  ")

        for (disabled in listOf(missingProject, missingToken, bothBlank)) {
            assertFalse(disabled.enabled)
            assertEquals(
                PushSendResult.Disabled,
                disabled.send("device-token", "Alice", "Hello"),
            )
        }
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun `404 and NOT_FOUND body mean an invalid token`() = runBlocking {
        val notFound = sender(FakeHttp { PushHttpResponse(404, """{"code":"NOT_FOUND"}""") })
        assertEquals(PushSendResult.InvalidToken, notFound.send("device", "Alice", "Hello"))

        val notFoundBody = sender(FakeHttp { PushHttpResponse(200, """{"code":"NOT_FOUND"}""") })
        assertEquals(PushSendResult.InvalidToken, notFoundBody.send("device", "Alice", "Hello"))

        val lowercaseBody = sender(FakeHttp { PushHttpResponse(400, """{"error":"not_found"}""") })
        assertEquals(PushSendResult.InvalidToken, lowercaseBody.send("device", "Alice", "Hello"))
    }

    @Test
    fun `auth, rate limit and server failures are returned without throwing`() = runBlocking {
        for (status in listOf(400, 401, 403, 429, 500, 503)) {
            val http = FakeHttp { PushHttpResponse(status, "oops") }

            val result = sender(http).send("device", "Alice", "Hello")

            assertEquals(PushSendResult.Failed(status = status, reason = "HTTP $status"), result)
        }
    }

    @Test
    fun `transport exceptions become failures and never escape`() = runBlocking {
        val http = FakeHttp { throw IllegalStateException("connection refused") }

        val result = sender(http).send("device", "Alice", "Hello")

        assertEquals(PushSendResult.Failed(status = null, reason = "IllegalStateException"), result)
    }

    @Test
    fun `title and body are sanitized and truncated`() = runBlocking {
        val http = FakeHttp { PushHttpResponse(200) }

        val result = sender(http).send(
            token = "device",
            title = "  Alice\nAdmin\t",
            body = "Hello\n\nWorld" + "x".repeat(600),
        )

        assertEquals(PushSendResult.Sent, result)
        val message = Json.parseToJsonElement(http.requests.single().body)
            .jsonObject.getValue("message").jsonObject
        val notification = message.getValue("notification").jsonObject
        val title = notification.getValue("title").jsonPrimitive.content
        val body = notification.getValue("body").jsonPrimitive.content

        assertEquals("Alice Admin", title)
        assertTrue(title.length <= PushText.MAX_TITLE_LENGTH)
        assertTrue(body.startsWith("Hello World"), body.take(30))
        assertEquals(PushText.MAX_BODY_LENGTH, body.length)
    }
}
