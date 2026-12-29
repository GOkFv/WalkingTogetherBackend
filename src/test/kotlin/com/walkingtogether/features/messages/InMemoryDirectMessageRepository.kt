package com.walkingtogether.features.messages

import java.time.OffsetDateTime
import java.time.ZoneOffset

/** In-memory [DirectMessageRepository] for unit and Ktor tests (no database). */
class InMemoryDirectMessageRepository : DirectMessageRepository {

    private data class Stored(val dto: DirectMessageDto, val read: Boolean = false)

    private val rows = mutableListOf<Stored>()
    private var nextId = 1L

    override suspend fun list(userId: Long, otherUserId: Long, afterId: Long?): List<DirectMessageDto> {
        val pair = rows
            .map { it.dto }
            .filter {
                (it.senderId == userId && it.recipientId == otherUserId) ||
                    (it.senderId == otherUserId && it.recipientId == userId)
            }
            .sortedBy { it.id }
        return if (afterId != null && afterId > 0L) {
            pair.filter { it.id > afterId }.take(500)
        } else {
            pair.takeLast(200)
        }
    }

    override suspend fun create(
        senderId: Long,
        recipientId: Long,
        text: String,
        imageUrl: String?,
    ): DirectMessageDto {
        val dto = DirectMessageDto(
            id = nextId++,
            senderId = senderId,
            recipientId = recipientId,
            text = text,
            createdAt = OffsetDateTime.now(ZoneOffset.UTC).toString(),
            imageUrl = imageUrl,
        )
        rows += Stored(dto)
        return dto
    }

    override suspend fun markRead(userId: Long, otherUserId: Long, now: OffsetDateTime): Int {
        var marked = 0
        for (index in rows.indices) {
            val row = rows[index]
            if (
                row.dto.senderId == otherUserId && row.dto.recipientId == userId && !row.read
            ) {
                rows[index] = row.copy(read = true)
                marked++
            }
        }
        return marked
    }

    /** Test helper: stored messages in insertion order. */
    fun stored(): List<DirectMessageDto> = rows.map { it.dto }
}
