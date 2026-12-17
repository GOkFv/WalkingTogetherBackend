package com.walkingtogether.features.profile

import java.time.OffsetDateTime

/** In-memory email code store with the same replace/expiry/attempt semantics as the Exposed one. */
class InMemoryEmailCodeRepository : EmailCodeRepository {
    private val rows = mutableListOf<EmailCodeRecord>()
    private var nextId = 1L

    override suspend fun insertCode(
        userId: Long,
        purpose: String,
        newEmail: String?,
        codeHash: String,
        expiresAt: OffsetDateTime,
        createdAt: OffsetDateTime,
    ): Long {
        for (i in rows.indices) {
            val row = rows[i]
            if (row.purpose == purpose && row.usedAt == null) {
                rows[i] = row.copy(usedAt = createdAt)
            }
        }
        val id = nextId++
        rows += EmailCodeRecord(
            id = id,
            purpose = purpose,
            newEmail = newEmail,
            codeHash = codeHash,
            expiresAt = expiresAt,
            attempts = 0,
            createdAt = createdAt,
            usedAt = null,
        )
        return id
    }

    override suspend fun latest(userId: Long, purpose: String, onlyUnused: Boolean): EmailCodeRecord? {
        val candidates = rows.filter { r ->
            r.purpose == purpose && (!onlyUnused || r.usedAt == null)
        }
        return candidates.maxWithOrNull(compareBy<EmailCodeRecord> { it.createdAt }.thenBy { it.id })
    }

    override suspend fun incrementAttempts(id: Long): Int {
        val index = rows.indexOfFirst { it.id == id }
        if (index < 0) return 0
        val updated = rows[index].copy(attempts = rows[index].attempts + 1)
        rows[index] = updated
        return updated.attempts
    }

    override suspend fun markUsed(id: Long, usedAt: OffsetDateTime): Boolean {
        val index = rows.indexOfFirst { it.id == id && it.usedAt == null }
        if (index < 0) return false
        rows[index] = rows[index].copy(usedAt = usedAt)
        return true
    }

    override suspend fun delete(id: Long) {
        rows.removeAll { it.id == id }
    }

    fun all(): List<EmailCodeRecord> = rows.toList()
}
