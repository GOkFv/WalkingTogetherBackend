package com.walkingtogether.core.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AppConfigTest {

    private val validEnv = mapOf(
        "JWT_SECRET" to "a".repeat(40),
        "DB_PASSWORD" to "db-password",
    )

    @Test
    fun `missing secrets fail fast and mention both variables`() {
        val error = assertFailsWith<ConfigurationException> { AppConfig.load(emptyMap()) }

        val message = error.message.orEmpty()
        assertTrue(message.contains("JWT_SECRET"), message)
        assertTrue(message.contains("DB_PASSWORD"), message)
        assertTrue(message.contains(".env.example"), message)
    }

    @Test
    fun `too short jwt secret is rejected`() {
        val error = assertFailsWith<ConfigurationException> {
            AppConfig.load(mapOf("JWT_SECRET" to "short", "DB_PASSWORD" to "db-password"))
        }

        assertTrue(error.message.orEmpty().contains("JWT_SECRET"))
    }

    @Test
    fun `local defaults are applied for non secret settings`() {
        val config = AppConfig.load(validEnv)

        assertEquals("jdbc:postgresql://127.0.0.1:5432/walking_db", config.database.url)
        assertEquals("walking", config.database.user)
        assertEquals("walkingtogether", config.jwt.issuer)
        assertEquals("walkingtogether", config.jwt.audience)
        assertEquals(60L, config.jwt.ttlMinutes)
        assertEquals(8080, config.port)
    }

    @Test
    fun `environment values override defaults`() {
        val config = AppConfig.load(
            validEnv + mapOf(
                "DB_URL" to "jdbc:postgresql://db:5432/other",
                "DB_USER" to "other-user",
                "JWT_ISSUER" to "issuer",
                "JWT_AUDIENCE" to "audience",
                "JWT_TTL_MINUTES" to "15",
                "PORT" to "9090",
            )
        )

        assertEquals("jdbc:postgresql://db:5432/other", config.database.url)
        assertEquals("other-user", config.database.user)
        assertEquals("issuer", config.jwt.issuer)
        assertEquals("audience", config.jwt.audience)
        assertEquals(15L, config.jwt.ttlMinutes)
        assertEquals(9090, config.port)
    }

    @Test
    fun `blank db password is treated as missing`() {
        assertFailsWith<ConfigurationException> {
            AppConfig.load(validEnv + mapOf("DB_PASSWORD" to "   "))
        }
    }

    @Test
    fun `invalid ttl and port fall back to defaults`() {
        val config = AppConfig.load(validEnv + mapOf("JWT_TTL_MINUTES" to "nope", "PORT" to "-1"))

        assertEquals(60L, config.jwt.ttlMinutes)
        assertEquals(8080, config.port)
    }
}
