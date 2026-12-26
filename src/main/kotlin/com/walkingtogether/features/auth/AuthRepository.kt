package com.walkingtogether.features.auth

import com.walkingtogether.features.auth.models.User
import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.chat.table.ChatMessagesTable
import com.walkingtogether.features.media.MediaStorage
import com.walkingtogether.features.media.table.UserMediaTable
import com.walkingtogether.features.friends.FriendCode
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import org.jetbrains.exposed.sql.SqlExpressionBuilder.plus
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone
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

    /** Hard-deletes personal rows. Returns false when the user no longer exists. */
    suspend fun deleteUser(userId: Long): Boolean

    /** Keeps a tombstone so JWTs of a deleted account are rejected immediately. */
    suspend fun isAccountDeleted(userId: Long): Boolean
}

object DeletedAccountsTable : Table("deleted_accounts") {
    val userId = long("user_id")
    val deletedAt = timestampWithTimeZone("deleted_at")
    override val primaryKey = PrimaryKey(userId)
}

class ExposedAuthRepository(
    private val mediaStorage: MediaStorage? = null,
) : AuthRepository {

    override suspend fun createUser(email: String, passwordHash: String, username: String): Long =
        transaction {
            Users.insertAndGetId {
                it[Users.email] = email
                it[Users.passwordHash] = passwordHash
                it[Users.username] = username
                it[Users.friendCode] = FriendCode.generate()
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

    override suspend fun deleteUser(userId: Long): Boolean {
        val storagePaths = mutableListOf<String>()
        val deleted = transaction {
            val userRef = EntityID(userId, Users)
            UserMediaTable.selectAll()
                .where { UserMediaTable.userId eq userRef }
                .mapTo(storagePaths) { it[UserMediaTable.storagePath] }
            // Messages would otherwise survive with sender_id=NULL; remove the author's
            // content too rather than leaving it in route chats after account deletion.
            ChatMessagesTable.deleteWhere { ChatMessagesTable.senderId eq userRef }
            val removed = Users.deleteWhere { Users.id eq userRef } > 0
            if (removed) {
                DeletedAccountsTable.insert {
                    it[DeletedAccountsTable.userId] = userId
                    it[DeletedAccountsTable.deletedAt] = OffsetDateTime.now(ZoneOffset.UTC)
                }
            }
            removed
        }
        if (deleted) storagePaths.forEach { mediaStorage?.delete(it) }
        return deleted
    }

    override suspend fun isAccountDeleted(userId: Long): Boolean = transaction {
        DeletedAccountsTable.selectAll()
            .where { DeletedAccountsTable.userId eq userId }
            .limit(1)
            .any()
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
