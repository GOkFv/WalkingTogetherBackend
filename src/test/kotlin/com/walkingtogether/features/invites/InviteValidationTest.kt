package com.walkingtogether.features.invites

import com.walkingtogether.core.http.ValidationException
import com.walkingtogether.features.invites.models.CreateInviteRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class InviteValidationTest {

    @Test
    fun `omitted fields use 24 hours and 10 uses`() {
        val params = InviteValidation.validateCreate(CreateInviteRequest())

        assertEquals(24, params.expiresInHours)
        assertEquals(10, params.maxUses)
    }

    @Test
    fun `bounds are inclusive`() {
        val smallest = InviteValidation.validateCreate(
            CreateInviteRequest(expiresInHours = 1, maxUses = 1),
        )
        assertEquals(1, smallest.expiresInHours)
        assertEquals(1, smallest.maxUses)

        val largest = InviteValidation.validateCreate(
            CreateInviteRequest(expiresInHours = 168, maxUses = 100),
        )
        assertEquals(168, largest.expiresInHours)
        assertEquals(100, largest.maxUses)
    }

    @Test
    fun `out of range lifetimes and use caps are rejected`() {
        listOf(0, -1, 169).forEach { hours ->
            assertFailsWith<ValidationException>("expiresInHours=$hours") {
                InviteValidation.validateCreate(CreateInviteRequest(expiresInHours = hours))
            }
        }
        listOf(0, -3, 101).forEach { uses ->
            assertFailsWith<ValidationException>("maxUses=$uses") {
                InviteValidation.validateCreate(CreateInviteRequest(maxUses = uses))
            }
        }
    }

    @Test
    fun `codes are trimmed, upper-cased and format checked`() {
        assertEquals("ABCD2345", InviteValidation.normalizeCode("  abcd2345 "))
        assertEquals("ABCDEF23", InviteValidation.normalizeCode("abcdef23"))

        assertNull(InviteValidation.normalizeCode(null))
        assertNull(InviteValidation.normalizeCode(""))
        assertNull(InviteValidation.normalizeCode("abc")) // too short
        assertNull(InviteValidation.normalizeCode("ABCDE!")) // not URL-safe
        assertNull(InviteValidation.normalizeCode("ABCDEFGHIJK")) // too long
    }
}
