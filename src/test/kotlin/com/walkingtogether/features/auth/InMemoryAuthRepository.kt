package com.walkingtogether.features.auth

import com.walkingtogether.features.auth.models.User
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** In-memory [AuthRepository] for unit and Ktor tests (no database required). */
class InMemoryAuthRepository : AuthRepository {

    private val users = mutableListOf<User>()
    private val deletedIds = mutableSetOf<Long>()
    private var nextId = 1L

    override suspend fun createUser(email: String, passwordHash: String, username: String): Long {
        val id = nextId++
        users += User(
            id = id,
            email = email,
            passwordHash = passwordHash,
            username = username,
            emailVerified = false,
            createdAt = OffsetDateTime.now(ZoneOffset.UTC),
        )
        return id
    }

    override suspend fun findByEmail(email: String): User? =
        users.firstOrNull { it.email == email }

    override suspend fun findById(id: Long): User? =
        users.firstOrNull { it.id == id }

    override suspend fun emailExists(email: String): Boolean =
        users.any { it.email == email }

    override suspend fun updatePassword(userId: Long, passwordHash: String): Boolean {
        val index = users.indexOfFirst { it.id == userId }
        if (index < 0) return false
        users[index] = users[index].copy(
            passwordHash = passwordHash,
            tokenVersion = users[index].tokenVersion + 1
        )
        return true
    }

    override suspend fun deleteUser(userId: Long): Boolean {
        val removed = users.removeAll { it.id == userId }
        if (removed) deletedIds += userId
        return removed
    }

    override suspend fun isAccountDeleted(userId: Long): Boolean = userId in deletedIds
}
