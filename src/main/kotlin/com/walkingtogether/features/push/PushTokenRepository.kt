package com.walkingtogether.features.push

import com.walkingtogether.core.database.isUniqueViolation
import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.push.table.PushTokensTable
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.exceptions.ExposedSQLException
import org.jetbrains.exposed.sql.Op
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** Persisted push token (internal record, not the API DTO). */
data class PushTokenRecord(
    val id: Long,
    val userId: Long,
    val token: String,
    val platform: String,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
)

/**
 * Persistence boundary for device push tokens. Implementations may perform
 * blocking JDBC calls: callers (see [PushTokenService]) run them on an IO dispatcher.
 */
interface PushTokenRepository {

    /**
     * Registers [token] for [userId]. The token is globally unique: when it already
     * exists for another user (the device switched accounts) the row is reassigned
     * to [userId]. Returns `true` when a new row was inserted, `false` when an
     * existing row was updated.
     */
    suspend fun upsertToken(userId: Long, token: String, platform: String): Boolean

    /** Removes [token] only when it belongs to [userId]; `true` when a row was deleted. */
    suspend fun removeToken(userId: Long, token: String): Boolean

    /** Removes [token] regardless of its owner (invalid-token cleanup); `true` when deleted. */
    suspend fun removeTokenByToken(token: String): Boolean

    /** All tokens of the given users; empty input performs no query. */
    suspend fun tokensForUsers(userIds: Collection<Long>): List<PushTokenRecord>

    /** Tokens owned by [userId], ordered by id. */
    suspend fun listTokens(userId: Long): List<PushTokenRecord>
}

class ExposedPushTokenRepository : PushTokenRepository {

    override suspend fun upsertToken(userId: Long, token: String, platform: String): Boolean {
        val now = OffsetDateTime.now(ZoneOffset.UTC)

        return try {
            transaction {
                // Update first (unique token): covers both "same user re-registers" and
                // "another account signed in on this device" without a read round-trip.
                val updated = PushTokensTable.update({ PushTokensTable.token eq token }) {
                    it[PushTokensTable.userId] = EntityID(userId, Users)
                    it[PushTokensTable.platform] = platform
                    it[PushTokensTable.updatedAt] = now
                }
                if (updated > 0) {
                    false
                } else {
                    PushTokensTable.insertAndGetId {
                        it[PushTokensTable.userId] = EntityID(userId, Users)
                        it[PushTokensTable.token] = token
                        it[PushTokensTable.platform] = platform
                        it[PushTokensTable.createdAt] = now
                        it[PushTokensTable.updatedAt] = now
                    }
                    true
                }
            }
        } catch (e: ExposedSQLException) {
            // Concurrent registration inserted the same token between UPDATE and INSERT.
            // The failed transaction is rolled back, so reassign in a fresh one.
            if (!e.isUniqueViolation()) throw e
            transaction {
                PushTokensTable.update({ PushTokensTable.token eq token }) {
                    it[PushTokensTable.userId] = EntityID(userId, Users)
                    it[PushTokensTable.platform] = platform
                    it[PushTokensTable.updatedAt] = now
                }
            }
            false
        }
    }

    override suspend fun removeToken(userId: Long, token: String): Boolean = transaction {
        PushTokensTable.deleteWhere { tokenOfUserPredicate(userId, token) } > 0
    }

    override suspend fun removeTokenByToken(token: String): Boolean = transaction {
        PushTokensTable.deleteWhere { tokenPredicate(token) } > 0
    }

    override suspend fun tokensForUsers(userIds: Collection<Long>): List<PushTokenRecord> {
        if (userIds.isEmpty()) return emptyList()
        val ids = userIds.map { EntityID(it, Users) }
        return transaction {
            PushTokensTable.selectAll()
                .where { PushTokensTable.userId inList ids }
                .orderBy(PushTokensTable.id to SortOrder.ASC)
                .map { it.toRecord() }
        }
    }

    override suspend fun listTokens(userId: Long): List<PushTokenRecord> = transaction {
        PushTokensTable.selectAll()
            .where { PushTokensTable.userId eq EntityID(userId, Users) }
            .orderBy(PushTokensTable.id to SortOrder.ASC)
            .map { it.toRecord() }
    }

    private fun tokenOfUserPredicate(userId: Long, token: String): Op<Boolean> = Op.build {
        (PushTokensTable.userId eq EntityID(userId, Users)) and
            (PushTokensTable.token eq token)
    }

    private fun tokenPredicate(token: String): Op<Boolean> = Op.build {
        PushTokensTable.token eq token
    }

    private fun ResultRow.toRecord(): PushTokenRecord = PushTokenRecord(
        id = this[PushTokensTable.id].value,
        userId = this[PushTokensTable.userId].value,
        token = this[PushTokensTable.token],
        platform = this[PushTokensTable.platform],
        createdAt = this[PushTokensTable.createdAt],
        updatedAt = this[PushTokensTable.updatedAt],
    )
}
