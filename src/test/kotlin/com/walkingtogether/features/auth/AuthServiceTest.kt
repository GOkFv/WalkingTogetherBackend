package com.walkingtogether.features.auth

import com.walkingtogether.core.http.ConflictException
import com.walkingtogether.core.http.NotFoundException
import com.walkingtogether.core.http.UnauthorizedException
import com.walkingtogether.core.security.JwtService
import com.walkingtogether.core.security.PasswordHasher
import com.walkingtogether.features.auth.models.LoginRequest
import com.walkingtogether.features.auth.models.RegisterRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AuthServiceTest {

    private val repository = InMemoryAuthRepository()
    private val jwtService = JwtService(
        secret = "auth-service-test-secret-0123456789",
        issuer = "test",
        audience = "test",
    )
    private val service = AuthService(
        repository = repository,
        jwtService = jwtService,
        hasher = PasswordHasher(cost = 4),
        ioDispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun `register stores normalized email, generated username and returns token`() = runBlocking {
        val response = service.register(
            RegisterRequest(email = "New.User@Example.COM", password = "secret123")
        )

        val user = assertNotNull(repository.findByEmail("new.user@example.com"))
        assertEquals("new.user", user.username)
        assertTrue(user.passwordHash.startsWith("\$2"))
        assertEquals(user.id, jwtService.verifier().verify(response.token).getClaim("userId").asLong())
    }

    @Test
    fun `register keeps explicitly provided username`() = runBlocking {
        service.register(
            RegisterRequest(email = "walker@example.com", password = "secret123", username = "  trail-walker ")
        )

        val user = assertNotNull(repository.findByEmail("walker@example.com"))
        assertEquals("trail-walker", user.username)
    }

    @Test
    fun `register rejects duplicate email with 409 semantics`() = runBlocking {
        service.register(RegisterRequest(email = "dup@example.com", password = "secret123"))

        val error = assertFailsWith<ConflictException> {
            service.register(RegisterRequest(email = "DUP@example.com", password = "secret123"))
        }
        assertEquals("email_already_exists", error.errorCode)
    }

    @Test
    fun `register rejects invalid input`() = runBlocking {
        assertFailsWith<com.walkingtogether.core.http.ValidationException> {
            service.register(RegisterRequest(email = "invalid", password = "secret123"))
        }
        Unit
    }

    @Test
    fun `login returns a token for valid credentials`() = runBlocking {
        service.register(RegisterRequest(email = "login@example.com", password = "secret123"))

        val response = service.login(LoginRequest(email = "LOGIN@example.com", password = "secret123"))

        val decoded = jwtService.verifier().verify(response.token)
        val user = assertNotNull(repository.findByEmail("login@example.com"))
        assertEquals(user.id, decoded.getClaim("userId").asLong())
    }

    @Test
    fun `login rejects wrong password`() = runBlocking {
        service.register(RegisterRequest(email = "wrong@example.com", password = "secret123"))

        val error = assertFailsWith<UnauthorizedException> {
            service.login(LoginRequest(email = "wrong@example.com", password = "bad-password"))
        }
        assertEquals("invalid_credentials", error.errorCode)
    }

    @Test
    fun `login rejects unknown email with the same error`() = runBlocking {
        val error = assertFailsWith<UnauthorizedException> {
            service.login(LoginRequest(email = "ghost@example.com", password = "secret123"))
        }
        assertEquals("invalid_credentials", error.errorCode)
    }

    @Test
    fun `getMe returns user profile`() = runBlocking {
        val registered = service.register(RegisterRequest(email = "me@example.com", password = "secret123"))
        val userId = jwtService.verifier().verify(registered.token).getClaim("userId").asLong()

        val user = service.getMe(userId)

        assertEquals(userId, user.id)
        assertEquals("me@example.com", user.email)
        assertEquals("me", user.username)
        assertEquals(false, user.emailVerified)
    }

    @Test
    fun `getMe throws not found for unknown user`() = runBlocking {
        assertFailsWith<NotFoundException> { service.getMe(999L) }
        Unit
    }

    @Test
    fun `delete account checks password, removes user and revokes existing token`() = runBlocking {
        val registered = service.register(
            RegisterRequest(email = "delete@example.com", password = "secret123")
        )
        val userId = jwtService.verifier().verify(registered.token).getClaim("userId").asLong()

        val wrong = assertFailsWith<UnauthorizedException> {
            service.deleteAccount(userId, "wrong-password")
        }
        assertEquals("invalid_password", wrong.errorCode)
        assertNotNull(repository.findById(userId), "wrong password must not delete the account")

        service.deleteAccount(userId, "secret123")

        assertNull(repository.findById(userId))
        assertTrue(repository.isAccountDeleted(userId))
        assertFalse(service.isTokenVersionValid(userId, tokenVersion = 0))

        // The email is free again and a fresh account gets a different id.
        val again = service.register(
            RegisterRequest(email = "delete@example.com", password = "new-secret")
        )
        val newId = jwtService.verifier().verify(again.token).getClaim("userId").asLong()
        assertNotEquals(userId, newId)
    }
}
