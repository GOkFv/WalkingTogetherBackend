package com.walkingtogether.features.routes

import com.walkingtogether.features.routes.models.RouteSummaryDto
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Ordering of the community catalog ("Маршруты" / "Обзор" tab): the default
 * (sort missing/unknown) must behave like `sort=new` — creation time descending,
 * route id descending as a deterministic tie-break.
 */
class CommunityCatalogSortTest {

    private fun entry(
        id: Long,
        createdAt: String,
        likes: Int = 0,
        comments: Int = 0,
        completions: Int = 0,
        nearKm: Double? = null,
    ) = CatalogEntry(
        summary = RouteSummaryDto(
            id = id,
            creatorId = 1L,
            creatorName = "alice",
            title = "Маршрут $id",
            type = "walking",
            difficulty = "easy",
            maxParticipants = 10,
            currentParticipants = 1,
            status = "ACTIVE",
            createdAt = createdAt,
            updatedAt = createdAt,
            version = 1,
            likeCount = likes,
            commentCount = comments,
            completionCount = completions,
            distanceKm = nearKm,
        ),
        createdAt = OffsetDateTime.parse(createdAt),
        nearDistanceKm = nearKm,
    )

    private fun ids(entries: List<CatalogEntry>, sort: String?): List<Long> =
        entries.sortedWith(communityCatalogComparator(sort)).map { it.summary.id }

    private val sample = listOf(
        entry(1L, "2026-01-01T10:00:00Z"),
        entry(3L, "2026-01-02T10:00:00Z"),
        entry(2L, "2026-01-03T10:00:00Z"),
        // Same creation instant as id 2: the deterministic tie-break is routeId DESC.
        entry(4L, "2026-01-03T10:00:00Z"),
    )

    @Test
    fun `default and new sort are newest first with deterministic tie-break`() {
        val expected = listOf(4L, 2L, 3L, 1L)
        assertEquals(expected, ids(sample, null), "sort absent must use createdAt DESC")
        assertEquals(expected, ids(sample, "new"), "sort=new must use createdAt DESC")
        assertEquals(expected, ids(sample, "NEW"), "sort value is case-insensitive")
        assertEquals(expected, ids(sample, "  new  "), "sort value is trimmed")
        assertEquals(expected, ids(sample, "definitely-not-a-sort"), "unknown sort falls back to newest first")
        assertEquals(expected, ids(sample, ""), "blank sort falls back to newest first")
        assertEquals(expected, ids(sample, "   "), "whitespace sort falls back to newest first")
        assertEquals(
            ids(sample, "new"),
            ids(sample, null),
            "default ordering must be identical to the explicit 'new' ordering",
        )
    }

    @Test
    fun `default ordering is by createdAt and not by repository startsAt order`() {
        // The route repository lists by startsAt; a newer-created route may start
        // earlier. The catalog default must still put the newer-created one first.
        val newerButStartsEarlier = listOf(
            entry(10L, "2026-01-01T09:00:00Z"),
            entry(11L, "2026-01-05T09:00:00Z"),
        )
        assertEquals(listOf(11L, 10L), ids(newerButStartsEarlier, null))
    }

    @Test
    fun `popular and distance sorts keep deterministic createdAt and id tie-breaks`() {
        val popular = listOf(
            entry(1L, "2026-01-01T10:00:00Z", likes = 1),
            entry(2L, "2026-01-01T10:00:00Z", likes = 1),
            entry(3L, "2026-01-01T10:00:00Z", likes = 2),
        )
        // popularity = likes*3 (+ completion*2 + comments); ids 1 and 2 tie -> id DESC.
        assertEquals(listOf(3L, 2L, 1L), ids(popular, "popular"))

        val distances = listOf(
            entry(1L, "2026-01-01T10:00:00Z", nearKm = 1.0),
            entry(2L, "2026-01-01T10:00:00Z", nearKm = 1.0),
            entry(3L, "2026-01-01T10:00:00Z", nearKm = 0.5),
            entry(4L, "2026-01-01T10:00:00Z", nearKm = null),
        )
        // Closest first; equal distances tie-break by id DESC; unknown distance last.
        assertEquals(listOf(3L, 2L, 1L, 4L), ids(distances, "distance"))
    }
}
