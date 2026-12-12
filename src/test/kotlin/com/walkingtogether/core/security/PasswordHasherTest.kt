package com.walkingtogether.core.security

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PasswordHasherTest {

    private val hasher = PasswordHasher(cost = 4)

    @Test
    fun `hash produces a verifiable bcrypt hash`() {
        val hash = hasher.hash("correct-horse-battery")

        assertNotEquals("correct-horse-battery", hash)
        assertTrue(hash.startsWith("\$2"), "expected a bcrypt hash, got: $hash")
        assertTrue(hasher.verify("correct-horse-battery", hash))
    }

    @Test
    fun `same password produces different hashes (unique salt)`() {
        assertNotEquals(hasher.hash("same-password"), hasher.hash("same-password"))
    }

    @Test
    fun `wrong password does not verify`() {
        val hash = hasher.hash("right-password")
        assertFalse(hasher.verify("wrong-password", hash))
    }

    @Test
    fun `empty password does not verify against a real hash`() {
        val hash = hasher.hash("right-password")
        assertFalse(hasher.verify("", hash))
    }

    @Test
    fun `malformed stored hash is a mismatch, not an exception`() {
        assertFalse(hasher.verify("any-password", "not-a-bcrypt-hash"))
        assertFalse(hasher.verify("any-password", ""))
    }

    @Test
    fun `password longer than bcrypt limit is rejected`() {
        assertFailsWith<IllegalArgumentException> {
            hasher.hash("a".repeat(PasswordHasher.MAX_PASSWORD_BYTES + 1))
        }
    }

    @Test
    fun `out of range cost is rejected`() {
        assertFailsWith<IllegalArgumentException> { PasswordHasher(cost = PasswordHasher.MIN_COST - 1) }
        assertFailsWith<IllegalArgumentException> { PasswordHasher(cost = PasswordHasher.MAX_COST + 1) }
    }

    @Test
    fun `default cost is 12`() {
        assertEquals(12, PasswordHasher.DEFAULT_COST)
    }
}
