package com.walkingtogether.features.invites

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class InviteCodeGeneratorTest {

    @Test
    fun `codes are short, url safe and avoid look-alike characters`() {
        val codes = List(200) { InviteCodeGenerator.generate() }

        // A-H, J-N, P-Z and 2-9: no 0/O, 1/I, which are easy to confuse when typed.
        val pattern = Regex("^[A-HJ-NP-Z2-9]{8}$")
        codes.forEach { code ->
            assertTrue(pattern.matches(code), "Unexpected invite code: $code")
        }
        assertEquals(codes.size, codes.toSet().size, "Generated invite codes must not repeat")
    }

    @Test
    fun `length is configurable only inside the 6 to 10 range`() {
        assertEquals(6, InviteCodeGenerator.generate(6).length)
        assertEquals(10, InviteCodeGenerator.generate(10).length)
        assertFailsWith<IllegalArgumentException> { InviteCodeGenerator.generate(5) }
        assertFailsWith<IllegalArgumentException> { InviteCodeGenerator.generate(11) }
    }
}
