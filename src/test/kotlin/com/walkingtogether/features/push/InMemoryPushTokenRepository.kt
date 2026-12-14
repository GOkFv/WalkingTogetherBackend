package com.walkingtogether.features.push

import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * In-memory [PushTokenRepository] for Ktor/unit tests. Mirrors the database
 * semantics: `token` is globally unique, so registering a token for another user
 * reassigns the existing row (keeping `createdAt`, bumping `updatedAt`).
 */
class InMemoryPushTokenRepository : PushTokenRepository {

    private data class Stored(
        val id: Long,
        val userId: Long,
        val token: String,
        val platform: String,
        val createdAt: OffsetDateTime,
        val updatedAt: OffsetDateTime,
    )

    private val byToken = linkedMapOf<String, Stored>()
    private var nextId = 1L

    override suspend fun upsertToken(userId: Long, token: String, platform: String): Boolean {
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val existing = byToken[token]
        if (existing != null) {
            byToken[token] = existing.copy(userId = userId, platform = platform, updatedAt = now)
            return false
        }
        byToken[token] = Stored(
            id = nextId++,
            userId = userId,
            token = token,
            platform = platform,
            createdAt = now,
            updatedAt = now,
        )
        return true
    }

    override suspend fun removeToken(userId: Long, token: String): Boolean {
        val existing = byToken[token] ?: return false
        if (existing.userId != userId) return false
        byToken.remove(token)
        return true
    }

    override suspend fun removeTokenByToken(token: String): Boolean = byToken.remove(token) != null

    override suspend fun tokensForUsers(userIds: Collection<Long>): List<PushTokenRecord> =
        if (userIds.isEmpty()) {
            emptyList()
        } else {
            byToken.values
                .filter { it.userId in userIds }
                .sortedBy { it.id }
                .map { it.toRecord() }
        }

    override suspend fun listTokens(userId: Long): List<PushTokenRecord> =
        byToken.values
            .filter { it.userId == userId }
            .sortedBy { it.id }
            .map { it.toRecord() }

    /** Test helpers. */
    fun tokenCount(): Int = byToken.size

    fun ownerOf(token: String): Long? = byToken[token]?.userId

    fun tokensOf(userId: Long): List<String> =
        byToken.values.filter { it.userId == userId }.map { it.token }

    private fun Stored.toRecord(): PushTokenRecord = PushTokenRecord(
        id = id,
        userId = userId,
        token = token,
        platform = platform,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )
}
