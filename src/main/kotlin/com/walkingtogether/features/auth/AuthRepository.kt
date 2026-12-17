package com.walkingtogether.features.auth

import com.walkingtogether.features.auth.models.User
import com.walkingtogether.features.auth.table.Users
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import org.jetbrains.exposed.sql.SqlExpressionBuilder.plus
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Persistence boundary for auth. Implementations may perform blocking JDBC calls:
 * callers (see [AuthService]) are responsible for running them on an IO dispatcher.
 */
interface AuthRepository {

    suspend fun createUser(email: String, passwordHash: String, username: String): Long

    suspend fun findByEmail(email: String): User?

    suspend fun findById(id: Long): User?

    suspend fun emailExists(email: String): Boolean

    suspend fun updatePassword(userId: Long, passwordHash: String): Boolean
}

class ExposedAuthRepository : AuthRepository {

    override suspend fun createUser(email: String, passwordHash: String, username: String): Long =
        transaction {
            Users.insertAndGetId {
                it[Users.email] = email
                it[Users.passwordHash] = passwordHash
                it[Users.username] = username
            }.value
        }

    override suspend fun findByEmail(email: String): User? =
        transaction {
            Users.selectAll()
                .where { Users.email eq email }
                .limit(1)
                .map { it.toUser() }
                .singleOrNull()
        }

    override suspend fun findById(id: Long): User? =
        transaction {
            Users.selectAll()
                .where { Users.id eq id }
                .limit(1)
                .map { it.toUser() }
                .singleOrNull()
        }

    override suspend fun emailExists(email: String): Boolean =
        transaction {
            Users.selectAll()
                .where { Users.email eq email }
                .limit(1)
                .any()
        }

    override suspend fun updatePassword(userId: Long, passwordHash: String): Boolean =
        transaction {
            Users.update({ Users.id eq userId }) {
                it[Users.passwordHash] = passwordHash
                it[Users.tokenVersion] = Users.tokenVersion + 1
                it[Users.updatedAt] = OffsetDateTime.now(ZoneOffset.UTC)
            } > 0
        }

    private fun ResultRow.toUser(): User = User(
        id = this[Users.id].value,
        email = this[Users.email],
        passwordHash = this[Users.passwordHash],
        username = this[Users.username],
        emailVerified = this[Users.emailVerified],
        createdAt = this[Users.createdAt],
        tokenVersion = this[Users.tokenVersion],
    )
}
