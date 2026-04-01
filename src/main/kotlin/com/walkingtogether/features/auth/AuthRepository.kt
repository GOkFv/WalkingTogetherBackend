package com.walkingtogether.features.auth

import com.walkingtogether.features.auth.models.User
import com.walkingtogether.features.auth.table.Users
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction

class AuthRepository {

    fun createUser(email: String, passwordHash: String, username: String): Int {
        return transaction {
            Users.insert {
                it[Users.email] = email
                it[Users.password] = passwordHash
                it[Users.username] = username
            } get Users.id
        }.value
    }

    fun findByEmail(email: String): User? {
        return transaction {
            Users.selectAll()
                .where { Users.email eq email }
                .map {
                    User(
                        id = it[Users.id].value,
                        email = it[Users.email],
                        passwordHash = it[Users.password],
                        username = it[Users.username]
                    )
                }
                .singleOrNull()
        }
    }

    fun findById(id: Int): User? {
        return transaction {
            Users.selectAll()
                .where { Users.id eq id }
                .singleOrNull()
                ?.let {
                    User(
                        id = it[Users.id].value,
                        email = it[Users.email],
                        passwordHash = it[Users.password],
                        username = it[Users.username]
                    )
                }
        }
    }
}