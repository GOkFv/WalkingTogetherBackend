package com.walkingtogether.features.friends

import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UserSearchQueryTest {

    @Test
    fun `query is trimmed, whitespace-collapsed and length-capped`() {
        assertEquals("Мария", UserSearchQuery.normalize("  Мария  "))
        assertEquals("Anna Maria", UserSearchQuery.normalize("Anna \n\t  Maria"))
        assertEquals(UserSearchQuery.MAX_LENGTH, UserSearchQuery.normalize("x".repeat(200)).length)
    }

    @Test
    fun `short and blank queries are not searched`() {
        assertFalse(UserSearchQuery.isSearchable(UserSearchQuery.normalize(" ")))
        assertFalse(UserSearchQuery.isSearchable(UserSearchQuery.normalize("a")))
        assertTrue(UserSearchQuery.isSearchable(UserSearchQuery.normalize("ab")))
    }

    private fun record(requester: Long, status: String = "PENDING") = FriendshipRecord(
        id = 7L,
        requesterId = requester,
        addresseeId = if (requester == 1L) 2L else 1L,
        status = status,
        createdAt = OffsetDateTime.now(),
    )

    @Test
    fun `relationship maps to the action shown in search results`() {
        assertEquals("NONE" to null, userSearchRelation(1L, null))
        assertEquals("FRIEND" to null, userSearchRelation(1L, record(2L, "ACCEPTED")))
        assertEquals("OUTGOING" to 7L, userSearchRelation(1L, record(1L)))
        assertEquals("INCOMING" to 7L, userSearchRelation(1L, record(2L)))
    }
}
