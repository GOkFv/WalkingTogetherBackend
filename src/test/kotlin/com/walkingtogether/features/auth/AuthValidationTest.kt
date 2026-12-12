package com.walkingtogether.features.auth

import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.features.auth.models.RegisterRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AuthValidationTest {

    @Test
    fun `valid registration is normalized`() {
        val result = AuthValidation.validateRegister(
            RegisterRequest(
                email = "  Test.User@Example.COM ",
                password = "secret123",
                username = "  walker  ",
            )
        )

        assertEquals("test.user@example.com", result.email)
        assertEquals("secret123", result.password)
        assertEquals("walker", result.username)
    }

    @Test
    fun `username is generated from email when omitted`() {
        val result = AuthValidation.validateRegister(
            RegisterRequest(email = "Test.User@Example.COM", password = "secret123")
        )

        assertEquals("test.user", result.username)
    }

    @Test
    fun `blank username is generated from email`() {
        val result = AuthValidation.validateRegister(
            RegisterRequest(email = "john.doe@example.com", password = "secret123", username = "   ")
        )

        assertEquals("john.doe", result.username)
    }

    @Test
    fun `invalid email formats are rejected`() {
        listOf(
            "not-an-email",
            "@example.com",
            "user@",
            "user@example",
            "user name@example.com",
            "user@exa mple.com",
        ).forEach { email ->
            assertFailsWith<ValidationException>("email should be rejected: $email") {
                AuthValidation.validateRegister(RegisterRequest(email, "secret123"))
            }
        }
    }

    @Test
    fun `email longer than 255 characters is rejected`() {
        val email = "a".repeat(251) + "@b.co" // 256 chars, matches the regex shape

        assertFailsWith<ValidationException> {
            AuthValidation.validateRegister(RegisterRequest(email, "secret123"))
        }
    }

    @Test
    fun `password shorter than 6 characters is rejected`() {
        assertFailsWith<ValidationException> {
            AuthValidation.validateRegister(RegisterRequest("user@example.com", "12345"))
        }
    }

    @Test
    fun `password longer than 72 bytes is rejected`() {
        assertFailsWith<ValidationException> {
            AuthValidation.validateRegister(RegisterRequest("user@example.com", "a".repeat(73)))
        }
    }

    @Test
    fun `username shorter than 3 characters is rejected`() {
        assertFailsWith<ValidationException> {
            AuthValidation.validateRegister(RegisterRequest("user@example.com", "secret123", "ab"))
        }
    }

    @Test
    fun `username longer than 50 characters is rejected`() {
        assertFailsWith<ValidationException> {
            AuthValidation.validateRegister(RegisterRequest("user@example.com", "secret123", "u".repeat(51)))
        }
    }

    @Test
    fun `username bounds are inclusive`() {
        assertEquals(
            "abc",
            AuthValidation.validateRegister(RegisterRequest("user@example.com", "secret123", "abc")).username,
        )
        val maxUsername = "u".repeat(50)
        assertEquals(
            maxUsername,
            AuthValidation.validateRegister(RegisterRequest("user@example.com", "secret123", maxUsername)).username,
        )
    }

    @Test
    fun `login email is normalized`() {
        val (email, password) = AuthValidation.validateLogin("  USER@Example.COM ", "secret123")

        assertEquals("user@example.com", email)
        assertEquals("secret123", password)
    }

    @Test
    fun `login with empty password is rejected`() {
        assertFailsWith<ValidationException> {
            AuthValidation.validateLogin("user@example.com", "")
        }
    }

    @Test
    fun `generated username is sanitized and capped`() {
        assertEquals("user", AuthValidation.generateUsername("@example.com"))
        assertEquals("a".repeat(50), AuthValidation.generateUsername("a".repeat(60) + "@example.com"))
        assertTrue(AuthValidation.generateUsername("имя@example.com").isNotEmpty())
    }
}
