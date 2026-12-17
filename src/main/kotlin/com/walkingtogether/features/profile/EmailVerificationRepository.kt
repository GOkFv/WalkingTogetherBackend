package com.walkingtogether.features.profile

import kotlinx.serialization.Serializable
import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.isNull
import org.jetbrains.exposed.sql.SqlExpressionBuilder.plus
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.time.OffsetDateTime

/** Row of a one-time email code. Only the salted hash is stored, never the 6 digits. */
data class EmailCodeRecord(
    val id: Long,
    val purpose: String,
    val newEmail: String?,
    val codeHash: String,
    val expiresAt: OffsetDateTime,
    val attempts: Int,
    val createdAt: OffsetDateTime,
    val usedAt: OffsetDateTime?,
)

object EmailVerificationCodesTable : LongIdTable("email_verification_codes", "id") {
    val userId = long("user_id")
    val purpose = varchar("purpose", 32)
    val newEmail = varchar("new_email", 255).nullable()
    val codeHash = varchar("code_hash", 255)
    val expiresAt = timestampWithTimeZone("expires_at")
    val attempts = integer("attempts").default(0)
    val createdAt = timestampWithTimeZone("created_at")
    val usedAt = timestampWithTimeZone("used_at").nullable()
}

interface EmailCodeRepository {
    /** Invalidates previous unused codes for the same user/purpose and inserts a fresh one. */
    suspend fun insertCode(
        userId: Long,
        purpose: String,
        newEmail: String?,
        codeHash: String,
        expiresAt: OffsetDateTime,
        createdAt: OffsetDateTime,
    ): Long

    suspend fun latest(userId: Long, purpose: String, onlyUnused: Boolean): EmailCodeRecord?

    suspend fun incrementAttempts(id: Long): Int

    suspend fun markUsed(id: Long, usedAt: OffsetDateTime): Boolean

    suspend fun delete(id: Long)
}

class ExposedEmailCodeRepository : EmailCodeRepository {

    override suspend fun insertCode(
        userId: Long,
        purpose: String,
        newEmail: String?,
        codeHash: String,
        expiresAt: OffsetDateTime,
        createdAt: OffsetDateTime,
    ): Long = transaction {
        EmailVerificationCodesTable.update({
            (EmailVerificationCodesTable.userId eq userId) and
                (EmailVerificationCodesTable.purpose eq purpose) and
                EmailVerificationCodesTable.usedAt.isNull()
        }) {
            it[EmailVerificationCodesTable.usedAt] = createdAt
        }
        EmailVerificationCodesTable.insertAndGetId {
            it[EmailVerificationCodesTable.userId] = userId
            it[EmailVerificationCodesTable.purpose] = purpose
            it[EmailVerificationCodesTable.newEmail] = newEmail
            it[EmailVerificationCodesTable.codeHash] = codeHash
            it[EmailVerificationCodesTable.expiresAt] = expiresAt
            it[EmailVerificationCodesTable.createdAt] = createdAt
        }.value
    }

    override suspend fun latest(
        userId: Long,
        purpose: String,
        onlyUnused: Boolean
    ): EmailCodeRecord? = transaction {
        var condition = (EmailVerificationCodesTable.userId eq userId) and
            (EmailVerificationCodesTable.purpose eq purpose)
        if (onlyUnused) condition = condition and EmailVerificationCodesTable.usedAt.isNull()
        EmailVerificationCodesTable.selectAll()
            .where { condition }
            .orderBy(
                EmailVerificationCodesTable.createdAt to SortOrder.DESC,
                EmailVerificationCodesTable.id to SortOrder.DESC
            )
            .limit(1)
            .singleOrNull()
            ?.let { row ->
                EmailCodeRecord(
                    id = row[EmailVerificationCodesTable.id].value,
                    purpose = row[EmailVerificationCodesTable.purpose],
                    newEmail = row[EmailVerificationCodesTable.newEmail],
                    codeHash = row[EmailVerificationCodesTable.codeHash],
                    expiresAt = row[EmailVerificationCodesTable.expiresAt],
                    attempts = row[EmailVerificationCodesTable.attempts],
                    createdAt = row[EmailVerificationCodesTable.createdAt],
                    usedAt = row[EmailVerificationCodesTable.usedAt],
                )
            }
    }

    override suspend fun incrementAttempts(id: Long): Int = transaction {
        EmailVerificationCodesTable.update({ EmailVerificationCodesTable.id eq id }) {
            it[attempts] = attempts + 1
        }
        EmailVerificationCodesTable.select(EmailVerificationCodesTable.attempts)
            .where { EmailVerificationCodesTable.id eq id }
            .single()[EmailVerificationCodesTable.attempts]
    }

    override suspend fun markUsed(id: Long, usedAt: OffsetDateTime): Boolean = transaction {
        EmailVerificationCodesTable.update({
            (EmailVerificationCodesTable.id eq id) and EmailVerificationCodesTable.usedAt.isNull()
        }) {
            it[EmailVerificationCodesTable.usedAt] = usedAt
        } > 0
    }

    override suspend fun delete(id: Long) {
        transaction {
            EmailVerificationCodesTable.deleteWhere { EmailVerificationCodesTable.id eq id }
        }
    }
}
