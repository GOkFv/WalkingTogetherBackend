package com.walkingtogether

import com.walkingtogether.core.security.JwtService
import com.walkingtogether.core.security.PasswordHasher
import com.walkingtogether.features.auth.AuthService
import com.walkingtogether.features.auth.InMemoryAuthRepository
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ApplicationTest {

    private val jwtService = JwtService(
        secret = "application-test-secret-0123456789-abcdef",
        issuer = "test-issuer",
        audience = "test-audience",
    )

    private fun newAuthService(repository: InMemoryAuthRepository = InMemoryAuthRepository()) = AuthService(
        repository = repository,
        jwtService = jwtService,
        hasher = PasswordHasher(cost = 4),
        ioDispatcher = Dispatchers.Unconfined,
    )

    private fun ApplicationTestBuilder.installApp(
        authService: AuthService = newAuthService(),
        databaseHealthy: Boolean = true,
    ) {
        application {
            configureHttp(authService, healthCheck = { databaseHealthy })
        }
    }

    private fun bodyJson(body: String) = Json.parseToJsonElement(body).jsonObject

    @Test
    fun `health returns ok when database is up`() = testApplication {
        installApp()

        val response = client.get("/health")

        assertEquals(HttpStatusCode.OK, response.status)
        val json = bodyJson(response.bodyAsText())
        assertEquals("ok", json["status"]!!.jsonPrimitive.content)
        assertEquals("up", json["database"]!!.jsonPrimitive.content)
    }

    @Test
    fun `health returns 503 when database is down`() = testApplication {
        installApp(databaseHealthy = false)

        val response = client.get("/health")

        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        val json = bodyJson(response.bodyAsText())
        assertEquals("degraded", json["status"]!!.jsonPrimitive.content)
        assertEquals("down", json["database"]!!.jsonPrimitive.content)
    }

    @Test
    fun `register without username succeeds and returns token`() = testApplication {
        installApp()

        val response = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody("""{"email":"android@example.com","password":"secret123"}""")
        }

        assertEquals(HttpStatusCode.Created, response.status)
        val token = bodyJson(response.bodyAsText())["token"]!!.jsonPrimitive.content
        val decoded = jwtService.verifier().verify(token)
        assertEquals(1L, decoded.getClaim("userId").asLong())

        val me = client.get("/me") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, me.status)
        val profile = bodyJson(me.bodyAsText())
        assertEquals("android@example.com", profile["email"]!!.jsonPrimitive.content)
        assertEquals("android", profile["username"]!!.jsonPrimitive.content)
    }

    @Test
    fun `register duplicate email returns 409 json`() = testApplication {
        installApp()

        val first = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody("""{"email":"dup@example.com","password":"secret123"}""")
        }
        assertEquals(HttpStatusCode.Created, first.status)

        val second = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody("""{"email":"DUP@example.com","password":"secret123"}""")
        }

        assertEquals(HttpStatusCode.Conflict, second.status)
        assertEquals("email_already_exists", bodyJson(second.bodyAsText())["error"]!!.jsonPrimitive.content)
    }

    @Test
    fun `register with invalid email returns 400 json`() = testApplication {
        installApp()

        val response = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody("""{"email":"not-an-email","password":"secret123"}""")
        }

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals("validation_error", bodyJson(response.bodyAsText())["error"]!!.jsonPrimitive.content)
    }

    @Test
    fun `register with short password returns 400 json`() = testApplication {
        installApp()

        val response = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody("""{"email":"user@example.com","password":"123"}""")
        }

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals("validation_error", bodyJson(response.bodyAsText())["error"]!!.jsonPrimitive.content)
    }

    @Test
    fun `malformed json body returns 400 json`() = testApplication {
        installApp()

        val response = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody("""{"email":""")
        }

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals("validation_error", bodyJson(response.bodyAsText())["error"]!!.jsonPrimitive.content)
    }

    @Test
    fun `login returns token and wrong password returns 401`() = testApplication {
        installApp()

        client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody("""{"email":"login@example.com","password":"secret123"}""")
        }

        val success = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"email":"login@example.com","password":"secret123"}""")
        }
        assertEquals(HttpStatusCode.OK, success.status)
        assertTrue(bodyJson(success.bodyAsText())["token"]!!.jsonPrimitive.content.isNotEmpty())

        val failure = client.post("/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"email":"login@example.com","password":"wrong-password"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, failure.status)
        assertEquals("invalid_credentials", bodyJson(failure.bodyAsText())["error"]!!.jsonPrimitive.content)
    }

    @Test
    fun `me returns profile for a valid token and 401 without token`() = testApplication {
        installApp()

        val register = client.post("/auth/register") {
            contentType(ContentType.Application.Json)
            setBody("""{"email":"profile@example.com","password":"secret123","username":"walker"}""")
        }
        val token = bodyJson(register.bodyAsText())["token"]!!.jsonPrimitive.content

        val authorized = client.get("/me") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, authorized.status)
        val json = bodyJson(authorized.bodyAsText())
        assertEquals("profile@example.com", json["email"]!!.jsonPrimitive.content)
        assertEquals("walker", json["username"]!!.jsonPrimitive.content)

        val anonymous = client.get("/me")
        assertEquals(HttpStatusCode.Unauthorized, anonymous.status)
    }

    @Test
    fun `unknown route returns json 404`() = testApplication {
        installApp()

        val response = client.get("/does-not-exist")

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals("not_found", bodyJson(response.bodyAsText())["error"]!!.jsonPrimitive.content)
    }
}
